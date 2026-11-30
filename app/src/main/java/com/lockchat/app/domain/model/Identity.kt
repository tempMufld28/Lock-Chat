package com.lockchat.app.domain.model

import com.lockchat.app.domain.pairing.PairingPayloadCodec

/**
 * Identidad local del usuario en la red mesh.
 *
 * nodeId: 4 bytes aleatorios generados una sola vez en el primer arranque.
 * handle: nombre visible en la red para todos los contactos.
 * publicKey: clave pública Base64URL (32 bytes) usada en Pairing v2 / fingerprint.
 */
data class Identity(
    val nodeId: String,      // "f1a2b3c4" (hex sin separadores)
    val handle: String,      // nombre público en la red
    val publicKey: String = ""
) {
    /** Iniciales para el avatar (primeras 2 letras del handle en mayúsculas) */
    val initials: String get() = handle.take(2).uppercase()

    /** Versión formateada para mostrar en UI: "f1:a2:b3:c4" */
    val nodeIdFormatted: String get() =
        nodeId.chunked(2).joinToString(":")

    /** Huella SHA-256 formateada como XXXX-XXXX-XXXX */
    val fingerprint: String
        get() = PairingPayloadCodec.computeFingerprint(nodeId, publicKey.ifBlank { null })

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Identity) return false
        return nodeId == other.nodeId
    }

    override fun hashCode(): Int = nodeId.hashCode()
}
