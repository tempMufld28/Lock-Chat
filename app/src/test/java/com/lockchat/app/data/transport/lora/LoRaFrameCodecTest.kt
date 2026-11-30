package com.lockchat.app.data.transport.lora

import com.lockchat.app.domain.model.MeshPacket
import com.lockchat.app.domain.model.NodeInfo
import com.lockchat.app.domain.model.PacketType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoRaFrameCodecTest {

    @Test
    fun `crc16Ccitt matches standard vector and returns 4 lowercase hex chars`() {
        val crc = LoRaFrameCodec.crc16Ccitt("123456789".toByteArray(Charsets.UTF_8))
        assertEquals("29b1", crc)

        val zeroPadded = LoRaFrameCodec.crc16Ccitt(byteArrayOf(0x00))
        assertEquals(4, zeroPadded.length)
        assertTrue(zeroPadded.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `encodeWireFrame and decodeWireFrame roundtrip valid v2 packets`() {
        for (type in PacketType.entries) {
            val packet = MeshPacket(
                version = 2,
                msgId = "m-${type.name.lowercase()}-01",
                type = type,
                fromNodeId = "f1a2b3c4",
                fromHandle = "NeonNode",
                payload = "hola mundo ${type.name}"
            )
            val wire = LoRaFrameCodec.encodeWireFrame(packet)
            assertTrue(wire.startsWith("LC2|${type.name}|"))

            val decoded = LoRaFrameCodec.decodeWireFrame(wire)
            assertEquals(packet, decoded)
        }
    }

    @Test
    fun `decodeWireFrame rejects corrupted CRC and modified payload`() {
        val packet = MeshPacket(
            msgId = "abc123",
            type = PacketType.MSG,
            fromNodeId = "11223344",
            fromHandle = "Alice",
            payload = "mensaje seguro"
        )
        val wire = LoRaFrameCodec.encodeWireFrame(packet)

        // Alterar último carácter del CRC
        val flippedLastChar = if (wire.last() == '0') '1' else '0'
        val badCrcWire = wire.dropLast(1) + flippedLastChar
        assertNull(LoRaFrameCodec.decodeWireFrame(badCrcWire))

        // Alterar el payload manteniendo el CRC original
        val tamperedPayloadWire = wire.replace("mensaje seguro", "mensaje alterado")
        assertNull(LoRaFrameCodec.decodeWireFrame(tamperedPayloadWire))

        // Trama LC2 corrupta con ":" no debe caer a fallback v1
        val corruptV2WithColons = "LC2|MSG|id1|node1|Alice|a:b:c|0000"
        assertNull(LoRaFrameCodec.decodeWireFrame(corruptV2WithColons))
    }

    @Test
    fun `encodeWireFrame and decodeWireFrame escape pipe backslash and newlines`() {
        val packet = MeshPacket(
            msgId = "esc-1",
            type = PacketType.MSG,
            fromNodeId = "aabbccdd",
            fromHandle = "Ali|ce\\1\n",
            payload = "linea1|col2\\ruta\nlinea2\rfin\\|"
        )

        val wire = LoRaFrameCodec.encodeWireFrame(packet)
        // Solo debe haber exactamente 6 separadores '|' sin escapar en todo el frame
        val bodyBeforeCrc = wire.substringBeforeLast('|')
        assertTrue(bodyBeforeCrc.contains("\\|"))
        assertTrue(bodyBeforeCrc.contains("\\\\"))
        assertTrue(bodyBeforeCrc.contains("\\n"))
        assertTrue(bodyBeforeCrc.contains("\\r"))

        val decoded = LoRaFrameCodec.decodeWireFrame(wire)
        assertEquals(packet, decoded)
    }

    @Test
    fun `encodeWireFrame and decodeWireFrame handle trailing backslash before delimiter`() {
        val packet = MeshPacket(
            msgId = "bs-1",
            type = PacketType.PAIR_HELLO,
            fromNodeId = "01020304",
            fromHandle = "Bob\\",
            payload = "test\\"
        )

        val wire = LoRaFrameCodec.encodeWireFrame(packet)
        val decoded = LoRaFrameCodec.decodeWireFrame(wire)
        assertEquals(packet, decoded)
    }

    @Test
    fun `decodeWireFrame supports v1 fallback with deterministic msgId`() {
        val raw = "f1a2b3c4:Alice:PING:42"
        val first = LoRaFrameCodec.decodeWireFrame(raw)
        val second = LoRaFrameCodec.decodeWireFrame(raw)

        assertNotNull(first)
        assertEquals(1, first!!.version)
        assertEquals(PacketType.MSG, first.type)
        assertEquals("f1a2b3c4", first.fromNodeId)
        assertEquals("Alice", first.fromHandle)
        assertEquals("PING:42", first.payload)
        assertTrue(first.msgId.isNotBlank())
        assertEquals(first.msgId, second!!.msgId)

        assertNull(LoRaFrameCodec.decodeWireFrame("sin_separadores"))
        assertNull(LoRaFrameCodec.decodeWireFrame(":Alice:hola"))
    }

    @Test
    fun `buildAtSendCommand uses UTF-8 byte length`() {
        val frame = "LC2|MSG|1|node|Ana|hola ñ 🔒|abcd"
        val expectedBytes = frame.toByteArray(Charsets.UTF_8).size
        val cmd = LoRaFrameCodec.buildAtSendCommand("ffeeddcc", frame)

        assertEquals("AT+SEND=ffeeddcc,$expectedBytes,$frame\r\n", cmd)
        assertTrue(expectedBytes > frame.length)
    }

    @Test
    fun `parseIncomingLine parses OK ERROR INFO RCV with commas and LC2 payload`() {
        assertEquals(LoRaSerialEvent.Ok, LoRaFrameCodec.parseIncomingLine("OK\r\n"))
        assertEquals(
            LoRaSerialEvent.Error("TIMEOUT"),
            LoRaFrameCodec.parseIncomingLine("ERROR: TIMEOUT\r\n")
        )

        val infoEvent = LoRaFrameCodec.parseIncomingLine("+INFO=LC2,915.0,SF7,125,1.2.0\r\n")
        assertEquals(
            LoRaSerialEvent.Info(
                NodeInfo(
                    protocol = "LC2",
                    freqMhz = "915.0",
                    spreadFactor = "SF7",
                    bandwidth = "125",
                    firmwareVersion = "1.2.0"
                )
            ),
            infoEvent
        )

        val rcvCommas = LoRaFrameCodec.parseIncomingLine("+RCV=-72,9.5,f1a2b3c4,15,hola, mundo, si\r\n")
        assertEquals(
            LoRaSerialEvent.Received(
                rssi = -72,
                snr = 9.5f,
                fromNodeId = "f1a2b3c4",
                payload = "hola, mundo, si"
            ),
            rcvCommas
        )

        val originalPacket = MeshPacket(
            msgId = "msg-99",
            type = PacketType.MSG,
            fromNodeId = "a1b2c3d4",
            fromHandle = "Neon",
            payload = "uno, dos, tres|cuatro"
        )
        val wire = LoRaFrameCodec.encodeWireFrame(originalPacket)
        val rcvLc2 = LoRaFrameCodec.parseIncomingLine("+RCV=-65,10.0,a1b2c3d4,${wire.length},$wire\r\n")
        assertTrue(rcvLc2 is LoRaSerialEvent.Received)
        val received = rcvLc2 as LoRaSerialEvent.Received
        assertEquals(-65, received.rssi)
        assertEquals(10.0f, received.snr)
        assertEquals("a1b2c3d4", received.fromNodeId)
        assertEquals(originalPacket, LoRaFrameCodec.decodeWireFrame(received.payload))

        val unknown = LoRaFrameCodec.parseIncomingLine("BOOT:ESP32-S3\r\n")
        assertEquals(LoRaSerialEvent.Unknown("BOOT:ESP32-S3"), unknown)
    }
}
