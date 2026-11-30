package com.lockchat.app.ui.screens.addcontact

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.domain.model.Contact
import com.lockchat.app.domain.pairing.PairingPayloadCodec
import com.lockchat.app.domain.repository.ContactRepository
import com.lockchat.app.domain.repository.IdentityRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AddContactUiState(
    val activeTab: Int             = 0,       // 0 = Escanear QR, 1 = Llave, 2 = Mi QR
    val manualKeyInput: String     = "",
    val previewContact: Contact?   = null,
    val previewFingerprint: String = "",
    val alreadyExists: Boolean     = false,
    val nearbyStatus: String?      = null,
    val myQrData: String           = "",
    val myFingerprint: String      = "",
    val myHandle: String           = "",
    val scanLockKey: Int           = 0,
    val isLoading: Boolean         = false,
    val isSuccess: Boolean         = false,
    val errorMessage: String?      = null
)

@HiltViewModel
class AddContactViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    private val identityRepository: IdentityRepository,
    private val transportManager: TransportManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(AddContactUiState())
    val uiState: StateFlow<AddContactUiState> = _uiState.asStateFlow()

    private var localNodeId: String = ""

    init {
        viewModelScope.launch {
            val identity = identityRepository.observeIdentity().value
                ?: identityRepository.loadIdentity().getOrNull()
            if (identity != null) {
                localNodeId = identity.nodeId
                val key = if (identity.publicKey.isNotBlank()) {
                    runCatching {
                        PairingPayloadCodec.encodeV2(identity.nodeId, identity.handle, identity.publicKey)
                    }.getOrDefault("")
                } else {
                    ""
                }
                _uiState.update {
                    it.copy(
                        myQrData = key,
                        myFingerprint = identity.fingerprint,
                        myHandle = identity.handle
                    )
                }
            }
        }
    }

    fun onTabSelected(tab: Int) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null) }
    }

    fun onManualKeyChanged(value: String) {
        _uiState.update { it.copy(manualKeyInput = value, errorMessage = null) }
    }

    fun onSubmitManualKey() {
        parseAndPreview(_uiState.value.manualKeyInput)
    }

    fun onQrScanned(rawValue: String) {
        parseAndPreview(rawValue)
    }

    fun onQrImageError(message: String) {
        _uiState.update { it.copy(errorMessage = message, scanLockKey = it.scanLockKey + 1) }
    }

    private fun parseAndPreview(rawValue: String) {
        val decoded = PairingPayloadCodec.decode(rawValue)
        decoded.fold(
            onSuccess = { payload ->
                if (payload.nodeId == localNodeId && localNodeId.isNotBlank()) {
                    _uiState.update {
                        it.copy(
                            errorMessage = "Ese código pertenece a tu propio nodo",
                            scanLockKey = it.scanLockKey + 1
                        )
                    }
                    return
                }
                viewModelScope.launch {
                    val existing = contactRepository.findById(payload.nodeId)
                    val metric = transportManager.peerMetrics.value[payload.nodeId]
                    val discovered = transportManager.bleTransport.discoveredPeers.value[payload.nodeId]
                    val loraReady = transportManager.loRaUsbTransport.canSend.value
                    val nearby = when {
                        metric?.bleConnected == true && metric.bleRssiEwma != null ->
                            "DETECTADO EN BLE (${metric.bleRssiEwma} dBm)"
                        discovered != null ->
                            "DETECTADO EN BLE (${discovered.rssi} dBm)"
                        loraReady ->
                            "LISTO PARA ENLACE LoRa USB"
                        else -> null
                    }
                    val contact = Contact(
                        nodeId = payload.nodeId,
                        handle = payload.handle,
                        publicKey = payload.publicKey,
                        verified = payload.version >= 2
                    )
                    _uiState.update {
                        it.copy(
                            previewContact = contact,
                            previewFingerprint = contact.fingerprint,
                            alreadyExists = existing != null,
                            nearbyStatus = nearby,
                            errorMessage = null
                        )
                    }
                }
            },
            onFailure = { e ->
                _uiState.update {
                    it.copy(
                        errorMessage = e.message ?: "No se pudo validar el QR o llave",
                        scanLockKey = it.scanLockKey + 1
                    )
                }
            }
        )
    }

    fun onConfirmContact() {
        val contact = _uiState.value.previewContact ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            contactRepository.addContact(contact)
                .fold(
                    onSuccess = {
                        transportManager.linkPeer(contact.nodeId)
                        _uiState.update { it.copy(isLoading = false, isSuccess = true) }
                    },
                    onFailure = { e ->
                        _uiState.update {
                            it.copy(isLoading = false, errorMessage = e.message ?: "Error al guardar")
                        }
                    }
                )
        }
    }

    fun onCancelPreview() {
        _uiState.update {
            it.copy(
                previewContact = null,
                previewFingerprint = "",
                alreadyExists = false,
                nearbyStatus = null,
                scanLockKey = it.scanLockKey + 1
            )
        }
    }

    fun onErrorDismissed() {
        _uiState.update { it.copy(errorMessage = null, scanLockKey = it.scanLockKey + 1) }
    }
}
