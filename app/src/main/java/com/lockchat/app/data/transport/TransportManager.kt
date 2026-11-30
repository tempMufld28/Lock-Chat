package com.lockchat.app.data.transport

import android.hardware.usb.UsbDevice
import android.util.Log
import com.lockchat.app.data.notification.MessageNotifier
import com.lockchat.app.data.repository.ContactoRepositoryImpl
import com.lockchat.app.data.repository.MensajeRepositoryImpl
import com.lockchat.app.data.repository.SolicitudRepository
import com.lockchat.app.data.transport.ble.BleTransport
import com.lockchat.app.data.transport.lora.LoRaFrameCodec
import com.lockchat.app.data.transport.lora.LoRaUsbTransport
import com.lockchat.app.domain.model.*
import com.lockchat.app.domain.repository.IdentityRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * TransportManager — orquestador híbrido de transportes BLE + LoRa USB-C.
 */
@Singleton
class TransportManager @Inject constructor(
    val bleTransport: BleTransport,
    val loRaUsbTransport: LoRaUsbTransport,
    private val identityRepository: IdentityRepository,
    private val mensajeRepository: MensajeRepositoryImpl,
    private val contactoRepository: ContactoRepositoryImpl,
    private val solicitudRepository: SolicitudRepository,
    private val messageNotifier: MessageNotifier
) {
    companion object {
        private const val TAG = "TransportManager"
        private const val ROUTER_TICK_MS = 1_000L
        private const val PING_TIMEOUT_MS = 4_000L
    }

    private val hybridRouter = HybridRouter()
    private val isStarted = AtomicBoolean(false)
    private val scopeLock = Any()
    private var supervisorJob: CompletableJob = SupervisorJob()
    private var scope: CoroutineScope = CoroutineScope(supervisorJob + Dispatchers.IO)

    private val _activeTransport = MutableStateFlow(TransportUiState.SIN_TRANSPORTE)
    val activeTransport: StateFlow<TransportUiState> = _activeTransport.asStateFlow()

    private val _policy = MutableStateFlow(TransportPolicy.AUTO)
    val policy: StateFlow<TransportPolicy> = _policy.asStateFlow()

    private val _connectedPeers = MutableStateFlow<Map<String, String>>(emptyMap())
    val connectedPeers: StateFlow<Map<String, String>> = _connectedPeers.asStateFlow()

    private val _peerMetrics = MutableStateFlow<Map<String, LinkMetric>>(emptyMap())
    val peerMetrics: StateFlow<Map<String, LinkMetric>> = _peerMetrics.asStateFlow()

    private val _transportEvents = MutableSharedFlow<TransportEvent>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val transportEvents: SharedFlow<TransportEvent> = _transportEvents.asSharedFlow()

    private val _pongReceivedFlow = MutableSharedFlow<Triple<String, Int, TransportChannel>>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private var localNodeId: String = ""
    private var localHandle: String = ""
    private val knownContactIds = MutableStateFlow<Set<String>>(emptySet())

    private fun activeScope(): CoroutineScope = synchronized(scopeLock) {
        if (!supervisorJob.isActive) {
            supervisorJob = SupervisorJob()
            scope = CoroutineScope(supervisorJob + Dispatchers.IO)
        }
        scope
    }

    fun start() {
        if (!isStarted.compareAndSet(false, true)) return
        val runScope = activeScope()

        runScope.launch {
            var identity = identityRepository.observeIdentity().value
            if (identity == null) {
                identity = identityRepository.loadIdentity().getOrNull()
            }
            if (identity == null) {
                identity = identityRepository.observeIdentity()
                    .filterNotNull()
                    .first()
            }

            localNodeId = identity.nodeId
            localHandle = identity.handle

            bleTransport.localNodeId = identity.nodeId
            bleTransport.localHandle = identity.handle
            loRaUsbTransport.localNodeId = identity.nodeId
            loRaUsbTransport.localHandle = identity.handle

            withContext(Dispatchers.Main) {
                bleTransport.start()
            }
            loRaUsbTransport.detectDevice(autoRequestPermission = false)
            refreshActiveTransportUiState()

            // Contactos conocidos para snapshots y estado online
            launch {
                contactoRepository.observeAll().collect { list ->
                    knownContactIds.value = list.map { it.nodeId }.toSet()
                    refreshPeerMetrics()
                }
            }

            // Peers BLE + RSSI EWMA
            launch {
                var previousConnectedIds = emptySet<String>()
                combine(
                    bleTransport.connectedNodeIds,
                    bleTransport.discoveredPeers,
                    bleTransport.peerRssiEwma
                ) { connectedIds, discovered, rssiMap ->
                    Triple(connectedIds, discovered, rssiMap)
                }.collect { (connectedIds, discovered, rssiMap) ->
                    val mapped = connectedIds.associateWith { nodeId ->
                        discovered[nodeId]?.handle ?: "desconocido"
                    }
                    _connectedPeers.value = mapped

                    (connectedIds + discovered.keys + knownContactIds.value).forEach { id ->
                        val connected = id in connectedIds
                        hybridRouter.updateBlePeer(id, connected, rssiMap[id])
                    }

                    (connectedIds - previousConnectedIds).forEach { nodeId ->
                        contactoRepository.updateOnlineStatus(nodeId, true)
                    }
                    (previousConnectedIds - connectedIds).forEach { nodeId ->
                        contactoRepository.updateOnlineStatus(nodeId, false)
                    }

                    if ((connectedIds - previousConnectedIds).isNotEmpty()) {
                        launch { flushQueuedMessages() }
                    }
                    previousConnectedIds = connectedIds
                    refreshActiveTransportUiState()
                    refreshPeerMetrics()
                }
            }

            // Salud LoRa USB-C y eventos de disponibilidad
            launch {
                var wasHealthy = false
                combine(
                    loRaUsbTransport.canSend,
                    loRaUsbTransport.usbState,
                    loRaUsbTransport.usbDeviceInfo
                ) { canSend, usbState, devInfo ->
                    Triple(canSend, usbState, devInfo)
                }.collect { (canSend, usbState, devInfo) ->
                    val changed = hybridRouter.updateLoraHealth(canSend)
                    if (canSend && !wasHealthy && devInfo != null) {
                        _transportEvents.tryEmit(TransportEvent.UsbReady(devInfo))
                        launch { flushQueuedMessages() }
                    } else if (!canSend && wasHealthy && changed) {
                        val reason = when (usbState) {
                            UsbConnectionState.UNRESPONSIVE -> "Módulo USB-C LoRa sin respuesta — conmutado a BLE"
                            UsbConnectionState.DISCONNECTED -> "Módulo USB-C LoRa desconectado — conmutado a BLE"
                            else -> "LoRa USB-C no disponible — conmutado a BLE"
                        }
                        _transportEvents.tryEmit(TransportEvent.UsbFallbackToBle(reason))
                    }
                    wasHealthy = canSend
                    refreshActiveTransportUiState()
                    evaluateAllPeers()
                }
            }

            // Tick periódico para histéresis de tiempo (5s / 8s)
            launch {
                while (isActive) {
                    delay(ROUTER_TICK_MS)
                    evaluateAllPeers()
                }
            }

            // Paquetes entrantes desde BLE
            launch {
                bleTransport.incomingPackets.collect { incoming ->
                    handleIncomingPacket(incoming)
                }
            }

            // Paquetes entrantes desde LoRa USB-C
            launch {
                loRaUsbTransport.incomingPackets.collect { incoming ->
                    handleIncomingPacket(incoming)
                }
            }

            // Cambios de handle
            launch {
                identityRepository.observeIdentity()
                    .filterNotNull()
                    .collect { newIdentity ->
                        if (newIdentity.handle != localHandle && localHandle.isNotEmpty()) {
                            localHandle = newIdentity.handle
                            bleTransport.localHandle = newIdentity.handle
                            loRaUsbTransport.localHandle = newIdentity.handle
                            withContext(Dispatchers.Main) {
                                bleTransport.stop()
                                bleTransport.start()
                            }
                        }
                    }
            }

            Log.i(TAG, "TransportManager iniciado — identidad: ${identity.handle} (${identity.nodeId})")
        }
    }

    fun stop() {
        if (!isStarted.compareAndSet(true, false)) return
        bleTransport.stop()
        loRaUsbTransport.close()
        synchronized(scopeLock) {
            supervisorJob.cancel()
        }
        _activeTransport.value = TransportUiState.SIN_TRANSPORTE
        _connectedPeers.value = emptyMap()
        _peerMetrics.value = emptyMap()
    }

    fun setPolicy(policy: TransportPolicy) {
        _policy.value = policy
        hybridRouter.setPolicy(policy)
        refreshActiveTransportUiState()
        evaluateAllPeers()
    }

    suspend fun sendMessage(
        toNodeId: String,
        content: String,
        existingMsgId: String? = null
    ): Result<TransportChannel> {
        val msgId = existingMsgId ?: UUID.randomUUID().toString().take(8)
        val packet = MeshPacket(
            version = 2,
            msgId = msgId,
            type = PacketType.MSG,
            fromNodeId = localNodeId,
            fromHandle = localHandle,
            payload = content
        )
        return sendPacketWithFailover(toNodeId, packet)
    }

    private suspend fun sendPacketWithFailover(
        toNodeId: String,
        packet: MeshPacket
    ): Result<TransportChannel> {
        if (localNodeId.isBlank()) {
            return Result.failure(IllegalStateException("Identidad local no inicializada"))
        }
        val decision = hybridRouter.selectChannel(toNodeId)
        if (decision.primary == TransportChannel.NONE) {
            return Result.failure(IllegalStateException(decision.reason))
        }

        val primaryResult = dispatchOnChannel(decision.primary, toNodeId, packet)
        if (primaryResult.isSuccess) {
            if (decision.primary == TransportChannel.BLE) {
                hybridRouter.recordBleSuccess(toNodeId)
            }
            refreshPeerMetrics()
            return Result.success(decision.primary)
        }

        if (decision.primary == TransportChannel.BLE) {
            hybridRouter.recordBleFailure(toNodeId)
        }

        if (decision.fallback != TransportChannel.NONE) {
            val fallbackResult = dispatchOnChannel(decision.fallback, toNodeId, packet)
            if (fallbackResult.isSuccess) {
                val reason = "Failover en envío ${decision.primary.name} → ${decision.fallback.name}"
                when (decision.fallback) {
                    TransportChannel.LORA -> _transportEvents.tryEmit(TransportEvent.SwitchedToLora(toNodeId, reason))
                    TransportChannel.BLE -> _transportEvents.tryEmit(TransportEvent.SwitchedToBle(toNodeId, reason))
                    TransportChannel.NONE -> Unit
                }
                refreshPeerMetrics()
                return Result.success(decision.fallback)
            }
        }

        refreshPeerMetrics()
        return Result.failure(primaryResult.exceptionOrNull() ?: Exception("Error enviando paquete"))
    }

    private suspend fun dispatchOnChannel(
        channel: TransportChannel,
        toNodeId: String,
        packet: MeshPacket
    ): Result<Unit> = when (channel) {
        TransportChannel.BLE -> {
            val wire = LoRaFrameCodec.encodeWireFrame(packet)
            bleTransport.sendWireFrame(toNodeId, wire)
        }
        TransportChannel.LORA -> loRaUsbTransport.sendPacket(toNodeId, packet)
        TransportChannel.NONE -> Result.failure(IllegalStateException("Sin transporte disponible"))
    }

    suspend fun pingWithChannel(toNodeId: String, seq: Int): Result<Pair<Long, TransportChannel>> {
        val sentAt = System.currentTimeMillis()
        val packet = MeshPacket(
            version = 2,
            msgId = "p$seq-${UUID.randomUUID().toString().take(4)}",
            type = PacketType.PING,
            fromNodeId = localNodeId,
            fromHandle = localHandle,
            payload = seq.toString()
        )

        val sendResult = sendPacketWithFailover(toNodeId, packet)
        val usedChannel = sendResult.getOrElse {
            return Result.failure(it)
        }

        return try {
            withTimeout(PING_TIMEOUT_MS) {
                val (_, _, pongChannel) = _pongReceivedFlow
                    .first { it.first == toNodeId && it.second == seq }
                val rtt = System.currentTimeMillis() - sentAt
                hybridRouter.recordRtt(toNodeId, rtt)
                refreshPeerMetrics()
                Result.success(rtt to pongChannel)
            }
        } catch (e: TimeoutCancellationException) {
            Result.failure(Exception("Timeout esperando respuesta PONG ($usedChannel)"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun ping(toNodeId: String, seq: Int): Result<Long> =
        pingWithChannel(toNodeId, seq).map { it.first }

    fun linkPeer(nodeId: String) {
        bleTransport.prioritizePeer(nodeId)
        activeScope().launch {
            delay(300)
            val hello = MeshPacket(
                version = 2,
                msgId = "h-${UUID.randomUUID().toString().take(6)}",
                type = PacketType.PAIR_HELLO,
                fromNodeId = localNodeId,
                fromHandle = localHandle,
                payload = localHandle
            )
            sendPacketWithFailover(nodeId, hello)
        }
    }

    fun requestUsbPermission() {
        loRaUsbTransport.requestPermissionForConnectedDevice()
    }

    fun rescanUsb() {
        loRaUsbTransport.detectDevice(autoRequestPermission = true)
    }

    fun onUsbDeviceDetached() {
        loRaUsbTransport.onDeviceDetached()
    }

    fun onUsbDeviceAttached() {
        loRaUsbTransport.detectDevice(autoRequestPermission = true)
    }

    fun onUsbPermissionResult(device: UsbDevice?, granted: Boolean) {
        loRaUsbTransport.onPermissionResult(device, granted)
    }

    fun onBluetoothStateChanged(enabled: Boolean) {
        bleTransport.onBluetoothStateChanged(enabled)
        refreshActiveTransportUiState()
    }

    private fun refreshActiveTransportUiState() {
        val bleOperational = bleTransport.state.value != TransportState.DISCONNECTED &&
            bleTransport.state.value != TransportState.ERROR
        val loraOperational = loRaUsbTransport.canSend.value

        _activeTransport.value = when (_policy.value) {
            TransportPolicy.BLE_ONLY -> if (bleOperational) TransportUiState.BLE_DIRECT else TransportUiState.SIN_TRANSPORTE
            TransportPolicy.LORA_ONLY -> if (loraOperational) TransportUiState.LORA_USB else TransportUiState.SIN_TRANSPORTE
            TransportPolicy.AUTO -> when {
                bleOperational && loraOperational -> TransportUiState.HYBRID
                loraOperational -> TransportUiState.LORA_USB
                bleOperational -> TransportUiState.BLE_DIRECT
                else -> TransportUiState.SIN_TRANSPORTE
            }
        }
    }

    private fun evaluateAllPeers() {
        val allIds = knownContactIds.value + bleTransport.connectedNodeIds.value + bleTransport.discoveredPeers.value.keys
        allIds.forEach { nodeId ->
            val transition = hybridRouter.evaluateTransition(nodeId)
            if (transition != null) {
                when (transition.to) {
                    TransportChannel.LORA -> _transportEvents.tryEmit(
                        TransportEvent.SwitchedToLora(nodeId, transition.reason)
                    )
                    TransportChannel.BLE -> _transportEvents.tryEmit(
                        TransportEvent.SwitchedToBle(nodeId, transition.reason)
                    )
                    TransportChannel.NONE -> Unit
                }
            }
        }
        refreshPeerMetrics()
    }

    private fun refreshPeerMetrics() {
        val allIds = knownContactIds.value + bleTransport.connectedNodeIds.value + bleTransport.discoveredPeers.value.keys
        _peerMetrics.value = hybridRouter.snapshotMetrics(allIds)
    }

    private suspend fun flushQueuedMessages() {
        val queued = runCatching { mensajeRepository.getQueuedOutgoing() }.getOrElse { return }
        for (entity in queued) {
            val res = sendMessage(entity.contactNodeId, entity.content, existingMsgId = entity.msgId)
            res.onSuccess { channel ->
                mensajeRepository.updateChannelAndStatus(entity.msgId, channel.name, MessageStatus.SENT)
            }
        }
    }

    // ── Manejo de paquetes entrantes ──────────────────────────────────

    private suspend fun handleIncomingPacket(incoming: IncomingPacket) {
        val pkt = incoming.packet
        if (pkt.fromNodeId == localNodeId) return
        if (incoming.channel == TransportChannel.LORA) {
            hybridRouter.recordLoraMetrics(pkt.fromNodeId, incoming.rssi, incoming.snr)
        }
        if (hybridRouter.isDuplicateMsgId(pkt.msgId)) {
            Log.d(TAG, "Paquete duplicado ignorado: ${pkt.msgId}")
            return
        }

        // Compatibilidad con mensajes legacy v1 que enviaban "PING:seq" / "PONG:seq" como MSG
        if (pkt.type == PacketType.MSG && pkt.payload.startsWith("PING:")) {
            val seq = pkt.payload.removePrefix("PING:")
            val pong = MeshPacket(
                version = 2,
                msgId = "po-${UUID.randomUUID().toString().take(6)}",
                type = PacketType.PONG,
                fromNodeId = localNodeId,
                fromHandle = localHandle,
                payload = seq
            )
            sendPacketWithFailover(pkt.fromNodeId, pong)
            return
        }
        if (pkt.type == PacketType.MSG && pkt.payload.startsWith("PONG:")) {
            val seq = pkt.payload.removePrefix("PONG:").toIntOrNull() ?: 0
            _pongReceivedFlow.tryEmit(Triple(pkt.fromNodeId, seq, incoming.channel))
            return
        }

        when (pkt.type) {
            PacketType.PING -> {
                val pong = MeshPacket(
                    version = 2,
                    msgId = "po-${UUID.randomUUID().toString().take(6)}",
                    type = PacketType.PONG,
                    fromNodeId = localNodeId,
                    fromHandle = localHandle,
                    payload = pkt.payload
                )
                sendPacketWithFailover(pkt.fromNodeId, pong)
            }
            PacketType.PONG -> {
                val seq = pkt.payload.toIntOrNull() ?: 0
                _pongReceivedFlow.tryEmit(Triple(pkt.fromNodeId, seq, incoming.channel))
            }
            PacketType.ACK -> {
                val ackedMsgId = pkt.payload.trim()
                if (ackedMsgId.isNotEmpty()) {
                    mensajeRepository.updateStatus(ackedMsgId, MessageStatus.DELIVERED)
                }
            }
            PacketType.PAIR_HELLO -> {
                val contact = contactoRepository.findById(pkt.fromNodeId)
                if (contact != null) {
                    contactoRepository.updateLastSeen(pkt.fromNodeId, System.currentTimeMillis())
                }
            }
            PacketType.MSG -> {
                val contact = contactoRepository.findById(pkt.fromNodeId)
                if (contact == null) {
                    solicitudRepository.saveUnknown(pkt.fromNodeId, pkt.fromHandle, pkt.payload)
                    messageNotifier.showMessageNotification(
                        fromNodeId = pkt.fromNodeId,
                        fromHandle = pkt.fromHandle,
                        content = "[Solicitud] ${pkt.payload}"
                    )
                    return
                }

                mensajeRepository.saveIncoming(
                    contactNodeId = pkt.fromNodeId,
                    content = pkt.payload,
                    senderHandle = pkt.fromHandle,
                    msgId = pkt.msgId,
                    transportChannel = incoming.channel.name
                )
                contactoRepository.updateLastSeen(pkt.fromNodeId, System.currentTimeMillis())

                // Enviar ACK de aplicación al remitente
                val ack = MeshPacket(
                    version = 2,
                    msgId = "ack-${UUID.randomUUID().toString().take(6)}",
                    type = PacketType.ACK,
                    fromNodeId = localNodeId,
                    fromHandle = localHandle,
                    payload = pkt.msgId
                )
                sendPacketWithFailover(pkt.fromNodeId, ack)

                messageNotifier.showMessageNotification(
                    fromNodeId = pkt.fromNodeId,
                    fromHandle = contact.handle,
                    content = pkt.payload
                )
            }
        }
        refreshPeerMetrics()
    }
}
