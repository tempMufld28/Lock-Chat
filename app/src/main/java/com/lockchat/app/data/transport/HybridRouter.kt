package com.lockchat.app.data.transport

import com.lockchat.app.domain.model.LinkMetric
import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.domain.model.TransportPolicy
import kotlin.math.max

/**
 * Enrutador híbrido puro (sin dependencias Android) para conmutación BLE <-> LoRa USB-C.
 *
 * Reglas:
 * - Degradación BLE -> LoRa: si `rssiEwma < -88 dBm` sostenido >= 5s, o >= 2 fallos TX BLE,
 *   o BLE desconectado (si LoRa USB está HEALTHY).
 * - Recuperación LoRa -> BLE (histéresis): requiere BLE conectado con `rssiEwma > -78 dBm`
 *   sostenido >= 8s (banda muerta de 10 dBm contra flapping).
 * - Caída USB (`loraHealthy == false`): fallback inmediato a BLE si está conectado, o NONE.
 */
class HybridRouter(
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val BLE_WEAK_RSSI_THRESHOLD = -88
        const val BLE_RECOVERY_RSSI_THRESHOLD = -78
        const val BLE_DEGRADE_HOLD_MS = 5_000L
        const val BLE_RECOVERY_HOLD_MS = 8_000L
        const val MAX_CONSECUTIVE_BLE_FAILURES = 2
        const val DEDUP_CACHE_SIZE = 512
    }

    data class RouteDecision(
        val primary: TransportChannel,
        val fallback: TransportChannel,
        val reason: String
    )

    data class TransitionEvent(
        val nodeId: String,
        val from: TransportChannel,
        val to: TransportChannel,
        val reason: String
    )

    private data class PeerState(
        var bleConnected: Boolean = false,
        var bleRssiEwma: Int? = null,
        var loraRssi: Int? = null,
        var loraSnr: Float? = null,
        var lastRttMs: Long? = null,
        var activeChannel: TransportChannel = TransportChannel.NONE,
        var weakBleSinceMs: Long? = null,
        var strongBleSinceMs: Long? = null,
        var consecutiveBleFailures: Int = 0,
        var updatedAt: Long = 0L
    )

    private val lock = Any()
    private var policy: TransportPolicy = TransportPolicy.AUTO
    private var loraHealthy: Boolean = false
    private val peers = LinkedHashMap<String, PeerState>()
    private val dedupCache = object : LinkedHashMap<String, Unit>(DEDUP_CACHE_SIZE + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean {
            return size > DEDUP_CACHE_SIZE
        }
    }

    fun setPolicy(newPolicy: TransportPolicy) {
        synchronized(lock) {
            policy = newPolicy
        }
    }

    fun getPolicy(): TransportPolicy = synchronized(lock) { policy }

    fun updateLoraHealth(healthy: Boolean): Boolean {
        synchronized(lock) {
            val changed = loraHealthy != healthy
            loraHealthy = healthy
            return changed
        }
    }

    fun isLoraHealthy(): Boolean = synchronized(lock) { loraHealthy }

    fun updateBlePeer(nodeId: String, connected: Boolean, rssiEwma: Int?) {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            st.bleConnected = connected
            if (connected) {
                if (rssiEwma != null) {
                    st.bleRssiEwma = rssiEwma
                    if (rssiEwma < BLE_WEAK_RSSI_THRESHOLD) {
                        if (st.weakBleSinceMs == null) st.weakBleSinceMs = now
                        st.strongBleSinceMs = null
                    } else if (rssiEwma > BLE_RECOVERY_RSSI_THRESHOLD) {
                        if (st.strongBleSinceMs == null) st.strongBleSinceMs = now
                        st.weakBleSinceMs = null
                    } else {
                        // Banda muerta [-88, -78]: reinicia ambos contadores para histéresis limpia
                        st.weakBleSinceMs = null
                        st.strongBleSinceMs = null
                    }
                }
            } else {
                st.bleRssiEwma = null
                st.weakBleSinceMs = null
                st.strongBleSinceMs = null
            }
            st.updatedAt = now
        }
    }

    fun recordBleSuccess(nodeId: String) {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            st.consecutiveBleFailures = 0
            st.updatedAt = now
        }
    }

    fun recordBleFailure(nodeId: String) {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            st.consecutiveBleFailures = max(0, st.consecutiveBleFailures) + 1
            st.updatedAt = now
        }
    }

    fun recordLoraMetrics(nodeId: String, rssi: Int?, snr: Float?) {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            if (rssi != null) st.loraRssi = rssi
            if (snr != null) st.loraSnr = snr
            st.updatedAt = now
        }
    }

    fun recordRtt(nodeId: String, rttMs: Long) {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            st.lastRttMs = rttMs
            st.updatedAt = now
        }
    }

    fun selectChannel(nodeId: String): RouteDecision {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            val (target, reason) = computeTarget(st, now)
            val fallback = when (policy) {
                TransportPolicy.BLE_ONLY -> TransportChannel.NONE
                TransportPolicy.LORA_ONLY -> TransportChannel.NONE
                TransportPolicy.AUTO -> when (target) {
                    TransportChannel.BLE -> if (loraHealthy) TransportChannel.LORA else TransportChannel.NONE
                    TransportChannel.LORA -> if (st.bleConnected) TransportChannel.BLE else TransportChannel.NONE
                    TransportChannel.NONE -> TransportChannel.NONE
                }
            }
            return RouteDecision(primary = target, fallback = fallback, reason = reason)
        }
    }

    fun evaluateTransition(nodeId: String): TransitionEvent? {
        val now = nowProvider()
        synchronized(lock) {
            val st = peers.getOrPut(nodeId) { PeerState(updatedAt = now) }
            val prev = st.activeChannel
            val (target, reason) = computeTarget(st, now)
            st.activeChannel = target
            st.updatedAt = now
            return if (prev != target && prev != TransportChannel.NONE) {
                TransitionEvent(nodeId = nodeId, from = prev, to = target, reason = reason)
            } else {
                null
            }
        }
    }

    fun snapshotMetrics(knownNodeIds: Set<String>): Map<String, LinkMetric> {
        val now = nowProvider()
        synchronized(lock) {
            val allIds = knownNodeIds + peers.keys
            return allIds.associateWith { id ->
                val st = peers[id]
                if (st == null) {
                    val fallbackChannel = if (policy != TransportPolicy.BLE_ONLY && loraHealthy) {
                        TransportChannel.LORA
                    } else {
                        TransportChannel.NONE
                    }
                    LinkMetric(
                        nodeId = id,
                        activeChannel = fallbackChannel,
                        updatedAt = now
                    )
                } else {
                    val (target, _) = computeTarget(st, now)
                    LinkMetric(
                        nodeId = id,
                        bleConnected = st.bleConnected,
                        bleRssiEwma = st.bleRssiEwma,
                        loraRssi = st.loraRssi,
                        loraSnr = st.loraSnr,
                        lastRttMs = st.lastRttMs,
                        activeChannel = target,
                        updatedAt = st.updatedAt
                    )
                }
            }
        }
    }

    fun isDuplicateMsgId(msgId: String): Boolean {
        if (msgId.isBlank()) return false
        synchronized(lock) {
            if (dedupCache.containsKey(msgId)) return true
            dedupCache[msgId] = Unit
            return false
        }
    }

    private fun computeTarget(st: PeerState, now: Long): Pair<TransportChannel, String> {
        return when (policy) {
            TransportPolicy.BLE_ONLY -> {
                if (st.bleConnected) TransportChannel.BLE to "Política SOLO BLE"
                else TransportChannel.NONE to "BLE desconectado (SOLO BLE)"
            }
            TransportPolicy.LORA_ONLY -> {
                if (loraHealthy) TransportChannel.LORA to "Política SOLO LoRa"
                else TransportChannel.NONE to "LoRa USB no disponible (SOLO LoRa)"
            }
            TransportPolicy.AUTO -> computeAutoTarget(st, now)
        }
    }

    private fun computeAutoTarget(st: PeerState, now: Long): Pair<TransportChannel, String> {
        // 1. Si USB LoRa cayó, conmutación inmediata a BLE (si está conectado) o NONE
        if (!loraHealthy) {
            return if (st.bleConnected) {
                TransportChannel.BLE to "USB LoRa no disponible — conmutado a BLE"
            } else {
                TransportChannel.NONE to "Sin BLE ni LoRa USB"
            }
        }

        // 2. Si BLE no está conectado, usar LoRa USB healthy
        if (!st.bleConnected) {
            return TransportChannel.LORA to "BLE desconectado — usando LoRa USB"
        }

        // 3. Fallos consecutivos de TX en BLE -> failover a LoRa
        if (st.consecutiveBleFailures >= MAX_CONSECUTIVE_BLE_FAILURES) {
            return TransportChannel.LORA to "Fallos TX BLE (${st.consecutiveBleFailures}) — failover a LoRa"
        }

        // 4. Si ya estaba en LoRa, aplicar histéresis estricta para volver a BLE
        if (st.activeChannel == TransportChannel.LORA) {
            val strongSince = st.strongBleSinceMs
            val rssi = st.bleRssiEwma
            val heldLongEnough = strongSince != null && (now - strongSince) >= BLE_RECOVERY_HOLD_MS
            return if (rssi != null && rssi > BLE_RECOVERY_RSSI_THRESHOLD && heldLongEnough) {
                TransportChannel.BLE to "Señal BLE recuperada ($rssi dBm)"
            } else {
                TransportChannel.LORA to "Manteniendo LoRa por histéresis BLE"
            }
        }

        // 5. Si estaba en BLE (o inicio), evaluar degradación sostenida por distancia
        val weakSince = st.weakBleSinceMs
        val rssi = st.bleRssiEwma
        val weakHeldLongEnough = weakSince != null && (now - weakSince) >= BLE_DEGRADE_HOLD_MS
        if (rssi != null && rssi < BLE_WEAK_RSSI_THRESHOLD && weakHeldLongEnough) {
            return TransportChannel.LORA to "Distancia BLE ($rssi dBm >= 5s) — conmutado a LoRa"
        }

        return TransportChannel.BLE to "BLE directo activo"
    }
}
