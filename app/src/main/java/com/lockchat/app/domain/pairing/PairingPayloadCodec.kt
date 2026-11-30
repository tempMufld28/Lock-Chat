package com.lockchat.app.domain.pairing

import java.security.MessageDigest
import java.util.Locale

data class PairingPayload(
    val version: Int,
    val nodeId: String,
    val handle: String,
    val publicKey: String? = null,
    val transports: Set<String> = setOf("BLE", "LORA")
)

/**
 * Codificador/decodificador puro en Kotlin para payloads de emparejamiento v1/v2 y llaves manuales.
 * Sin dependencias de `org.json` ni `android.*`.
 */
object PairingPayloadCodec {

    private const val URI_PREFIX = "lockchat://pair?"
    private const val MAX_RAW_LENGTH = 1024

    private val NODE_ID_REGEX = Regex("^[0-9a-f]{8}$")
    private val COLON_NODE_ID_REGEX = Regex("^([0-9a-f]{2}:){3}[0-9a-f]{2}$")
    private val HANDLE_REGEX = Regex("^[a-z0-9_]{3,16}$")
    private val PUBLIC_KEY_REGEX = Regex("^[A-Za-z0-9_-]{16,64}$")
    private val CHECKSUM_REGEX = Regex("^[0-9a-fA-F]{4}$")
    private val HEX_OCTET_REGEX = Regex("^[0-9a-fA-F]{2}$")

    private val ALLOWED_TRANSPORTS = setOf("BLE", "LORA")
    private val ALLOWED_V2_KEYS = setOf("v", "id", "h", "pk", "tr", "cs")
    private val ALLOWED_V1_JSON_KEYS = setOf("v", "nodeId", "handle", "transport")

    fun encodeV2(
        nodeId: String,
        handle: String,
        publicKey: String,
        transports: Set<String> = setOf("BLE", "LORA")
    ): String {
        val normId = normalizeNodeId(nodeId)
        val normHandle = handle.trim().lowercase(Locale.US)
        require(HANDLE_REGEX.matches(normHandle)) {
            "Handle inválido: debe cumplir ^[a-z0-9_]{3,16}$"
        }

        val normPk = publicKey.trim()
        require(PUBLIC_KEY_REGEX.matches(normPk)) {
            "PublicKey inválida: debe cumplir ^[A-Za-z0-9_-]{16,64}$"
        }

        val normTransports = transports.map { it.trim().uppercase(Locale.US) }
        require(normTransports.isNotEmpty() && normTransports.all { it in ALLOWED_TRANSPORTS }) {
            "Transportes inválidos: solo se permiten BLE y LORA"
        }
        val tr = normTransports.distinct().sorted().joinToString(",")

        val signedPart = "v=2&id=$normId&h=$normHandle&pk=$normPk&tr=$tr"
        val crc16 = crc16CcittHex(signedPart.toByteArray(Charsets.UTF_8))
        return "$URI_PREFIX$signedPart&cs=$crc16"
    }

    fun decode(raw: String): Result<PairingPayload> = runCatching {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Payload vacío" }
        require(trimmed.length <= MAX_RAW_LENGTH) { "Payload excede longitud máxima" }

        when {
            trimmed.startsWith("lockchat://") -> decodeV2Uri(trimmed)
            trimmed.startsWith("{") -> decodeV1Json(trimmed)
            else -> decodeManualKey(trimmed)
        }
    }

    fun computeFingerprint(nodeId: String, publicKey: String?): String {
        val normId = nodeId.trim().lowercase(Locale.US).replace(":", "")
        val normPk = publicKey?.trim()?.takeIf { it.isNotEmpty() }
        val input = if (normPk != null) "$normId:$normPk" else normId
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        val hex = buildString(12) {
            for (i in 0 until 6) {
                append(String.format(Locale.US, "%02X", digest[i].toInt() and 0xFF))
            }
        }
        return hex.chunked(4).joinToString("-")
    }

    // ── Decoders ─────────────────────────────────────────────────────

