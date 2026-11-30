package com.lockchat.app.domain.model

import com.lockchat.app.domain.pairing.PairingPayloadCodec

/**
 * Contacto en la red mesh.
 *
 * Fase BLE: nodeId, handle y clave pública opcional (Pairing v2).
 * isOnline se actualiza en tiempo real desde el TransportManager cuando detecta el dispositivo.
 */
data class Contact(
    val nodeId: String,
    val handle: String,
    val addedAt: Long        = System.currentTimeMillis(),
    val lastSeen: Long?      = null,
    val isOnline: Boolean    = false,
    val publicKey: String?   = null,
    val verified: Boolean    = false
) {
    val initials: String get() = handle.take(2).uppercase()
    val nodeIdFormatted: String get() = nodeId.chunked(2).joinToString(":")
    val fingerprint: String get() = PairingPayloadCodec.computeFingerprint(nodeId, publicKey)

    override fun equals(other: Any?) = other is Contact && nodeId == other.nodeId
    override fun hashCode() = nodeId.hashCode()
}

// ─────────────────────────────────────────────────
// Modelos de presentación (UI layer)
// ─────────────────────────────────────────────────

data class ConversationUi(
    val contactId: String,
    val handle: String,
    val nodeIdFormatted: String,
    val avatarInitials: String,
    val lastMessagePreview: String,
    val lastMessageTime: String,
    val unreadCount: Int,
    val isOnline: Boolean,
    val isBleAvailable: Boolean = false,
    val isLoraAvailable: Boolean = false,
    val bleRssi: Int? = null,
    val activeChannel: String = "OFFLINE"
)

enum class ChatFilter { TODOS, NO_LEIDOS }

data class NodeUi(
    val nodeId: String,
    val handle: String,
    val isOnline: Boolean
)

data class NodeInfo(
    val protocol: String,
    val freqMhz: String,
    val spreadFactor: String,
    val bandwidth: String,
    val firmwareVersion: String
)
