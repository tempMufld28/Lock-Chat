package com.lockchat.app.data.transport.lora

import com.lockchat.app.domain.model.MeshPacket
import com.lockchat.app.domain.model.NodeInfo
import com.lockchat.app.domain.model.PacketType

/**
 * Eventos parseados desde líneas AT/serial recibidas del módulo LoRa (ESP32).
 */
sealed class LoRaSerialEvent {
    object Ok : LoRaSerialEvent()
    data class Error(val code: String) : LoRaSerialEvent()
    data class Info(val nodeInfo: NodeInfo) : LoRaSerialEvent()
    data class Received(
        val rssi: Int?,
        val snr: Float?,
        val fromNodeId: String,
        val payload: String
    ) : LoRaSerialEvent()
    data class Unknown(val raw: String) : LoRaSerialEvent()
}

/**
 * Códec puro (sin dependencias Android) para tramas wire LC2, fallback v1 y comandos AT.
 */
object LoRaFrameCodec {

    private const val FRAME_PREFIX_V2 = "LC2"

    /**
     * Calcula CRC-16/CCITT-FALSE (init 0xFFFF, poly 0x1021) como 4 caracteres hex en minúsculas.
     */
    fun crc16Ccitt(data: ByteArray): String {
        var crc = 0xFFFF
        for (byte in data) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc.toString(16).padStart(4, '0')
    }

    /**
     * Codifica un [MeshPacket] en formato LC2 con CRC-16/CCITT al final.
     */
    fun encodeWireFrame(packet: MeshPacket): String {
        val escapedMsgId = escapeField(packet.msgId)
        val escapedFromNodeId = escapeField(packet.fromNodeId)
        val escapedHandle = escapeField(packet.fromHandle)
        val escapedPayload = escapeField(packet.payload)
        val body = "$FRAME_PREFIX_V2|${packet.type.name}|$escapedMsgId|$escapedFromNodeId|$escapedHandle|$escapedPayload"
        val crc = crc16Ccitt(body.toByteArray(Charsets.UTF_8))
        return "$body|$crc"
    }

    /**
     * Decodifica una trama LC2 validando CRC-16, o hace fallback al formato v1 ("nodeId:handle:content").
     */
    fun decodeWireFrame(raw: String): MeshPacket? {
        val trimmed = raw.trimEnd('\r', '\n')
        if (trimmed.isEmpty()) return null

        if (trimmed.startsWith("$FRAME_PREFIX_V2|")) {
            return decodeV2Frame(trimmed)
        }
        return decodeV1Frame(trimmed)
    }

    /**
     * Construye el comando AT+SEND usando la longitud exacta en bytes UTF-8 del wireFrame.
     */
    fun buildAtSendCommand(toNodeId: String, wireFrame: String): String {
        val byteLen = wireFrame.toByteArray(Charsets.UTF_8).size
        return "AT+SEND=$toNodeId,$byteLen,$wireFrame\r\n"
    }

    /**
     * Parsea una línea recibida por puerto serial en un [LoRaSerialEvent].
     */
    fun parseIncomingLine(line: String): LoRaSerialEvent {
        val clean = line.trimEnd('\r', '\n')
        val trimmed = clean.trim()

        if (trimmed == "OK") {
            return LoRaSerialEvent.Ok
        }
        if (trimmed.startsWith("ERROR:")) {
            return LoRaSerialEvent.Error(trimmed.removePrefix("ERROR:").trim())
        }
        if (trimmed == "ERROR") {
            return LoRaSerialEvent.Error("ERROR")
        }
        if (trimmed.startsWith("+INFO=")) {
            val parts = trimmed.removePrefix("+INFO=").split(",").map { it.trim() }
            if (parts.size < 5) {
                return LoRaSerialEvent.Unknown(clean)
            }
            return LoRaSerialEvent.Info(
                NodeInfo(
                    protocol = parts[0],
                    freqMhz = parts[1],
                    spreadFactor = parts[2],
                    bandwidth = parts[3],
                    firmwareVersion = parts[4]
                )
            )
        }
        if (clean.startsWith("+RCV=")) {
            val parts = clean.removePrefix("+RCV=").split(",", limit = 5)
            if (parts.size < 5) {
                return LoRaSerialEvent.Unknown(clean)
            }
            val fromNodeId = parts[2].trim()
            if (fromNodeId.isEmpty()) {
                return LoRaSerialEvent.Unknown(clean)
            }
            return LoRaSerialEvent.Received(
                rssi = parts[0].trim().toIntOrNull(),
                snr = parts[1].trim().toFloatOrNull(),
                fromNodeId = fromNodeId,
                payload = parts[4]
            )
        }

        return LoRaSerialEvent.Unknown(clean)
    }

    private fun decodeV2Frame(frame: String): MeshPacket? {
        val lastPipe = frame.lastIndexOf('|')
        if (lastPipe <= FRAME_PREFIX_V2.length) return null

        val body = frame.substring(0, lastPipe)
        val receivedCrc = frame.substring(lastPipe + 1)
        if (receivedCrc.length != 4) return null

        val expectedCrc = crc16Ccitt(body.toByteArray(Charsets.UTF_8))
        if (!receivedCrc.equals(expectedCrc, ignoreCase = true)) return null

        val fields = splitAndUnescapeBody(body) ?: return null
        if (fields.size != 6 || fields[0] != FRAME_PREFIX_V2) return null

        val packetType = PacketType.entries.find { it.name == fields[1] } ?: return null
        val msgId = fields[2]
        val fromNodeId = fields[3]
        if (msgId.isEmpty() || fromNodeId.isEmpty()) return null

        return MeshPacket(
            version = 2,
            msgId = msgId,
            type = packetType,
            fromNodeId = fromNodeId,
            fromHandle = fields[4],
            payload = fields[5]
        )
    }

    private fun decodeV1Frame(raw: String): MeshPacket? {
        val parts = raw.split(":", limit = 3)
        if (parts.size != 3) return null

        val fromNodeId = parts[0].trim()
        val fromHandle = parts[1].trim()
        if (fromNodeId.isEmpty() || fromHandle.isEmpty()) return null

        val msgId = "v1-${crc16Ccitt(raw.toByteArray(Charsets.UTF_8))}"
        return MeshPacket(
            version = 1,
            msgId = msgId,
            type = PacketType.MSG,
            fromNodeId = fromNodeId,
            fromHandle = fromHandle,
            payload = parts[2]
        )
    }

    private fun escapeField(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '|' -> append("\\|")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(ch)
            }
        }
    }

    // Escáner carácter a carácter para evitar falsos delimitadores tras "\\" escapado.
    private fun splitAndUnescapeBody(body: String): List<String>? {
        val fields = ArrayList<String>(6)
        val current = StringBuilder()
        var escaping = false

        for (ch in body) {
            if (escaping) {
                when (ch) {
                    '\\' -> current.append('\\')
                    '|' -> current.append('|')
                    'n' -> current.append('\n')
                    'r' -> current.append('\r')
                    else -> {
                        current.append('\\')
                        current.append(ch)
                    }
                }
                escaping = false
            } else {
                when (ch) {
                    '\\' -> escaping = true
                    '|' -> {
                        fields.add(current.toString())
                        current.setLength(0)
                    }
                    else -> current.append(ch)
                }
            }
        }

        if (escaping) return null
        fields.add(current.toString())
        return fields
    }
}
