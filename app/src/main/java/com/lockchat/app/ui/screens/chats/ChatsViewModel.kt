package com.lockchat.app.ui.screens.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lockchat.app.BuildConfig
import com.lockchat.app.data.repository.MensajeRepositoryImpl
import com.lockchat.app.data.repository.SolicitudRepository
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.domain.model.ChatFilter
import com.lockchat.app.domain.model.ConversationUi
import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.domain.model.TransportEvent
import com.lockchat.app.domain.model.TransportUiState
import com.lockchat.app.domain.repository.ContactRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject

data class ChatsUiState(
    val conversations: List<ConversationUi> = emptyList(),
    val searchQuery: String                 = "",
    val filter: ChatFilter                  = ChatFilter.TODOS,
    val transportState: TransportUiState    = TransportUiState.SIN_TRANSPORTE,
    val appVersion: String                  = "Lock-Chat v${BuildConfig.VERSION_NAME}",
    val solicitudesCount: Int               = 0,
    val isLoading: Boolean                  = false
) {
    val filteredConversations: List<ConversationUi>
        get() {
            val byFilter = when (filter) {
                ChatFilter.TODOS     -> conversations
                ChatFilter.NO_LEIDOS -> conversations.filter { it.unreadCount > 0 }
            }
            val q = searchQuery.trim().lowercase()
            return if (q.isEmpty()) byFilter
            else byFilter.filter {
                it.handle.lowercase().contains(q) ||
                    it.contactId.lowercase().contains(q) ||
                    it.nodeIdFormatted.lowercase().contains(q)
            }
        }

    val totalUnread: Int get() = conversations.sumOf { it.unreadCount }
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class ChatsViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    private val mensajeRepository: MensajeRepositoryImpl,
    private val solicitudRepository: SolicitudRepository,
    private val transportManager: TransportManager
) : ViewModel() {

    private val _filter = MutableStateFlow(ChatFilter.TODOS)
    private val _searchQuery = MutableStateFlow("")
    private val timeFormat = SimpleDateFormat("hh:mm a", Locale("es", "MX"))

    val transportAlerts: SharedFlow<String> = transportManager.transportEvents
        .mapNotNull { event ->
            when (event) {
                is TransportEvent.UsbFallbackToBle -> event.reason
                is TransportEvent.UsbReady -> "LoRa USB listo (${event.deviceInfo.productName})"
                else -> null
            }
        }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 0)

    val uiState: StateFlow<ChatsUiState> = combine(
        contactRepository.observeAll(),
        mensajeRepository.observeLatestPerContact(),
        mensajeRepository.observeUnreadCounts(),
        _filter,
        _searchQuery,
        transportManager.activeTransport,
        transportManager.peerMetrics,
        transportManager.loRaUsbTransport.canSend,
        solicitudRepository.observeCount()
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val contacts = values[0] as List<com.lockchat.app.domain.model.Contact>
        @Suppress("UNCHECKED_CAST")
        val latestMap = values[1] as Map<String, com.lockchat.app.data.local.entity.MensajeEntity>
        @Suppress("UNCHECKED_CAST")
        val unreadMap = values[2] as Map<String, Int>
        val filter = values[3] as ChatFilter
        val query = values[4] as String
        val transport = values[5] as TransportUiState
        @Suppress("UNCHECKED_CAST")
        val peerMetrics = values[6] as Map<String, com.lockchat.app.domain.model.LinkMetric>
        val loraCanSend = values[7] as Boolean
        val solicitudesCount = values[8] as Int

        val conversations = contacts.map { contact ->
            val lastMsg = latestMap[contact.nodeId]
            val unread = unreadMap[contact.nodeId] ?: 0
            val metric = peerMetrics[contact.nodeId]
            val isBle = metric?.bleConnected == true
            val isLora = loraCanSend && (metric?.activeChannel == TransportChannel.LORA || !isBle)
            val isOnline = isBle || loraCanSend

            ConversationUi(
                contactId          = contact.nodeId,
                handle             = contact.handle,
                nodeIdFormatted    = contact.nodeIdFormatted,
                avatarInitials     = contact.initials,
                lastMessagePreview = lastMsg?.content ?: "Sin mensajes aún",
                lastMessageTime    = lastMsg?.let { timeFormat.format(Date(it.timestamp)) } ?: "",
                unreadCount        = unread,
                isOnline           = isOnline,
                isBleAvailable     = isBle,
                isLoraAvailable    = isLora,
                bleRssi            = metric?.bleRssiEwma,
                activeChannel      = metric?.activeChannel?.name ?: if (loraCanSend) "LORA" else "OFFLINE"
            )
        }.sortedByDescending { conv ->
            val lastMsgTs = latestMap[conv.contactId]?.timestamp ?: 0L
            val lastSeen = contacts.find { it.nodeId == conv.contactId }?.lastSeen ?: 0L
            maxOf(lastMsgTs, lastSeen)
        }

        ChatsUiState(
            conversations    = conversations,
            searchQuery      = query,
            filter           = filter,
            transportState   = transport,
            solicitudesCount = solicitudesCount
        )
    }.stateIn(
        scope        = viewModelScope,
        started      = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatsUiState(isLoading = true)
    )

    fun onFilterChange(filter: ChatFilter) {
        _filter.value = filter
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
    }
}
