package com.lockchat.app.ui.screens.diagnostico

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.data.transport.ble.BleTransport
import com.lockchat.app.data.transport.ble.PeerInfo
import com.lockchat.app.domain.model.*
import com.lockchat.app.domain.repository.IdentityRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DiagnosticoUiState(
    val localNodeId: String = "?",
    val localHandle: String = "?",
    val bleState: TransportState = TransportState.DISCONNECTED,
    val activeTransport: TransportUiState = TransportUiState.SIN_TRANSPORTE,
    val policy: TransportPolicy = TransportPolicy.AUTO,
    val usbState: UsbConnectionState = UsbConnectionState.DISCONNECTED,
    val usbDeviceInfo: UsbDeviceInfo? = null,
    val nodeInfo: NodeInfo? = null,
    val loraError: String? = null,
    val discoveredPeers: Map<String, PeerInfo> = emptyMap(),
    val connectedNodeIds: Set<String> = emptySet(),
    val connectedPeers: Map<String, String> = emptyMap(),
    val peerMetrics: Map<String, LinkMetric> = emptyMap(),
    val bluetoothEnabled: Boolean = false,
    val logLines: List<String> = emptyList()
)

@HiltViewModel
class DiagnosticoViewModel @Inject constructor(
    private val transportManager: TransportManager,
    private val bleTransport: BleTransport,
    private val identityRepository: IdentityRepository
) : ViewModel() {

    private val _logLines = MutableStateFlow<List<String>>(emptyList())

    init {
        viewModelScope.launch {
            identityRepository.observeIdentity().filterNotNull().collect { identity ->
                addLog("Identidad: ${identity.handle} (${identity.nodeId})")
            }
        }
        viewModelScope.launch {
            transportManager.transportEvents.collect { event ->
                val text = when (event) {
                    is TransportEvent.SwitchedToLora -> "Conmutado a LoRa (${event.nodeId}): ${event.reason}"
                    is TransportEvent.SwitchedToBle -> "Conmutado a BLE (${event.nodeId}): ${event.reason}"
                    is TransportEvent.UsbFallbackToBle -> "USB Fallback: ${event.reason}"
                    is TransportEvent.UsbReady -> "USB listo: ${event.deviceInfo.productName} (${event.deviceInfo.baudRate} bps)"
                }
                addLog(text)
            }
        }
        viewModelScope.launch {
            transportManager.loRaUsbTransport.usbState.collect { st ->
                addLog("Estado USB-C: ${st.name}")
            }
        }
        viewModelScope.launch {
            bleTransport.state.collect { st ->
                addLog("Estado BLE: ${st.name}")
            }
        }
    }

    fun addLog(msg: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        _logLines.value = (listOf("[$ts] $msg") + _logLines.value).take(200)
    }

    fun clearLog() {
        _logLines.value = emptyList()
    }

    fun setPolicy(policy: TransportPolicy) {
        transportManager.setPolicy(policy)
        addLog("Política cambiada a ${policy.name}")
    }

    fun rescanUsb() {
        addLog("Re-escaneando puerto USB-C...")
        transportManager.rescanUsb()
    }

    fun requestUsbPermission() {
        addLog("Solicitando permiso USB...")
        transportManager.requestUsbPermission()
    }

    val uiState: StateFlow<DiagnosticoUiState> = combine(
        transportManager.activeTransport,
        transportManager.policy,
        transportManager.connectedPeers,
        transportManager.peerMetrics,
        bleTransport.state,
        bleTransport.discoveredPeers,
        bleTransport.connectedNodeIds,
        transportManager.loRaUsbTransport.usbState,
        transportManager.loRaUsbTransport.usbDeviceInfo,
        transportManager.loRaUsbTransport.nodeInfo,
        transportManager.loRaUsbTransport.lastError,
        _logLines
    ) { values ->
        val activeTransport = values[0] as TransportUiState
        val policy = values[1] as TransportPolicy
        @Suppress("UNCHECKED_CAST")
        val connectedPeers = values[2] as Map<String, String>
        @Suppress("UNCHECKED_CAST")
        val peerMetrics = values[3] as Map<String, LinkMetric>
        val bleState = values[4] as TransportState
        @Suppress("UNCHECKED_CAST")
        val discoveredPeers = values[5] as Map<String, PeerInfo>
        @Suppress("UNCHECKED_CAST")
        val connectedNodeIds = values[6] as Set<String>
        val usbState = values[7] as UsbConnectionState
        val usbDeviceInfo = values[8] as UsbDeviceInfo?
        val nodeInfo = values[9] as NodeInfo?
        val loraError = values[10] as String?
        @Suppress("UNCHECKED_CAST")
        val logLines = values[11] as List<String>

        val identity = identityRepository.observeIdentity().value
        DiagnosticoUiState(
            localNodeId = identity?.nodeId ?: "?",
            localHandle = identity?.handle ?: "?",
            bleState = bleState,
            activeTransport = activeTransport,
            policy = policy,
            usbState = usbState,
            usbDeviceInfo = usbDeviceInfo,
            nodeInfo = nodeInfo,
            loraError = loraError,
            discoveredPeers = discoveredPeers,
            connectedNodeIds = connectedNodeIds,
            connectedPeers = connectedPeers,
            peerMetrics = peerMetrics,
            bluetoothEnabled = bleState != TransportState.DISCONNECTED || discoveredPeers.isNotEmpty(),
            logLines = logLines
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DiagnosticoUiState()
    )
}
