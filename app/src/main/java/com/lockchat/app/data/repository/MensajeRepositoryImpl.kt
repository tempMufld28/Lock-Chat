package com.lockchat.app.data.repository

import com.lockchat.app.data.local.dao.MensajeDao
import com.lockchat.app.data.local.entity.MensajeEntity
import com.lockchat.app.domain.model.Direction
import com.lockchat.app.domain.model.MessageStatus
import com.lockchat.app.domain.model.MessageUi
import com.lockchat.app.domain.repository.MessageRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MensajeRepositoryImpl @Inject constructor(
    private val dao: MensajeDao
) : MessageRepository {

    private val timeFormat = SimpleDateFormat("hh:mm a", Locale("es", "MX"))

    override fun getMessages(contactId: String): Flow<List<MessageUi>> =
        dao.observeByContact(contactId).map { list ->
            list.map { it.toUi() }
        }

    override suspend fun sendMessage(contactId: String, content: String): Result<String> =
        sendMessage(
            contactId = contactId,
            content = content,
            initialStatus = MessageStatus.SENDING,
            transportChannel = "BLE",
            explicitMsgId = null
        )

    suspend fun sendMessage(
        contactId: String,
        content: String,
        initialStatus: MessageStatus = MessageStatus.SENDING,
        transportChannel: String = "BLE",
        explicitMsgId: String? = null
    ): Result<String> = runCatching {
        val msgId = explicitMsgId ?: UUID.randomUUID().toString()
        val msg = MensajeEntity(
            msgId            = msgId,
            contactNodeId    = contactId,
            direction        = "OUT",
            content          = content,
            timestamp        = System.currentTimeMillis(),
            status           = initialStatus.name,
            transportChannel = transportChannel
        )
        dao.insert(msg)
        msgId
    }

    /** Actualizar status de un mensaje (llamado por el transport layer) */
    suspend fun updateStatus(msgId: String, status: MessageStatus) {
        dao.updateStatus(msgId, status.name)
    }

    /** Actualizar canal y status de un mensaje */
    suspend fun updateChannelAndStatus(msgId: String, channel: String, status: MessageStatus) {
        dao.updateChannelAndStatus(msgId, channel, status.name)
    }

    /** Guardar mensaje INCOMING recibido vía BLE/LoRa (idempotente por msgId) */
    suspend fun saveIncoming(
        contactNodeId: String,
        content: String,
        senderHandle: String,
        msgId: String = UUID.randomUUID().toString(),
        transportChannel: String = "BLE"
    ) {
        if (dao.getById(msgId) != null) return
        val msg = MensajeEntity(
            msgId            = msgId,
            contactNodeId    = contactNodeId,
            direction        = "IN",
            content          = content,
            timestamp        = System.currentTimeMillis(),
            status           = "DELIVERED",
            leido            = false,
            transportChannel = transportChannel
        )
        dao.insert(msg)
    }

    suspend fun getQueuedOutgoing(): List<MensajeEntity> =
        dao.getQueuedOutgoing()

    suspend fun getById(msgId: String): MensajeEntity? =
        dao.getById(msgId)

    fun observeLatestPerContact(): Flow<Map<String, MensajeEntity>> =
        dao.observeLatestPerContact().map { list -> list.associateBy { it.contactNodeId } }

    fun observeUnreadCounts(): Flow<Map<String, Int>> =
        dao.observeUnreadCounts().map { list -> list.associate { it.contactNodeId to it.unreadCount } }

    override suspend fun retryMessage(messageId: String): Result<Unit> = runCatching {
        dao.updateStatus(messageId, "SENDING")
    }

    override suspend fun deleteMessage(messageId: String) {
        dao.delete(messageId)
    }

    fun observeUnreadCount(contactId: String): Flow<Int> =
        dao.observeUnreadCount(contactId)

    suspend fun markAllRead(contactId: String) {
        dao.markAllRead(contactId)
    }

    // ── Mapper ──────────────────────────────────────────────────────

    private fun MensajeEntity.toUi() = MessageUi(
        id               = msgId,
        content          = content,
        timestamp        = timeFormat.format(Date(timestamp)),
        direction        = if (direction == "OUT") Direction.OUTGOING else Direction.INCOMING,
        status           = runCatching { MessageStatus.valueOf(status.ifBlank { "SENT" }) }
            .getOrDefault(MessageStatus.SENT),
        senderHandle     = null,  // se populará desde ContactRepository cuando sea necesario
        transportChannel = transportChannel,
        timestampMillis  = timestamp
    )
}