    private fun decodeV2Uri(trimmed: String): PairingPayload {
        require(trimmed.startsWith(URI_PREFIX)) { "Esquema URI inválido" }
        val query = trimmed.removePrefix(URI_PREFIX)
        require(query.isNotEmpty()) { "Query v2 vacío" }
        require('#' !in query && query.none { it.isWhitespace() }) {
            "URI v2 contiene caracteres no permitidos"
        }

        val segments = query.split("&")
        require(segments.none { it.isEmpty() }) { "Segmentos vacíos en URI v2" }

        val params = LinkedHashMap<String, String>(segments.size)
        for (segment in segments) {
            val eqIdx = segment.indexOf('=')
            require(eqIdx > 0) { "Parámetro inválido en URI v2" }
            val key = segment.substring(0, eqIdx)
            val value = segment.substring(eqIdx + 1)
            require(key in ALLOWED_V2_KEYS) { "Parámetro no permitido: $key" }
            require(!params.containsKey(key)) { "Parámetro duplicado: $key" }
            params[key] = value
        }

        require(params["v"] == "2") { "Versión URI inválida" }

        val id = params["id"] ?: throw IllegalArgumentException("Falta id")
        require(NODE_ID_REGEX.matches(id)) { "nodeId inválido en URI v2" }

        val h = params["h"] ?: throw IllegalArgumentException("Falta handle")
        require(HANDLE_REGEX.matches(h)) { "handle inválido en URI v2" }

        val pk = params["pk"] ?: throw IllegalArgumentException("Falta pk")
        require(PUBLIC_KEY_REGEX.matches(pk)) { "publicKey inválida en URI v2" }

        val cs = params["cs"] ?: throw IllegalArgumentException("Falta checksum")
        require(CHECKSUM_REGEX.matches(cs)) { "Formato de checksum inválido" }

        val signedPart = segments.filterNot { it.startsWith("cs=") }.joinToString("&")
        val expectedCs = crc16CcittHex(signedPart.toByteArray(Charsets.UTF_8))
        require(expectedCs.equals(cs, ignoreCase = true)) { "Checksum CRC16 inválido" }

        val transports = if (params.containsKey("tr")) {
            parseTransports(params.getValue("tr"), requireUppercase = true)
        } else {
            setOf("BLE", "LORA")
        }

        return PairingPayload(
            version = 2,
            nodeId = id,
            handle = h,
            publicKey = pk,
            transports = transports
        )
    }

    private fun decodeV1Json(trimmed: String): PairingPayload {
        val fields = parseFlatJsonObject(trimmed)

        val versionVal = fields["v"] as? JsonToken.IntVal
            ?: throw IllegalArgumentException("Versión v1 inválida o ausente")
        require(versionVal.value == 1) { "Versión JSON no soportada: ${versionVal.value}" }

        val rawNodeId = (fields["nodeId"] as? JsonToken.StrVal)?.value
            ?: throw IllegalArgumentException("Falta nodeId en JSON v1")
        val normId = normalizeNodeId(rawNodeId)

        val rawHandle = (fields["handle"] as? JsonToken.StrVal)?.value
            ?: throw IllegalArgumentException("Falta handle en JSON v1")
        val normHandle = rawHandle.trim().lowercase(Locale.US)
        require(HANDLE_REGEX.matches(normHandle)) { "handle inválido en JSON v1" }

        val transports = if (fields.containsKey("transport")) {
            val rawTr = (fields["transport"] as? JsonToken.StrVal)?.value
                ?: throw IllegalArgumentException("transport debe ser string en JSON v1")
            parseTransports(rawTr, requireUppercase = false)
        } else {
            setOf("BLE")
        }

        return PairingPayload(
            version = 1,
            nodeId = normId,
            handle = normHandle,
            publicKey = null,
            transports = transports
        )
    }

    private fun decodeManualKey(trimmed: String): PairingPayload {
        require(
            trimmed.none { it.isWhitespace() } &&
                '?' !in trimmed &&
                '/' !in trimmed &&
                '{' !in trimmed &&
                '}' !in trimmed
        ) {
            "Formato de llave manual inválido"
        }

        val parts = trimmed.split(":")
        val rawId: String
        val rawHandle: String
        when (parts.size) {
            2 -> {
                rawId = parts[0]
                rawHandle = parts[1]
            }
            5 -> {
                for (i in 0 until 4) {
                    require(HEX_OCTET_REGEX.matches(parts[i])) {
                        "Octeto hex inválido en llave manual"
                    }
                }
                rawId = parts.subList(0, 4).joinToString("")
                rawHandle = parts[4]
            }
            else -> throw IllegalArgumentException("Formato de llave manual inválido")
        }

        val normId = rawId.lowercase(Locale.US)
        require(NODE_ID_REGEX.matches(normId)) { "nodeId inválido en llave manual" }

        val normHandle = rawHandle.lowercase(Locale.US)
        require(HANDLE_REGEX.matches(normHandle)) { "handle inválido en llave manual" }

        return PairingPayload(
            version = 1,
            nodeId = normId,
            handle = normHandle,
            publicKey = null,
            transports = setOf("BLE", "LORA")
        )
    }

