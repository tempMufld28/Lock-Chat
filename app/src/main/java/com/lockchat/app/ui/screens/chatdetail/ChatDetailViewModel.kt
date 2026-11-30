package com.lockchat.app.ui.screens.chatdetail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lockchat.app.data.notification.MessageNotifier
import com.lockchat.app.data.repository.MensajeRepositoryImpl
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.domain.model.MessageStatus
import com.lockchat.app.domain.model.MessageUi
import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.domain.model.TransportUiState
import com.lockchat.app.domain.repository.ContactRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChatDetailUiState(
    val contactHandle: String   = "",
    val nodeIdFormatted: String = "",
    val isOnline: Boolean       = false,
    val channelInfo: String     = "BLE directo",
    val activeChannel: TransportChannel = TransportChannel.NONE,
    val messages: List<MessageUi> = emptyList(),
    val inputText: String       = "",
    val isSending: Boolean      = false,
    val sendError: String?      = null
)

@HiltViewModel
class ChatDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val contactRepository: ContactRepository,
    private val mensajeRepository: MensajeRepositoryImpl,
    private val transportManager: TransportManager,
    private val messageNotifier: MessageNotifier
) : ViewModel() {

    private val contactId: String = checkNotNull(savedStateHandle["contactId"])

    init {
        messageNotifier.setActiveChat(contactId)
    }

    private val _inputText = MutableStateFlow("")
    private val _isSending = MutableStateFlow(false)
    private val _sendError = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ChatDetailUiState> = combine(
        contactRepository.observeAll(),
        mensajeRepository.getMessages(contactId),
        transportManager.activeTransport,
        transportManager.peerMetrics,
        _inputText,
        _isSending,
        _sendError
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val contacts = values[0] as List<com.lockchat.app.domain.model.Contact>
        @Suppress("UNCHECKED_CAST")
        val messages = values[1] as List<MessageUi>
        val activeTransport = values[2] as TransportUiState
        @Suppress("UNCHECKED_CAST")
        val peerMetrics = values[3] as Map<String, com.lockchat.app.domain.model.LinkMetric>
        val input = values[4] as String
        val sending = values[5] as Boolean
        val sendError = values[6] as String?

        val contact = contacts.find { it.nodeId == contactId }
        val metric = peerMetrics[contactId]
        val activeChannel = metric?.activeChannel ?: when (activeTransport) {
            TransportUiState.LORA_USB -> TransportChannel.LORA
            TransportUiState.BLE_DIRECT -> TransportChannel.BLE
            else -> TransportChannel.NONE
        }
        val loraInfo = transportManager.loRaUsbTransport.nodeInfo.value
        val channelLabel = when (activeChannel) {
            TransportChannel.BLE -> {
                val rssi = metric?.bleRssiEwma?.let { " · ${it} dBm" } ?: ""
                "BLE DIRECTO$rssi"
            }
            TransportChannel.LORA -> {
                val freq = loraInfo?.freqMhz?.let { " · $it MHz" } ?: " · 915 MHz"
                val snr = metric?.loraSnr?.let { " · SNR ${it}dB" } ?: ""
                "LoRa USB-C$freq$snr"
            }
            TransportChannel.NONE -> "SIN CONEXIÓN — COLA LOCAL"
        }

        ChatDetailUiState(
            contactHandle   = contact?.handle ?: "desconocido",
            nodeIdFormatted = contact?.nodeIdFormatted ?: contactId,
            isOnline        = activeChannel != TransportChannel.NONE,
            channelInfo     = channelLabel,
            activeChannel   = activeChannel,
            messages        = messages,
            inputText       = input,
            isSending       = sending,
            sendError       = sendError
        )
    }.stateIn(
        scope        = viewModelScope,
        started      = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatDetailUiState()
    )

    fun onInputChange(text: String) {
        _inputText.value = text
        _sendError.value = null
    }

    fun onErrorDismissed() {
        _sendError.value = null
    }

    fun onSend() {
        val content = _inputText.value.trim()
        if (content.isBlank() || _isSending.value) return

        viewModelScope.launch {
            _isSending.value = true
            _inputText.value = ""
            _sendError.value = null

            try {
                val saveResult = mensajeRepository.sendMessage(
                    contactId = contactId,
                    content = content,
                    initialStatus = MessageStatus.SENDING
                )
                val msgId = saveResult.getOrNull()
                val transportResult = transportManager.sendMessage(contactId, content, existingMsgId = msgId)

                if (msgId != null) {
                    transportResult.fold(
                        onSuccess = { channel ->
                            mensajeRepository.updateChannelAndStatus(msgId, channel.name, MessageStatus.SENT)
                        },
                        onFailure = { e ->
                            val hasAnyLink = uiState.value.activeChannel != TransportChannel.NONE
                            val nextStatus = if (hasAnyLink) MessageStatus.FAILED else MessageStatus.QUEUED
                            mensajeRepository.updateStatus(msgId, nextStatus)
                            _sendError.value = if (nextStatus == MessageStatus.QUEUED) {
                                "Sin enlace activo: mensaje encolado para reenvío automático"
                            } else {
                                e.message ?: "Error al enviar mensaje"
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                _sendError.value = e.message ?: "Error inesperado al enviar"
            } finally {
                _isSending.value = false
            }
        }
    }

    fun onRetryMessage(msgId: String) {
        viewModelScope.launch {
            val entity = mensajeRepository.getById(msgId) ?: return@launch
            mensajeRepository.updateStatus(msgId, MessageStatus.SENDING)
            val result = transportManager.sendMessage(contactId, entity.content, existingMsgId = msgId)
            result.fold(
                onSuccess = { channel ->
                    mensajeRepository.updateChannelAndStatus(msgId, channel.name, MessageStatus.SENT)
                    _sendError.value = null
                },
                onFailure = { e ->
                    mensajeRepository.updateStatus(msgId, MessageStatus.FAILED)
                    _sendError.value = e.message ?: "Reintento fallido"
                }
            )
        }
    }

    fun onScreenEntered() {
        viewModelScope.launch {
            mensajeRepository.markAllRead(contactId)
        }
    }

    override fun onCleared() {
        super.onCleared()
        messageNotifier.setActiveChat(null)
    }
}
