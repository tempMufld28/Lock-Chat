package com.lockchat.app.data.transport

import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.domain.model.TransportPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridRouterTest {

    @Test
    fun `degrada BLE a LoRa cuando RSSI menor a -88 dBm sostenido 5s y no antes`() {
        var now = 1_000L
        val router = HybridRouter { now }
        router.updateLoraHealth(true)

        router.updateBlePeer("peer1", connected = true, rssiEwma = -70)
        assertNull(router.evaluateTransition("peer1"))
        assertEquals(TransportChannel.BLE, router.selectChannel("peer1").primary)

        // Entra en zona débil a t=2000
        now = 2_000L
        router.updateBlePeer("peer1", connected = true, rssiEwma = -90)
        // A los 3s (t=5000) aún no debe migrar
        now = 5_000L
        assertEquals(TransportChannel.BLE, router.selectChannel("peer1").primary)

        // A los 5s (t=7000) debe conmutar a LORA
        now = 7_000L
        val transition = router.evaluateTransition("peer1")
        assertNotNull(transition)
        assertEquals(TransportChannel.BLE, transition!!.from)
        assertEquals(TransportChannel.LORA, transition.to)
        assertEquals(TransportChannel.LORA, router.selectChannel("peer1").primary)
    }

    @Test
    fun `histeresis evita volver a BLE en banda muerta y vuelve tras 8s sobre -78 dBm`() {
        var now = 0L
        val router = HybridRouter { now }
        router.updateLoraHealth(true)

        // Arranca desconectado BLE -> LORA
        router.updateBlePeer("peer1", connected = false, rssiEwma = null)
        router.evaluateTransition("peer1")
        assertEquals(TransportChannel.LORA, router.selectChannel("peer1").primary)

        // Conecta BLE en banda muerta (-82 dBm) -> se queda en LORA aunque pase tiempo
        now = 1_000L
        router.updateBlePeer("peer1", connected = true, rssiEwma = -82)
        now = 20_000L
        assertEquals(TransportChannel.LORA, router.selectChannel("peer1").primary)

        // Sube a -72 dBm en t=21000
        now = 21_000L
        router.updateBlePeer("peer1", connected = true, rssiEwma = -72)
        now = 26_000L // solo 5s -> aún en LORA
        assertEquals(TransportChannel.LORA, router.selectChannel("peer1").primary)

        // A los 8s (t=29000) -> vuelve a BLE
        now = 29_000L
        val transition = router.evaluateTransition("peer1")
        assertNotNull(transition)
        assertEquals(TransportChannel.LORA, transition!!.from)
        assertEquals(TransportChannel.BLE, transition.to)
    }

    @Test
    fun `caida USB-C conmuta inmediatamente a BLE si conectado o NONE si desconectado`() {
        val now = 1_000L
        val router = HybridRouter { now }
        router.updateLoraHealth(true)
        router.updateBlePeer("peerA", connected = false, rssiEwma = null)
        router.updateBlePeer("peerB", connected = true, rssiEwma = -92)
        router.evaluateTransition("peerA")
        router.evaluateTransition("peerB")

        // Ambos en LORA
        assertEquals(TransportChannel.LORA, router.selectChannel("peerA").primary)
        // Cae USB
        router.updateLoraHealth(false)
        assertEquals(TransportChannel.NONE, router.selectChannel("peerA").primary)
        assertEquals(TransportChannel.BLE, router.selectChannel("peerB").primary)
    }

    @Test
    fun `dos fallos consecutivos de BLE fuerzan failover a LoRa y exito lo resetea`() {
        val router = HybridRouter { 1_000L }
        router.updateLoraHealth(true)
        router.updateBlePeer("peer1", connected = true, rssiEwma = -65)
        router.evaluateTransition("peer1")

        router.recordBleFailure("peer1")
        assertEquals(TransportChannel.BLE, router.selectChannel("peer1").primary)

        router.recordBleFailure("peer1")
        assertEquals(TransportChannel.LORA, router.selectChannel("peer1").primary)

        router.recordBleSuccess("peer1")
        assertEquals(TransportChannel.BLE, router.selectChannel("peer1").primary)
    }

    @Test
    fun `respeta politicas BLE_ONLY y LORA_ONLY`() {
        val router = HybridRouter { 1_000L }
        router.updateLoraHealth(true)
        router.updateBlePeer("peer1", connected = true, rssiEwma = -65)

        router.setPolicy(TransportPolicy.LORA_ONLY)
        val loraOnly = router.selectChannel("peer1")
        assertEquals(TransportChannel.LORA, loraOnly.primary)
        assertEquals(TransportChannel.NONE, loraOnly.fallback)

        router.setPolicy(TransportPolicy.BLE_ONLY)
        val bleOnly = router.selectChannel("peer1")
        assertEquals(TransportChannel.BLE, bleOnly.primary)
        assertEquals(TransportChannel.NONE, bleOnly.fallback)
    }

    @Test
    fun `deduplicacion LRU descarta duplicados y evicta entradas antiguas`() {
        val router = HybridRouter { 1_000L }
        assertFalse(router.isDuplicateMsgId("m1"))
        assertTrue(router.isDuplicateMsgId("m1"))

        for (i in 2..(HybridRouter.DEDUP_CACHE_SIZE + 10)) {
            assertFalse(router.isDuplicateMsgId("m$i"))
        }
        // m1 debe haber sido evictado al superar 512 entradas
        assertFalse(router.isDuplicateMsgId("m1"))
    }
}
