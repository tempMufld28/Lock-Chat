package com.lockchat.app.domain.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PairingPayloadCodecTest {

    private val samplePk = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-abcdE"

    @Test
    fun `encodeV2 and decode roundtrip succeeds`() {
        val uri = PairingPayloadCodec.encodeV2(
            nodeId = "f1a2b3c4",
            handle = "ghost_77",
            publicKey = samplePk,
            transports = setOf("LORA", "BLE")
        )

        assertTrue(
            uri.startsWith(
                "lockchat://pair?v=2&id=f1a2b3c4&h=ghost_77&pk=$samplePk&tr=BLE,LORA&cs="
            )
        )

        val decoded = PairingPayloadCodec.decode(uri).getOrThrow()
        assertEquals(2, decoded.version)
        assertEquals("f1a2b3c4", decoded.nodeId)
        assertEquals("ghost_77", decoded.handle)
        assertEquals(samplePk, decoded.publicKey)
        assertEquals(setOf("BLE", "LORA"), decoded.transports)
    }

    @Test
    fun `encodeV2 normalizes colon nodeId and uppercase handle`() {
        val uri = PairingPayloadCodec.encodeV2(
            nodeId = "F1:A2:B3:C4",
            handle = "Ghost_77",
            publicKey = samplePk,
            transports = setOf("ble")
        )

        val decoded = PairingPayloadCodec.decode(uri).getOrThrow()
        assertEquals("f1a2b3c4", decoded.nodeId)
        assertEquals("ghost_77", decoded.handle)
        assertEquals(setOf("BLE"), decoded.transports)
    }

    @Test
    fun `encodeV2 single LORA transport roundtrip`() {
        val uri = PairingPayloadCodec.encodeV2(
            nodeId = "01020304",
            handle = "neo",
            publicKey = "0123456789abcdef",
            transports = setOf("LORA")
        )

        val decoded = PairingPayloadCodec.decode(uri).getOrThrow()
        assertEquals(setOf("LORA"), decoded.transports)
        assertEquals("0123456789abcdef", decoded.publicKey)
    }

    @Test
    fun `decode v2 rejects corrupted checksum`() {
        val uri = PairingPayloadCodec.encodeV2("f1a2b3c4", "ghost_77", samplePk)
        val lastChar = uri.last()
        val flipped = if (lastChar == '0') '1' else '0'
        val badUri = uri.dropLast(1) + flipped

        assertTrue(PairingPayloadCodec.decode(badUri).isFailure)
    }

    @Test
    fun `decode v2 rejects tampered field without checksum update`() {
        val uri = PairingPayloadCodec.encodeV2("f1a2b3c4", "ghost_77", samplePk)
        val tampered = uri.replace("ghost_77", "ghost_78")

        assertTrue(PairingPayloadCodec.decode(tampered).isFailure)
    }

    @Test
    fun `decode v2 rejects invalid fields and unknown parameters`() {
        assertTrue(
            PairingPayloadCodec.decode(
                "lockchat://pair?v=2&id=xyz12345&h=ghost_77&pk=$samplePk&tr=BLE&cs=0000"
            ).isFailure
        )
        assertTrue(
            PairingPayloadCodec.decode(
                "lockchat://pair?v=2&id=f1a2b3c4&h=ab&pk=$samplePk&tr=BLE&cs=0000"
            ).isFailure
        )
        assertTrue(
            PairingPayloadCodec.decode(
                "lockchat://pair?v=2&id=f1a2b3c4&h=ghost_77&pk=short&tr=BLE&cs=0000"
            ).isFailure
        )
        assertTrue(
            PairingPayloadCodec.decode(
                "lockchat://pair?v=3&id=f1a2b3c4&h=ghost_77&pk=$samplePk&tr=BLE&cs=0000"
            ).isFailure
        )
        assertTrue(
            PairingPayloadCodec.decode(
                "lockchat://pair?v=2&id=f1a2b3c4&h=ghost_77&pk=$samplePk&tr=WIFI&cs=0000"
            ).isFailure
        )
        assertTrue(
            PairingPayloadCodec.decode(
                "lockchat://pair?v=2&id=f1a2b3c4&h=ghost_77&pk=$samplePk&tr=BLE&extra=1&cs=0000"
            ).isFailure
        )
        assertTrue(PairingPayloadCodec.decode("lockchat://other?v=2").isFailure)
    }

    @Test
    fun `decode v1 legacy JSON parses valid payloads without org json`() {
        val fullJson = """{"v":1,"nodeId":"f1a2b3c4","handle":"ghost_77","transport":"BLE"}"""
        val full = PairingPayloadCodec.decode(fullJson).getOrThrow()
        assertEquals(1, full.version)
        assertEquals("f1a2b3c4", full.nodeId)
        assertEquals("ghost_77", full.handle)
        assertNull(full.publicKey)
        assertEquals(setOf("BLE"), full.transports)

        val reorderedJson = """  { "handle" : "Ghost_77" , "nodeId" : "F1:A2:B3:C4" , "v" : 1 }  """
        val minimal = PairingPayloadCodec.decode(reorderedJson).getOrThrow()
        assertEquals(1, minimal.version)
        assertEquals("f1a2b3c4", minimal.nodeId)
        assertEquals("ghost_77", minimal.handle)
        assertNull(minimal.publicKey)
        assertEquals(setOf("BLE"), minimal.transports)
    }

    @Test
    fun `decode v1 JSON rejects malformed or invalid payloads`() {
        val invalidInputs = listOf(
            """{}""",
            """{"v":2,"nodeId":"f1a2b3c4","handle":"ghost_77"}""",
            """{"v":1,"nodeId":"f1a2b3c4"}""",
            """{"v":1,"nodeId":"bad","handle":"ghost_77"}""",
            """{"v":1,"nodeId":"f1a2b3c4","handle":"ab"}""",
            """{"v":1,"nodeId":"f1a2b3c4","handle":"ghost_77","nested":{"a":1}}""",
            """{"v":1,"nodeId":"f1a2b3c4","handle":"ghost_77","v":1}""",
            """{"v":1,"nodeId":"f1a2b3c4","handle":"ghost_77","extra":"x"}""",
            """{"v":1,"nodeId":"f1a2b3c4","handle":"ghost_77",}""",
            """{"v":1,"nodeId":"f1a2b3c4","handle":"ghost_77"} trailing"""
        )
        for (input in invalidInputs) {
            assertTrue("Expected failure for: $input", PairingPayloadCodec.decode(input).isFailure)
        }
    }

    @Test
    fun `decode short manual keys supports compact and colon nodeId formats`() {
        val compact = PairingPayloadCodec.decode("f1a2b3c4:ghost_77").getOrThrow()
        assertEquals(1, compact.version)
        assertEquals("f1a2b3c4", compact.nodeId)
        assertEquals("ghost_77", compact.handle)
        assertNull(compact.publicKey)
        assertEquals(setOf("BLE", "LORA"), compact.transports)

        val colon = PairingPayloadCodec.decode("F1:A2:B3:C4:Ghost_77").getOrThrow()
        assertEquals("f1a2b3c4", colon.nodeId)
        assertEquals("ghost_77", colon.handle)
        assertNull(colon.publicKey)
    }

    @Test
    fun `decode rejects invalid manual keys and garbage inputs`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "f1a2b3c4",
            "f1:a2:b3:c4",
            "f1:a2:b3:ghost_77",
            "f1:a2:b3:c4:d5:ghost_77",
            "zzzzzzzz:ghost_77",
            "f1a2b3c4:ab",
            "f1a2b3c4:way_too_long_handle_17",
            "f1a2b3c4:bad-handle",
            "f1a2b3c4:ghost_77:extra",
            "https://example.com/pair"
        )
        for (input in invalidInputs) {
            assertTrue("Expected failure for: '$input'", PairingPayloadCodec.decode(input).isFailure)
        }
    }

    @Test
    fun `computeFingerprint produces deterministic XXXX-XXXX-XXXX format`() {
        val fp1 = PairingPayloadCodec.computeFingerprint("f1a2b3c4", samplePk)
        val fp2 = PairingPayloadCodec.computeFingerprint("F1:A2:B3:C4", samplePk)
        val fpNull = PairingPayloadCodec.computeFingerprint("f1a2b3c4", null)
        val fpBlank = PairingPayloadCodec.computeFingerprint("f1a2b3c4", "   ")

        assertTrue(fp1.matches(Regex("^[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}$")))
        assertEquals(fp1, fp2)
        assertEquals(fpNull, fpBlank)
        assertNotEquals(fp1, fpNull)
    }

    @Test
    fun `encodeV2 rejects invalid inputs with IllegalArgumentException`() {
        val invalidCases = listOf(
            { PairingPayloadCodec.encodeV2("bad", "ghost_77", samplePk) },
            { PairingPayloadCodec.encodeV2("f1a2b3c4", "ab", samplePk) },
            { PairingPayloadCodec.encodeV2("f1a2b3c4", "ghost_77", "short") },
            { PairingPayloadCodec.encodeV2("f1a2b3c4", "ghost_77", samplePk, emptySet()) },
            { PairingPayloadCodec.encodeV2("f1a2b3c4", "ghost_77", samplePk, setOf("WIFI")) }
        )
        for (block in invalidCases) {
            var threw = false
            try {
                block()
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException", threw)
        }
    }
}