    // ── Helpers ──────────────────────────────────────────────────────

    private fun normalizeNodeId(raw: String): String {
        val lower = raw.trim().lowercase(Locale.US)
        val norm = if (COLON_NODE_ID_REGEX.matches(lower)) {
            lower.replace(":", "")
        } else {
            lower
        }
        require(NODE_ID_REGEX.matches(norm)) {
            "nodeId inválido: debe tener 8 hex chars"
        }
        return norm
    }

    private fun parseTransports(raw: String, requireUppercase: Boolean): Set<String> {
        val tokens = raw.split(",")
        require(tokens.isNotEmpty() && tokens.none { it.isBlank() }) {
            "Lista de transportes vacía o malformada"
        }
        val result = LinkedHashSet<String>(tokens.size)
        for (token in tokens) {
            val cleaned = if (requireUppercase) token else token.trim().uppercase(Locale.US)
            require(cleaned in ALLOWED_TRANSPORTS) { "Transporte no permitido: $token" }
            result.add(cleaned)
        }
        return result
    }

    private fun crc16CcittHex(data: ByteArray): String {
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
        return String.format(Locale.US, "%04x", crc and 0xFFFF)
    }

    // ── Safe flat JSON object parser (no org.json) ───────────────────

    private sealed interface JsonToken {
        data class StrVal(val value: String) : JsonToken
        data class IntVal(val value: Int) : JsonToken
    }

    private fun parseFlatJsonObject(input: String): Map<String, JsonToken> {
        var idx = 0
        val len = input.length

        fun skipWs() {
            while (idx < len && input[idx].isWhitespace()) idx++
        }

        fun readJsonString(): String {
            require(idx < len && input[idx] == '"') { "Se esperaba '\"'" }
            idx++
            val sb = StringBuilder()
            while (idx < len) {
                val ch = input[idx++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        require(idx < len) { "Escape JSON incompleto" }
                        val esc = input[idx++]
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> throw IllegalArgumentException("Escape JSON no permitido: \\$esc")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("Carácter de control en JSON")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("String JSON sin cerrar")
        }

        fun readJsonInt(): Int {
            val start = idx
            if (idx < len && input[idx] == '-') idx++
            while (idx < len && input[idx].isDigit()) idx++
            require(idx > start) { "Número JSON inválido" }
            val token = input.substring(start, idx)
            return token.toIntOrNull() ?: throw IllegalArgumentException("Entero JSON inválido: $token")
        }

        skipWs()
        require(idx < len && input[idx] == '{') { "Se esperaba '{'" }
        idx++
        skipWs()
        require(idx < len && input[idx] != '}') { "JSON vacío" }

        val map = LinkedHashMap<String, JsonToken>()
        while (true) {
            skipWs()
            val key = readJsonString()
            require(key in ALLOWED_V1_JSON_KEYS) { "Clave JSON no permitida: $key" }
            require(!map.containsKey(key)) { "Clave JSON duplicada: $key" }

            skipWs()
            require(idx < len && input[idx] == ':') { "Se esperaba ':' en JSON" }
            idx++
            skipWs()
            require(idx < len) { "Valor JSON faltante" }

            val token: JsonToken = when (input[idx]) {
                '"' -> JsonToken.StrVal(readJsonString())
                '-', in '0'..'9' -> JsonToken.IntVal(readJsonInt())
                else -> throw IllegalArgumentException("Tipo de valor JSON no permitido")
            }
            map[key] = token

            skipWs()
            require(idx < len) { "JSON sin cerrar" }
            when (input[idx]) {
                ',' -> {
                    idx++
                    skipWs()
                    require(idx < len && input[idx] != '}') { "Coma final no permitida en JSON" }
                }
                '}' -> {
                    idx++
                    break
                }
                else -> throw IllegalArgumentException("Se esperaba ',' o '}' en JSON")
            }
        }

        skipWs()
        require(idx == len) { "Contenido extra después de '}'" }
        return map
    }
}
