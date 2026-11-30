package com.lockchat.app.data.transport.lora

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import com.lockchat.app.domain.model.IncomingPacket
import com.lockchat.app.domain.model.MeshPacket
import com.lockchat.app.domain.model.NodeInfo
import com.lockchat.app.domain.model.PacketType
import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.domain.model.TransportState
import com.lockchat.app.domain.model.UsbConnectionState
import com.lockchat.app.domain.model.UsbDeviceInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LoRaUsbTransport — driver USB-C serial real para módulos LoRa (ESP32 + SX127x/SX126x).
 *
 * Gestiona detección (CP210x, CH340/CH9102/CH343, ESP32 CDC nativo, FTDI), permisos USB,
 * apertura serial con fallback de baud rate (115200 -> 9600), handshake AT/AT+INFO/AT+NODE,
 * lectura asíncrona por líneas UTF-8, watchdog de salud y reconexión con backoff.
 */
@Singleton
class LoRaUsbTransport @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "LoRaUsbTransport"
        const val ACTION_USB_PERMISSION = "com.lockchat.app.USB_PERMISSION"
        const val DEFAULT_BAUD_RATE = 115200
        const val FALLBACK_BAUD_RATE = 9600

        private const val AT_HANDSHAKE_TIMEOUT_MS = 1_500L
        private const val AT_HANDSHAKE_ATTEMPTS = 3
        private const val AT_INFO_TRAILING_OK_MS = 50L
        private const val AT_SEND_TIMEOUT_MS = 4_000L
        private const val WATCHDOG_INTERVAL_MS = 10_000L
        private const val WATCHDOG_AT_TIMEOUT_MS = 2_000L
        private const val WATCHDOG_MAX_FAILURES = 2
        private const val WRITE_TIMEOUT_MS = 2_000
        private const val MAX_RX_LINE_BYTES = 8_192
        private val RECONNECT_BACKOFF_MS = longArrayOf(2_000L, 5_000L, 10_000L, 30_000L)
    }

    private val _state = MutableStateFlow(TransportState.DISCONNECTED)
    val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _usbState = MutableStateFlow(UsbConnectionState.DISCONNECTED)
    val usbState: StateFlow<UsbConnectionState> = _usbState.asStateFlow()

    private val _usbDeviceInfo = MutableStateFlow<UsbDeviceInfo?>(null)
    val usbDeviceInfo: StateFlow<UsbDeviceInfo?> = _usbDeviceInfo.asStateFlow()

    private val _nodeInfo = MutableStateFlow<NodeInfo?>(null)
    val nodeInfo: StateFlow<NodeInfo?> = _nodeInfo.asStateFlow()

    private val _isLoRaAvailable = MutableStateFlow(false)
    val isLoRaAvailable: StateFlow<Boolean> = _isLoRaAvailable.asStateFlow()

    private val _canSend = MutableStateFlow(false)
    val canSend: StateFlow<Boolean> = _canSend.asStateFlow()

    private val _incomingPackets = MutableSharedFlow<IncomingPacket>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val incomingPackets: SharedFlow<IncomingPacket> = _incomingPackets.asSharedFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    var localNodeId: String = ""
    var localHandle: String = ""

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private val customProbeTable = ProbeTable().apply {
        addProduct(0x303A, 0x1001, CdcAcmSerialDriver::class.java)
        addProduct(0x303A, 0x0002, CdcAcmSerialDriver::class.java)
        addProduct(0x1A86, 0x55D4, CdcAcmSerialDriver::class.java)
        addProduct(0x1A86, 0x55D3, CdcAcmSerialDriver::class.java)
    }
    private val customProber = UsbSerialProber(customProbeTable)

    private val scopeLock = Any()
    private var scope: CoroutineScope? = null

    private val atCommandMutex = Mutex()
    private val connectionMutex = Mutex()
    private val portLock = Any()
    private val rxLock = Any()

    private var activeDriver: UsbSerialDriver? = null
    private var activeDevice: UsbDevice? = null
    private var activeConnection: UsbDeviceConnection? = null
    private var activePort: UsbSerialPort? = null
    private var activeIoManager: SerialInputOutputManager? = null

    @Volatile
    private var closingIntentionally = false

    @Volatile
    private var lastReadTimestampMs = 0L

    private var requestedPermissionDeviceId: Int? = null
    private var connectJob: Job? = null
    private var watchdogJob: Job? = null
    private var reconnectJob: Job? = null

    private val rxLineBuffer = ByteArrayOutputStream(512)
    private val atResponseChannel = Channel<LoRaSerialEvent>(Channel.UNLIMITED)

    private fun activeScope(): CoroutineScope = synchronized(scopeLock) {
        val current = scope
        if (current != null && current.isActive) {
            current
        } else {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        }
    }

    /**
     * Detecta dispositivos USB seriales compatibles, solicita permiso si es necesario
     * e inicia apertura + handshake AT cuando tiene permiso.
     */
    fun detectDevice(autoRequestPermission: Boolean = true) {
        val drivers = findAllSerialDrivers()
        if (drivers.isEmpty()) {
            Log.i(TAG, "No se detectó dispositivo USB serial")
            cancelBackgroundJobs()
            closePortOnly()
            resetDisconnectedState(clearError = true)
            return
        }

        val driver = drivers.first()
        val device = driver.device
        Log.i(TAG, "Dispositivo USB detectado: ${device.deviceName} (${device.productName ?: device.manufacturerName})")

        val currentUsbState = _usbState.value
        val alreadyManagingSameDevice = synchronized(portLock) {
            activeDevice?.deviceId == device.deviceId && activePort?.isOpen == true
        }
        if (alreadyManagingSameDevice && (
                currentUsbState == UsbConnectionState.HEALTHY ||
                    currentUsbState == UsbConnectionState.CONNECTING ||
                    currentUsbState == UsbConnectionState.HANDSHAKING
                )
        ) {
            return
        }

        if (!usbManager.hasPermission(device)) {
            Log.w(TAG, "Sin permiso USB para ${device.deviceName}")
            _isLoRaAvailable.value = false
            _canSend.value = false
            _usbDeviceInfo.value = buildDeviceInfo(driver, device, DEFAULT_BAUD_RATE)
            _usbState.value = UsbConnectionState.DETECTED_NO_PERMISSION
            _state.value = TransportState.DISCONNECTED

            if (autoRequestPermission && requestedPermissionDeviceId != device.deviceId) {
                requestedPermissionDeviceId = device.deviceId
                requestUsbPermission(device)
            }
            return
        }

        requestedPermissionDeviceId = null
        _isLoRaAvailable.value = true
        _lastError.value = null
        startConnect(driver)
    }

    /**
     * Solicita explícitamente permiso USB para el primer dispositivo compatible conectado (botón UI).
     */
    fun requestPermissionForConnectedDevice() {
        val driver = findAllSerialDrivers().firstOrNull()
        if (driver == null) {
            resetDisconnectedState(clearError = false)
            _lastError.value = "No hay módulo LoRa USB conectado"
            return
        }

        val device = driver.device
        if (usbManager.hasPermission(device)) {
            _isLoRaAvailable.value = true
            _lastError.value = null
            startConnect(driver)
            return
        }

        _usbDeviceInfo.value = buildDeviceInfo(driver, device, DEFAULT_BAUD_RATE)
        _usbState.value = UsbConnectionState.DETECTED_NO_PERMISSION
        _state.value = TransportState.DISCONNECTED
        requestedPermissionDeviceId = device.deviceId
        requestUsbPermission(device)
    }

    /**
     * Callback del broadcast [ACTION_USB_PERMISSION] con la respuesta del usuario.
     */
    fun onPermissionResult(device: UsbDevice?, granted: Boolean) {
        requestedPermissionDeviceId = null
        if (!granted) {
            Log.w(TAG, "Permiso USB denegado por el usuario")
            _isLoRaAvailable.value = false
            _canSend.value = false
            _usbState.value = UsbConnectionState.PERMISSION_DENIED
            _state.value = TransportState.DISCONNECTED
            _lastError.value = "Permiso USB denegado"
            return
        }

        val driver = device?.let { probeSingleDevice(it) } ?: findAllSerialDrivers().firstOrNull()
        if (driver == null) {
            _isLoRaAvailable.value = false
            _canSend.value = false
            _usbState.value = UsbConnectionState.ERROR
            _state.value = TransportState.ERROR
            _lastError.value = "Dispositivo USB sin driver serial compatible"
            return
        }

        _isLoRaAvailable.value = true
        _lastError.value = null
        startConnect(driver)
    }

    /**
     * Envía un [MeshPacket] codificado como LC2 sobre `AT+SEND`, serializado con [Mutex].
     */
    suspend fun sendPacket(toNodeId: String, packet: MeshPacket): Result<Unit> {
        if (toNodeId.isBlank()) {
            return Result.failure(IllegalArgumentException("toNodeId vacío"))
        }
        if (!_canSend.value) {
            return Result.failure(IllegalStateException("LoRa USB no disponible o handshake incompleto"))
        }

        val wireFrame = LoRaFrameCodec.encodeWireFrame(packet)
        val atCommand = LoRaFrameCodec.buildAtSendCommand(toNodeId, wireFrame)

        return atCommandMutex.withLock {
            val port = synchronized(portLock) { activePort }
            if (!_canSend.value || port == null || !port.isOpen) {
                return@withLock Result.failure(IllegalStateException("Puerto serial LoRa cerrado"))
            }

            drainAtResponses()
            try {
                writeRawBytes(port, atCommand.toByteArray(Charsets.UTF_8))
            } catch (e: IOException) {
                Log.e(TAG, "Error escribiendo AT+SEND en puerto serial", e)
                _lastError.value = e.message ?: "Error de escritura USB"
                handleUnexpectedDisconnect(e.message ?: "Error de escritura USB")
                return@withLock Result.failure(e)
            }

            val response = awaitAtResponse(AT_SEND_TIMEOUT_MS) { event ->
                event is LoRaSerialEvent.Ok || event is LoRaSerialEvent.Error
            }

            when (response) {
                is LoRaSerialEvent.Ok -> Result.success(Unit)
                is LoRaSerialEvent.Error -> Result.failure(IOException("LoRa AT error: ${response.code}"))
                else -> Result.failure(IOException("Timeout esperando confirmación AT+SEND"))
            }
        }
    }

    /**
     * Envía un mensaje de texto encapsulado en [MeshPacket] v2.
     */
    suspend fun sendMessage(toNodeId: String, content: String): Result<Unit> {
        val packet = MeshPacket(
            version = 2,
            msgId = UUID.randomUUID().toString().take(8),
            type = PacketType.MSG,
            fromNodeId = localNodeId,
            fromHandle = localHandle,
            payload = content
        )
        return sendPacket(toNodeId, packet)
    }

    /**
     * Maneja la desconexión física de un dispositivo USB de forma idempotente.
     */
    fun onDeviceDetached() {
        val remainingIds = findAllSerialDrivers().map { it.device.deviceId }.toSet()
        val currentId = synchronized(portLock) { activeDevice?.deviceId }

        if (remainingIds.isEmpty() || currentId == null || currentId !in remainingIds) {
            Log.i(TAG, "Dispositivo USB desconectado")
            cancelBackgroundJobs()
            closePortOnly()
            resetDisconnectedState(clearError = true)
        }
    }

    /**
     * Cierra el transporte USB serial y libera recursos de forma limpia e idempotente.
     */
    fun close() {
        cancelBackgroundJobs()
        synchronized(scopeLock) {
            scope?.cancel()
            scope = null
        }
        closePortOnly()
        resetDisconnectedState(clearError = true)
        Log.i(TAG, "LoRaUsbTransport cerrado")
    }

    private fun startConnect(driver: UsbSerialDriver) {
        reconnectJob?.cancel()
        connectJob?.cancel()
        connectJob = activeScope().launch {
            val connected = connectAndHandshake(driver)
            if (!connected && isDevicePresent(driver.device.deviceId)) {
                scheduleReconnectIfDevicePresent()
            }
        }
    }

    private suspend fun connectAndHandshake(driver: UsbSerialDriver): Boolean = connectionMutex.withLock {
        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            _isLoRaAvailable.value = false
            _canSend.value = false
            _usbState.value = UsbConnectionState.DETECTED_NO_PERMISSION
            _state.value = TransportState.DISCONNECTED
            return@withLock false
        }

        val baudCandidates = listOf(DEFAULT_BAUD_RATE, FALLBACK_BAUD_RATE)
        var lastFailureMessage = "Handshake AT fallido"

        for (baudRate in baudCandidates) {
            if (!isDevicePresent(device.deviceId)) {
                resetDisconnectedState(clearError = false)
                return@withLock false
            }

            closePortOnly()
            watchdogJob?.cancel()

            _usbState.value = UsbConnectionState.CONNECTING
            _state.value = TransportState.CONNECTING
            _canSend.value = false
            _usbDeviceInfo.value = buildDeviceInfo(driver, device, baudRate)

            val opened = openSerialPort(driver, baudRate)
            if (!opened) {
                lastFailureMessage = "No se pudo abrir puerto serial a $baudRate bps"
                closePortOnly()
                continue
            }

            _usbState.value = UsbConnectionState.HANDSHAKING
            val handshakeResult = performAtHandshake()
            if (handshakeResult.isSuccess) {
                _usbDeviceInfo.value = buildDeviceInfo(driver, device, baudRate)
                _usbState.value = UsbConnectionState.HEALTHY
                _state.value = TransportState.CONNECTED
                _isLoRaAvailable.value = true
                _canSend.value = true
                _lastError.value = null
                startWatchdog()
                Log.i(TAG, "LoRa USB saludable a $baudRate bps (${device.deviceName})")
                return@withLock true
            }

            lastFailureMessage = handshakeResult.exceptionOrNull()?.message ?: "Handshake AT fallido a $baudRate bps"
            Log.w(TAG, "Handshake fallido a $baudRate bps: $lastFailureMessage")
            closePortOnly()
        }

        _canSend.value = false
        _nodeInfo.value = null
        _usbState.value = UsbConnectionState.ERROR
        _state.value = TransportState.ERROR
        _lastError.value = lastFailureMessage
        return@withLock false
    }

    private fun openSerialPort(driver: UsbSerialDriver, baudRate: Int): Boolean {
        val device = driver.device
        val port = driver.ports.firstOrNull() ?: return false
        var connection: UsbDeviceConnection? = null
        return try {
            connection = usbManager.openDevice(device) ?: return false
            port.open(connection)
            port.setParameters(
                baudRate,
                UsbSerialPort.DATABITS_8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )
            runCatching { port.dtr = false }
            runCatching { port.rts = false }
            runCatching { port.purgeHwBuffers(true, true) }

            synchronized(rxLock) {
                rxLineBuffer.reset()
            }
            drainAtResponses()
            lastReadTimestampMs = System.currentTimeMillis()
            closingIntentionally = false

            val ioManager = SerialInputOutputManager(port, createSerialListener(port))
            synchronized(portLock) {
                activeDriver = driver
                activeDevice = device
                activeConnection = connection
                activePort = port
                activeIoManager = ioManager
            }
            ioManager.start()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error abriendo puerto USB a $baudRate bps", e)
            runCatching { port.close() }
            runCatching { connection?.close() }
            false
        }
    }

    private suspend fun performAtHandshake(): Result<Unit> = atCommandMutex.withLock {
        val port = synchronized(portLock) { activePort }
            ?: return@withLock Result.failure(IOException("Puerto serial no abierto"))

        var atOk = false
        for (attempt in 1..AT_HANDSHAKE_ATTEMPTS) {
            drainAtResponses()
            try {
                writeRawBytes(port, "AT\r\n".toByteArray(Charsets.UTF_8))
            } catch (e: IOException) {
                return@withLock Result.failure(e)
            }
            val event = awaitAtResponse(AT_HANDSHAKE_TIMEOUT_MS) {
                it is LoRaSerialEvent.Ok || it is LoRaSerialEvent.Error
            }
            if (event is LoRaSerialEvent.Ok) {
                atOk = true
                break
            }
            Log.d(TAG, "Intento AT $attempt/$AT_HANDSHAKE_ATTEMPTS sin OK ($event)")
        }
        if (!atOk) {
            return@withLock Result.failure(IOException("Sin respuesta OK tras $AT_HANDSHAKE_ATTEMPTS intentos AT"))
        }

        drainAtResponses()
        try {
            writeRawBytes(port, "AT+INFO\r\n".toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            return@withLock Result.failure(e)
        }
        val infoEvent = awaitAtResponse(AT_HANDSHAKE_TIMEOUT_MS) {
            it is LoRaSerialEvent.Info || it is LoRaSerialEvent.Error
        }
        if (infoEvent !is LoRaSerialEvent.Info) {
            return@withLock Result.failure(IOException("AT+INFO falló o expiró ($infoEvent)"))
        }
        _nodeInfo.value = infoEvent.nodeInfo
        // Algunos firmwares emiten OK inmediatamente después de +INFO=...
        awaitAtResponse(AT_INFO_TRAILING_OK_MS) { it is LoRaSerialEvent.Ok }

        val nodeId = localNodeId.trim()
        if (nodeId.isNotEmpty()) {
            drainAtResponses()
            try {
                writeRawBytes(port, "AT+NODE=$nodeId\r\n".toByteArray(Charsets.UTF_8))
            } catch (e: IOException) {
                return@withLock Result.failure(e)
            }
            val nodeEvent = awaitAtResponse(AT_HANDSHAKE_TIMEOUT_MS) {
                it is LoRaSerialEvent.Ok || it is LoRaSerialEvent.Error
            }
            if (nodeEvent !is LoRaSerialEvent.Ok) {
                return@withLock Result.failure(IOException("AT+NODE=$nodeId falló ($nodeEvent)"))
            }
        }

        Result.success(Unit)
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = activeScope().launch {
            var consecutiveFailures = 0
            while (isActive && _usbState.value == UsbConnectionState.HEALTHY) {
                delay(WATCHDOG_INTERVAL_MS)
                if (_usbState.value != UsbConnectionState.HEALTHY) break

                val elapsed = System.currentTimeMillis() - lastReadTimestampMs
                if (elapsed <= WATCHDOG_INTERVAL_MS) {
                    consecutiveFailures = 0
                    continue
                }

                val pingOk = sendWatchdogAt()
                if (pingOk) {
                    consecutiveFailures = 0
                } else {
                    consecutiveFailures++
                    Log.w(TAG, "Watchdog AT fallido ($consecutiveFailures/$WATCHDOG_MAX_FAILURES)")
                    if (consecutiveFailures >= WATCHDOG_MAX_FAILURES) {
                        _lastError.value = "Módulo LoRa sin respuesta (watchdog)"
                        handleUnexpectedDisconnect("Módulo LoRa sin respuesta (watchdog)")
                        break
                    }
                }
            }
        }
    }

    private suspend fun sendWatchdogAt(): Boolean = atCommandMutex.withLock {
        val port = synchronized(portLock) { activePort }
        if (_usbState.value != UsbConnectionState.HEALTHY || port == null || !port.isOpen) {
            return@withLock false
        }
        drainAtResponses()
        try {
            writeRawBytes(port, "AT\r\n".toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.w(TAG, "Error enviando ping watchdog AT", e)
            return@withLock false
        }
        val response = awaitAtResponse(WATCHDOG_AT_TIMEOUT_MS) {
            it is LoRaSerialEvent.Ok || it is LoRaSerialEvent.Error
        }
        response is LoRaSerialEvent.Ok
    }

    private fun handleUnexpectedDisconnect(reason: String) {
        _canSend.value = false
        _lastError.value = reason
        watchdogJob?.cancel()
        val trackedDeviceId = synchronized(portLock) { activeDevice?.deviceId }
        closePortOnly()

        val stillAttached = if (trackedDeviceId != null) {
            isDevicePresent(trackedDeviceId)
        } else {
            findAllSerialDrivers().isNotEmpty()
        }

        if (stillAttached) {
            _usbState.value = UsbConnectionState.UNRESPONSIVE
            _state.value = TransportState.DISCONNECTED
            scheduleReconnectIfDevicePresent()
        } else {
            resetDisconnectedState(clearError = false)
        }
    }

    private fun scheduleReconnectIfDevicePresent() {
        reconnectJob?.cancel()
        reconnectJob = activeScope().launch {
            var attempt = 0
            while (isActive) {
                val delayMs = RECONNECT_BACKOFF_MS[attempt.coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)]
                attempt++
                delay(delayMs)

                val driver = findAllSerialDrivers().firstOrNull()
                if (driver == null) {
                    resetDisconnectedState(clearError = false)
                    break
                }
                if (!usbManager.hasPermission(driver.device)) {
                    _isLoRaAvailable.value = false
                    _canSend.value = false
                    _usbState.value = UsbConnectionState.DETECTED_NO_PERMISSION
                    _state.value = TransportState.DISCONNECTED
                    break
                }
                if (connectAndHandshake(driver)) {
                    break
                }
            }
        }
    }

    private fun createSerialListener(boundPort: UsbSerialPort): SerialInputOutputManager.Listener {
        return object : SerialInputOutputManager.Listener {
            override fun onNewData(data: ByteArray) {
                lastReadTimestampMs = System.currentTimeMillis()
                val completedLines = mutableListOf<String>()

                synchronized(rxLock) {
                    for (byte in data) {
                        if (byte == '\n'.code.toByte()) {
                            val rawBytes = rxLineBuffer.toByteArray()
                            rxLineBuffer.reset()
                            val line = String(rawBytes, Charsets.UTF_8).trimEnd('\r')
                            if (line.isNotEmpty()) {
                                completedLines.add(line)
                            }
                        } else if (rxLineBuffer.size() < MAX_RX_LINE_BYTES) {
                            rxLineBuffer.write(byte.toInt())
                        } else {
                            // Descartar línea desbordada para proteger memoria
                            rxLineBuffer.reset()
                        }
                    }
                }

                for (line in completedLines) {
                    processIncomingSerialLine(line)
                }
            }

            override fun onRunError(e: Exception) {
                val isCurrentPort = synchronized(portLock) { activePort === boundPort }
                if (closingIntentionally || !isCurrentPort) return

                Log.e(TAG, "Error en SerialInputOutputManager", e)
                _canSend.value = false
                val msg = e.message ?: "Error de lectura serial USB"
                activeScope().launch {
                    handleUnexpectedDisconnect(msg)
                }
            }
        }
    }

    private fun processIncomingSerialLine(line: String) {
        when (val event = LoRaFrameCodec.parseIncomingLine(line)) {
            is LoRaSerialEvent.Received -> {
                val packet = LoRaFrameCodec.decodeWireFrame(event.payload)
                if (packet != null) {
                    _incomingPackets.tryEmit(
                        IncomingPacket(
                            packet = packet,
                            channel = TransportChannel.LORA,
                            rssi = event.rssi,
                            snr = event.snr,
                            sourceAddress = event.fromNodeId
                        )
                    )
                } else {
                    Log.w(TAG, "Trama LoRa descartada (CRC o formato inválido) de ${event.fromNodeId}")
                }
            }
            is LoRaSerialEvent.Ok,
            is LoRaSerialEvent.Error,
            is LoRaSerialEvent.Info -> {
                atResponseChannel.trySend(event)
            }
            is LoRaSerialEvent.Unknown -> {
                Log.d(TAG, "Serial RX no reconocido: ${event.raw}")
            }
        }
    }

    private suspend fun writeRawBytes(port: UsbSerialPort, bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            port.write(bytes, WRITE_TIMEOUT_MS)
        }
    }

    private suspend fun awaitAtResponse(
        timeoutMs: Long,
        predicate: (LoRaSerialEvent) -> Boolean
    ): LoRaSerialEvent? {
        return withTimeoutOrNull(timeoutMs) {
            while (true) {
                val event = atResponseChannel.receive()
                if (predicate(event)) return@withTimeoutOrNull event
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
    }

    private fun drainAtResponses() {
        while (atResponseChannel.tryReceive().isSuccess) {
            // Descartar eventos AT previos antes de emitir un nuevo comando
        }
    }

    private fun requestUsbPermission(device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val permissionIntent = PendingIntent.getBroadcast(context, 0, intent, flags)
        usbManager.requestPermission(device, permissionIntent)
    }

    private fun findAllSerialDrivers(): List<UsbSerialDriver> {
        val customDrivers = customProber.findAllDrivers(usbManager)
        val defaultDrivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        return (customDrivers + defaultDrivers).distinctBy { it.device.deviceId }
    }

    private fun probeSingleDevice(device: UsbDevice): UsbSerialDriver? {
        return customProber.probeDevice(device)
            ?: UsbSerialProber.getDefaultProber().probeDevice(device)
    }

    private fun isDevicePresent(deviceId: Int): Boolean {
        return usbManager.deviceList.values.any { it.deviceId == deviceId }
    }

    private fun buildDeviceInfo(
        driver: UsbSerialDriver,
        device: UsbDevice,
        baudRate: Int
    ): UsbDeviceInfo {
        return UsbDeviceInfo(
            deviceName = device.deviceName,
            productName = device.productName ?: device.manufacturerName ?: "USB Serial",
            vendorId = device.vendorId,
            productId = device.productId,
            driverName = driver.javaClass.simpleName,
            baudRate = baudRate
        )
    }

    private fun cancelBackgroundJobs() {
        connectJob?.cancel()
        connectJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun closePortOnly() {
        closingIntentionally = true
        val ioManager: SerialInputOutputManager?
        val port: UsbSerialPort?
        val connection: UsbDeviceConnection?

        synchronized(portLock) {
            ioManager = activeIoManager
            port = activePort
            connection = activeConnection
            activeIoManager = null
            activePort = null
            activeConnection = null
            activeDriver = null
            activeDevice = null
        }

        runCatching { ioManager?.listener = null }
        runCatching { ioManager?.stop() }
        runCatching { port?.close() }
        runCatching { connection?.close() }
        synchronized(rxLock) {
            rxLineBuffer.reset()
        }
        drainAtResponses()
    }

    private fun resetDisconnectedState(clearError: Boolean) {
        requestedPermissionDeviceId = null
        _isLoRaAvailable.value = false
        _canSend.value = false
        _usbDeviceInfo.value = null
        _nodeInfo.value = null
        _usbState.value = UsbConnectionState.DISCONNECTED
        _state.value = TransportState.DISCONNECTED
        if (clearError) {
            _lastError.value = null
        }
    }
}
