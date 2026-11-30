package com.lockchat.app.data.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import com.lockchat.app.data.transport.lora.LoRaFrameCodec
import com.lockchat.app.domain.model.IncomingPacket
import com.lockchat.app.domain.model.MeshPacket
import com.lockchat.app.domain.model.PacketType
import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.domain.model.TransportState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * BleTransport — transporte bidireccional BLE para Lock-Chat.
 *
 * Incluye:
 * - Scope recuperable (stop/start repetibles)
 * - Separación de knownPeers vs connectedClients para reconexión fiable
 * - Lectura periódica de RSSI con suavizado EWMA
 * - Negociación MTU real y fragmentación/reensamblado (LCF:)
 * - Emisión de IncomingPacket (LC2 + fallback v1) e IncomingMessage legacy
 */
@Singleton
@SuppressLint("MissingPermission")
class BleTransport @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "BleTransport"
        private const val WRITE_ACK_TIMEOUT_MS = 3_000L
        private const val RSSI_POLL_INTERVAL_MS = 3_000L
        private const val FRAGMENT_TTL_MS = 10_000L
        private const val EWMA_ALPHA = 0.3f

        val SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val CHAR_TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val CHAR_RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val CHAR_INFO_UUID: UUID = UUID.fromString("6E400004-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD_UUID: UUID    = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        const val MAX_PACKET_SIZE = 512
    }

    private val _state = MutableStateFlow(TransportState.DISCONNECTED)
    val state: StateFlow<TransportState> = _state.asStateFlow()

    /** Peers listos para enviar: nodeId -> GattConnection */
    private val connectedClients = ConcurrentHashMap<String, GattConnection>()

    /** Conexiones abiertas cuyo nodeId aún no se confirma: MAC -> GattConnection */
    private val pendingConnections = ConcurrentHashMap<String, GattConnection>()

    /** MACs con un connectGatt en vuelo o ya conectado (dedup de scanning) */
    private val connectingMacs = ConcurrentHashMap<String, Unit>()

    /** Peers vistos por advertising (conservados aunque caiga la conexión para reconectar) */
    private val knownPeers = ConcurrentHashMap<String, PeerInfo>()

    /** Buffer de reensamblado de fragmentos LCF:<chunkId>:<idx>/<total>:<data> */
    private val fragmentBuffers = ConcurrentHashMap<String, FragmentAccumulator>()

    private val _connectedNodeIds = MutableStateFlow<Set<String>>(emptySet())
    val connectedNodeIds: StateFlow<Set<String>> = _connectedNodeIds.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<Map<String, PeerInfo>>(emptyMap())
    val discoveredPeers: StateFlow<Map<String, PeerInfo>> = _discoveredPeers.asStateFlow()

    private val _peerRssiEwma = MutableStateFlow<Map<String, Int>>(emptyMap())
    val peerRssiEwma: StateFlow<Map<String, Int>> = _peerRssiEwma.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<IncomingMessage> = _incomingMessages.asSharedFlow()

    private val _incomingPackets = MutableSharedFlow<IncomingPacket>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val incomingPackets: SharedFlow<IncomingPacket> = _incomingPackets.asSharedFlow()

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter

    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var reconnectJob: Job? = null
    private var rssiJob: Job? = null

    private val scopeLock = Any()
    private var supervisorJob: CompletableJob = SupervisorJob()
    private var scope: CoroutineScope = CoroutineScope(supervisorJob + Dispatchers.IO)

    var localNodeId: String = ""
    var localHandle: String = ""

    private fun activeScope(): CoroutineScope = synchronized(scopeLock) {
        if (!supervisorJob.isActive) {
            supervisorJob = SupervisorJob()
            scope = CoroutineScope(supervisorJob + Dispatchers.IO)
        }
        scope
    }

    // ── Inicialización ────────────────────────────────────────────────

    fun start() {
        try {
            if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
                _state.value = TransportState.ERROR
                Log.e(TAG, "Bluetooth no disponible o desactivado")
                return
            }
            activeScope()
            startGattServer()
            startAdvertising()
            startScanning()
            startReconnectLoop()
            startRssiPollLoop()
            _state.value = if (connectedClients.isEmpty()) TransportState.SCANNING else TransportState.CONNECTED
            Log.i(TAG, "BleTransport iniciado. nodeId=$localNodeId handle=$localHandle")
        } catch (e: SecurityException) {
            _state.value = TransportState.ERROR
            Log.e(TAG, "SecurityException al iniciar BLE — ¿faltan permisos runtime?", e)
        }
    }

    fun onBluetoothStateChanged(enabled: Boolean) {
        if (!enabled) {
            Log.w(TAG, "Bluetooth apagado — deteniendo BleTransport")
            stop()
            _state.value = TransportState.ERROR
        } else {
            Log.i(TAG, "Bluetooth encendido — iniciando BleTransport")
            start()
        }
    }

    fun prioritizePeer(nodeId: String) {
        val peer = knownPeers[nodeId] ?: return
        if (!connectedClients.containsKey(nodeId) && !connectingMacs.containsKey(peer.device.address)) {
            activeScope().launch {
                connectToPeer(peer.device, peer.nodeId, peer.handle)
            }
        }
    }

    private fun startReconnectLoop() {
        reconnectJob?.cancel()
        reconnectJob = activeScope().launch {
            while (isActive) {
                val toReconnect = knownPeers.values.filter { peer ->
                    !connectedClients.containsKey(peer.nodeId) &&
                        !connectingMacs.containsKey(peer.device.address)
                }
                if (toReconnect.isNotEmpty()) {
                    toReconnect.forEach { peer ->
                        connectToPeer(peer.device, peer.nodeId, peer.handle)
                        delay(500)
                    }
                }
                pruneExpiredFragments()
                delay(2_000)
            }
        }
    }

    private fun startRssiPollLoop() {
        rssiJob?.cancel()
        rssiJob = activeScope().launch {
            while (isActive) {
                connectedClients.values.forEach { conn ->
                    runCatching { conn.gatt.readRemoteRssi() }
                }
                delay(RSSI_POLL_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        reconnectJob?.cancel()
        reconnectJob = null
        rssiJob?.cancel()
        rssiJob = null
        synchronized(scopeLock) {
            supervisorJob.cancel()
        }
        runCatching { gattServer?.close() }
        gattServer = null
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        advertiser = null
        runCatching { scanner?.stopScan(scanCallback) }
        scanner = null
        connectedClients.values.forEach { runCatching { it.gatt.close() } }
        pendingConnections.values.forEach { runCatching { it.gatt.close() } }
        connectedClients.clear()
        pendingConnections.clear()
        connectingMacs.clear()
        fragmentBuffers.clear()
        _connectedNodeIds.value = emptySet()
        _peerRssiEwma.value = emptyMap()
        _state.value = TransportState.DISCONNECTED
        Log.i(TAG, "BleTransport detenido")
    }

    // ── GATT Server ───────────────────────────────────────────────────

    private fun startGattServer() {
        runCatching { gattServer?.close() }
        gattServer = bluetoothManager.openGattServer(context, gattServerCallback)

        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val charTx = BluetoothGattCharacteristic(
            CHAR_TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        val cccd = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        charTx.addDescriptor(cccd)

        val charRx = BluetoothGattCharacteristic(
            CHAR_RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )

        val charInfo = BluetoothGattCharacteristic(
            CHAR_INFO_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )

        service.addCharacteristic(charTx)
        service.addCharacteristic(charRx)
        service.addCharacteristic(charInfo)
        gattServer?.addService(service)
        Log.i(TAG, "GATT Server iniciado")
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == CHAR_INFO_UUID) {
                val resp = "$localNodeId:$localHandle".toByteArray(Charsets.UTF_8)
                val slice = if (offset in 0..resp.size) resp.copyOfRange(offset, resp.size) else ByteArray(0)
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
            } else {
                gattServer?.sendResponse(
                    device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null
                )
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            }
            if (characteristic.uuid != CHAR_RX_UUID || value == null) return

            val raw = String(value, Charsets.UTF_8)
            processIncomingFrame(raw, device.address, gatt = null)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "Cliente conectado: ${device.address}")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.i(TAG, "Cliente desconectado: ${device.address}")
            }
        }
    }

    // ── Advertising ───────────────────────────────────────────────────

    private fun startAdvertising() {
        advertiser = bluetoothAdapter?.bluetoothLeAdvertiser
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()

        val nodeBytes = localNodeId.chunked(2)
            .mapNotNull { it.toIntOrNull(16)?.toByte() }
            .toByteArray()
        val dataBuilder = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
        if (nodeBytes.isNotEmpty()) {
            dataBuilder.addManufacturerData(0x4C43, nodeBytes)
        }
        val data = dataBuilder.build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .build()

        advertiser?.startAdvertising(settings, data, scanResponse, advertiseCallback)
        Log.i(TAG, "Advertising iniciado para nodeId=$localNodeId")
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.i(TAG, "Advertising activo")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.e(TAG, "Advertising falló: código $errorCode")
            _state.value = TransportState.ERROR
        }
    }

    // ── Scanning ──────────────────────────────────────────────────────

    private fun startScanning() {
        scanner = bluetoothAdapter?.bluetoothLeScanner
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        scanner?.startScan(listOf(filter), settings, scanCallback)
        Log.i(TAG, "Scanning activo")
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val scanRecord = result.scanRecord
            val name = device.name ?: scanRecord?.deviceName
            val hasOurServiceUuid = scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE_UUID)) == true

            val isLockChat = name?.startsWith("LC_") == true || hasOurServiceUuid
            if (!isLockChat) return

            val handle = name?.removePrefix("LC_") ?: "?"
            val mfData = scanRecord?.getManufacturerSpecificData(0x4C43)
            val nodeIdHint = mfData?.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

            if (nodeIdHint == localNodeId) return

            if (nodeIdHint != null) {
                val peerInfo = PeerInfo(
                    nodeId = nodeIdHint,
                    handle = knownPeers[nodeIdHint]?.handle ?: handle,
                    device = device,
                    rssi = result.rssi
                )
                knownPeers[nodeIdHint] = peerInfo
                _discoveredPeers.value = knownPeers.toMap()
                if (!connectedClients.containsKey(nodeIdHint)) {
                    updateRssiEwma(nodeIdHint, result.rssi)
                }
                maybeReconnect(device, nodeIdHint, peerInfo.handle)
                return
            }

            if (connectingMacs.containsKey(device.address)) return
            activeScope().launch { connectToPeer(device, null, handle) }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan falló: código $errorCode")
        }
    }

    private fun maybeReconnect(device: BluetoothDevice, nodeIdHint: String, handle: String) {
        if (!connectingMacs.containsKey(device.address) && !connectedClients.containsKey(nodeIdHint)) {
            activeScope().launch { connectToPeer(device, nodeIdHint, handle) }
        }
    }

    // ── GATT Client ───────────────────────────────────────────────────

    private fun connectToPeer(device: BluetoothDevice, nodeIdHint: String?, handleHint: String) {
        if (nodeIdHint != null && connectedClients.containsKey(nodeIdHint)) return
        if (connectingMacs.putIfAbsent(device.address, Unit) != null) return

        Log.i(TAG, "Conectando a $handleHint (nodeId=${nodeIdHint ?: "?"})...")

        activeScope().launch {
            delay(12_000)
            if (connectingMacs.remove(device.address) != null) {
                Log.w(TAG, "Timeout de conexión a $handleHint (${device.address})")
            }
        }

        device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    val conn = GattConnection(gatt, device, nodeIdHint, handleHint)
                    pendingConnections[gatt.device.address] = conn
                    gatt.requestMtu(MAX_PACKET_SIZE)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    val existing = findConnection(gatt)
                    val wasReady = existing?.ready ?: false
                    val connNodeId = existing?.nodeId
                    existing?.onWriteResult(false)
                    cleanupConnection(gatt)
                    runCatching { gatt.close() }
                    if (connectedClients.isEmpty() && _state.value != TransportState.DISCONNECTED) {
                        _state.value = TransportState.SCANNING
                    }
                    if (wasReady && connNodeId != null) {
                        activeScope().launch {
                            delay(1_500)
                            if (!connectedClients.containsKey(connNodeId) &&
                                !connectingMacs.containsKey(device.address)
                            ) {
                                connectToPeer(device, connNodeId, handleHint)
                            }
                        }
                    }
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                findConnection(gatt)?.negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) mtu else 23
                gatt.discoverServices()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) return
                val service = gatt.getService(SERVICE_UUID) ?: return

                if (nodeIdHint != null) {
                    registerConnection(gatt, nodeIdHint, handleHint)
                }

                var descriptorStarted = false
                val charTx = service.getCharacteristic(CHAR_TX_UUID)
                if (charTx != null) {
                    gatt.setCharacteristicNotification(charTx, true)
                    val desc = charTx.getDescriptor(CCCD_UUID)
                    if (desc != null) {
                        descriptorStarted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
                        } else {
                            @Suppress("DEPRECATION")
                            desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            gatt.writeDescriptor(desc)
                        }
                    }
                }
                if (!descriptorStarted) {
                    triggerCharInfoRead(gatt)
                }
            }

            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                triggerCharInfoRead(gatt)
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                handleCharInfoRead(gatt, characteristic, value, status)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: ByteArray(0)
                handleCharInfoRead(gatt, characteristic, value, status)
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                findConnection(gatt)?.onWriteResult(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val nodeId = findConnection(gatt)?.nodeId ?: return
                    updateRssiEwma(nodeId, rssi)
                    knownPeers[nodeId]?.let { existing ->
                        knownPeers[nodeId] = existing.copy(rssi = rssi)
                        _discoveredPeers.value = knownPeers.toMap()
                    }
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                processIncomingFrame(String(value, Charsets.UTF_8), gatt.device.address, gatt)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                @Suppress("DEPRECATION")
                val raw = String(characteristic.value ?: ByteArray(0), Charsets.UTF_8)
                processIncomingFrame(raw, gatt.device.address, gatt)
            }

            private fun triggerCharInfoRead(gatt: BluetoothGatt) {
                val charInfo = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_INFO_UUID)
                if (charInfo != null) {
                    @Suppress("DEPRECATION")
                    gatt.readCharacteristic(charInfo)
                }
            }

            private fun handleCharInfoRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                if (characteristic.uuid == CHAR_INFO_UUID && status == BluetoothGatt.GATT_SUCCESS) {
                    val raw = String(value, Charsets.UTF_8)
                    val p = raw.split(":", limit = 2)
                    if (p.size == 2) {
                        registerConnection(gatt, p[0], p[1])
                    } else if (nodeIdHint != null) {
                        registerConnection(gatt, nodeIdHint, handleHint)
                    }
                }
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    private fun processIncomingFrame(raw: String, sourceAddress: String, gatt: BluetoothGatt?) {
        val completeFrame = if (raw.startsWith("LCF:")) {
            reassembleFragment(sourceAddress, raw) ?: return
        } else {
            raw
        }

        val packet = LoRaFrameCodec.decodeWireFrame(completeFrame) ?: return
        if (gatt != null && findConnection(gatt)?.ready != true) {
            registerConnection(gatt, packet.fromNodeId, packet.fromHandle)
        }

        val rssi = _peerRssiEwma.value[packet.fromNodeId]
        activeScope().launch {
            _incomingPackets.emit(
                IncomingPacket(
                    packet = packet,
                    channel = TransportChannel.BLE,
                    rssi = rssi,
                    snr = null,
                    sourceAddress = sourceAddress
                )
            )
            if (packet.type == PacketType.MSG) {
                _incomingMessages.emit(
                    IncomingMessage(packet.fromNodeId, packet.fromHandle, packet.payload, sourceAddress)
                )
            }
        }
    }

    private fun reassembleFragment(sourceAddress: String, raw: String): String? {
        // Formato: LCF:<chunkId>:<idx>/<total>:<data>
        val parts = raw.split(":", limit = 4)
        if (parts.size != 4) return null
        val chunkId = parts[1]
        val indexParts = parts[2].split("/", limit = 2)
        if (indexParts.size != 2) return null
        val idx = indexParts[0].toIntOrNull() ?: return null
        val total = indexParts[1].toIntOrNull() ?: return null
        if (total <= 0 || idx !in 0 until total || total > 64) return null

        val key = "$sourceAddress:$chunkId"
        val acc = fragmentBuffers.computeIfAbsent(key) {
            FragmentAccumulator(total, System.currentTimeMillis())
        }
        acc.chunks[idx] = parts[3]
        return if (acc.chunks.size == acc.total) {
            fragmentBuffers.remove(key)
            buildString {
                for (i in 0 until acc.total) {
                    append(acc.chunks[i] ?: return null)
                }
            }
        } else {
            null
        }
    }

    private fun pruneExpiredFragments() {
        val cutoff = System.currentTimeMillis() - FRAGMENT_TTL_MS
        fragmentBuffers.entries.removeIf { it.value.createdAtMs < cutoff }
    }

    private fun updateRssiEwma(nodeId: String, newRssi: Int) {
        val currentMap = _peerRssiEwma.value.toMutableMap()
        val prev = currentMap[nodeId]
        val smoothed = if (prev == null) {
            newRssi
        } else {
            (EWMA_ALPHA * newRssi + (1f - EWMA_ALPHA) * prev).roundToInt()
        }
        currentMap[nodeId] = smoothed
        _peerRssiEwma.value = currentMap
    }

    private fun registerConnection(gatt: BluetoothGatt, nodeId: String, handle: String) {
        if (nodeId == localNodeId) {
            cleanupConnection(gatt)
            runCatching { gatt.close() }
            return
        }

        val mac = gatt.device.address
        val conn = pendingConnections.remove(mac) ?: findConnection(gatt) ?: return
        val oldEntry = connectedClients.entries.firstOrNull { it.value.gatt === gatt }
        if (oldEntry != null && oldEntry.key != nodeId) {
            connectedClients.remove(oldEntry.key)
        }

        conn.confirmIdentity(nodeId, handle)
        connectedClients[nodeId] = conn
        _connectedNodeIds.value = connectedClients.keys.toSet()

        val peerInfo = PeerInfo(nodeId, handle, conn.device, knownPeers[nodeId]?.rssi ?: 0)
        knownPeers[nodeId] = peerInfo
        _discoveredPeers.value = knownPeers.toMap()
        _state.value = TransportState.CONNECTED
        runCatching { gatt.readRemoteRssi() }
        Log.i(TAG, "Peer registrado: handle=$handle nodeId=$nodeId mac=$mac mtu=${conn.negotiatedMtu}")
    }

    /** Limpia la sesión GATT sin borrar el peer de knownPeers para permitir reconexión. */
    private fun cleanupConnection(gatt: BluetoothGatt) {
        val mac = gatt.device.address
        connectingMacs.remove(mac)
        pendingConnections.remove(mac)?.let { return }

        val entry = connectedClients.entries.firstOrNull { it.value.gatt === gatt }
        if (entry != null) {
            connectedClients.remove(entry.key)
            _connectedNodeIds.value = connectedClients.keys.toSet()
        }
    }

    private fun findConnection(gatt: BluetoothGatt): GattConnection? {
        connectedClients.values.firstOrNull { it.gatt === gatt }?.let { return it }
        return pendingConnections.values.firstOrNull { it.gatt === gatt }
    }

    // ── Envío ─────────────────────────────────────────────────────────

    suspend fun sendWireFrame(toNodeId: String, wireFrame: String): Result<Unit> = withContext(Dispatchers.IO) {
        val conn = connectedClients[toNodeId]
            ?: return@withContext Result.failure(Exception("Peer $toNodeId no conectado por BLE"))

        if (!conn.ready) {
            return@withContext Result.failure(Exception("Peer $toNodeId conectado pero servicios no listos aún"))
        }

        val charRx = conn.gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_RX_UUID)
            ?: return@withContext Result.failure(Exception("Característica RX BLE no encontrada"))

        val maxChunkBytes = max(20, conn.negotiatedMtu - 3)
        val rawBytes = wireFrame.toByteArray(Charsets.UTF_8)
        if (rawBytes.size <= maxChunkBytes) {
            val ok = conn.enqueueWrite(charRx, rawBytes)
            return@withContext if (ok) Result.success(Unit)
            else Result.failure(Exception("writeCharacteristic BLE falló o sin ACK"))
        }

        val chunkId = UUID.randomUUID().toString().take(4)
        val headerOverhead = "LCF:$chunkId:99/99:".toByteArray(Charsets.UTF_8).size
        val payloadLimit = max(12, maxChunkBytes - headerOverhead)
        val slices = splitUtf8ByByteLimit(wireFrame, payloadLimit)
        val total = slices.size

        for (i in 0 until total) {
            val fragment = "LCF:$chunkId:$i/$total:${slices[i]}".toByteArray(Charsets.UTF_8)
            if (!conn.enqueueWrite(charRx, fragment)) {
                return@withContext Result.failure(Exception("Fallo enviando fragmento BLE $i/$total"))
            }
        }
        Result.success(Unit)
    }

    suspend fun sendMessage(toNodeId: String, content: String): Result<Unit> {
        val packet = MeshPacket(
            version = 2,
            msgId = UUID.randomUUID().toString().take(8),
            type = PacketType.MSG,
            fromNodeId = localNodeId,
            fromHandle = localHandle,
            payload = content
        )
        return sendWireFrame(toNodeId, LoRaFrameCodec.encodeWireFrame(packet))
    }

    private fun splitUtf8ByByteLimit(text: String, maxBytes: Int): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var currentBytes = 0
        for (ch in text) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (currentBytes + chBytes > maxBytes && sb.isNotEmpty()) {
                out.add(sb.toString())
                sb.setLength(0)
                currentBytes = 0
            }
            sb.append(ch)
            currentBytes += chBytes
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    fun isConnectedTo(nodeId: String): Boolean = connectedClients.containsKey(nodeId)
    fun connectedNodeIds(): Set<String> = connectedClients.keys.toSet()

    private class FragmentAccumulator(
        val total: Int,
        val createdAtMs: Long,
        val chunks: ConcurrentHashMap<Int, String> = ConcurrentHashMap()
    )

    private class GattConnection(
        val gatt: BluetoothGatt,
        val device: BluetoothDevice,
        initialNodeIdHint: String?,
        val handleHint: String?
    ) {
        var nodeId: String? = initialNodeIdHint
            private set
        var handle: String? = handleHint
            private set
        var ready: Boolean = false
            private set
        @Volatile
        var negotiatedMtu: Int = 23

        private val writeMutex = Mutex()
        private val ackLock = Any()
        private var pendingAck: CompletableDeferred<Boolean>? = null

        fun confirmIdentity(nodeId: String, handle: String) {
            this.nodeId = nodeId
            this.handle = handle
            this.ready = true
        }

        fun onWriteResult(success: Boolean) {
            synchronized(ackLock) {
                pendingAck?.complete(success)
                pendingAck = null
            }
        }

        suspend fun enqueueWrite(
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ): Boolean = writeMutex.withLock {
            val ack = CompletableDeferred<Boolean>()
            synchronized(ackLock) { pendingAck = ack }

            val initiated: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(
                    characteristic,
                    value,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = value
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(characteristic)
            }

            if (!initiated) {
                synchronized(ackLock) { pendingAck = null }
                return@withLock false
            }

            val result = withTimeoutOrNull(WRITE_ACK_TIMEOUT_MS) { ack.await() }
            synchronized(ackLock) { pendingAck = null }
            result ?: false
        }
    }
}

data class PeerInfo(
    val nodeId: String,
    val handle: String,
    val device: BluetoothDevice,
    val rssi: Int,
    val connectedAt: Long = System.currentTimeMillis()
)

data class IncomingMessage(
    val fromNodeId: String,
    val fromHandle: String,
    val content: String,
    val deviceAddress: String
)
