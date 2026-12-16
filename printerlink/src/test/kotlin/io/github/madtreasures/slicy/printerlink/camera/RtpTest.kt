package io.github.madtreasures.slicy.printerlink.camera

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Builds RTP packets by hand (RFC 3550 section 5.1). */
internal object Rtp {
    fun packet(
        sequence: Int,
        timestamp: Long,
        payload: ByteArray,
        marker: Boolean = false,
        payloadType: Int = 96,
        ssrc: Long = 0x11223344,
        csrcs: Int = 0,
        extensionWords: Int = -1,
        padding: Int = 0,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(0x80 or (if (padding > 0) 0x20 else 0) or (if (extensionWords >= 0) 0x10 else 0) or csrcs)
        out.write((if (marker) 0x80 else 0) or payloadType)
        out.write(sequence shr 8)
        out.write(sequence and 0xFF)
        for (shift in listOf(24, 16, 8, 0)) out.write(((timestamp shr shift) and 0xFF).toInt())
        for (shift in listOf(24, 16, 8, 0)) out.write(((ssrc shr shift) and 0xFF).toInt())
        repeat(csrcs * 4) { out.write(0xCC) }
        if (extensionWords >= 0) {
            out.write(0xBE)
            out.write(0xDE)
            out.write(extensionWords shr 8)
            out.write(extensionWords and 0xFF)
            repeat(extensionWords * 4) { out.write(0xEE) }
        }
        out.write(payload)
        if (padding > 0) {
            repeat(padding - 1) { out.write(0) }
            out.write(padding)
        }
        return out.toByteArray()
    }
}

class RtpTest {
    @Test
    fun theHeaderFieldsAreRead() {
        val payload = byteArrayOf(0x65, 1, 2, 3)
        val bytes = Rtp.packet(sequence = 0xABCD, timestamp = 0xFEDCBA98L, payload = payload, marker = true, payloadType = 97, ssrc = 0x8899AABBL)
        val packet = RtpPacket.parse(bytes)!!
        assertEquals(0xABCD, packet.sequence)
        assertEquals(0xFEDCBA98L, packet.timestamp)
        assertEquals(0x8899AABBL, packet.ssrc)
        assertEquals(97, packet.payloadType)
        assertTrue(packet.marker)
        assertArrayEquals(payload, packet.data.copyOfRange(packet.payloadOffset, packet.payloadOffset + packet.payloadLength))
    }

    @Test
    fun csrcExtensionAndPaddingAreSkipped() {
        val payload = byteArrayOf(0x41, 9, 8, 7, 6)
        for (csrcs in listOf(0, 1, 15)) for (extension in listOf(-1, 0, 3)) for (padding in listOf(0, 1, 4)) {
            val packet = RtpPacket.parse(Rtp.packet(1, 2, payload, csrcs = csrcs, extensionWords = extension, padding = padding))!!
            assertFalse(packet.marker)
            assertArrayEquals("$csrcs $extension $padding", payload, packet.data.copyOfRange(packet.payloadOffset, packet.payloadOffset + packet.payloadLength))
        }
    }

    @Test
    fun brokenPacketsAreRefused() {
        val good = Rtp.packet(1, 2, byteArrayOf(1, 2, 3))
        assertNull(RtpPacket.parse(good.copyOf(11)))
        assertNull(RtpPacket.parse(good.copyOf().also { it[0] = 0x40 })) // version 1
        assertNull(RtpPacket.parse(good.copyOf().also { it[0] = (0x80 or 15).toByte() })) // CSRCs beyond the end
        assertNull(RtpPacket.parse(good.copyOf().also { it[0] = 0x90.toByte() })) // extension beyond the end
        val padded = Rtp.packet(1, 2, byteArrayOf(1, 2, 3), padding = 2)
        assertNull(RtpPacket.parse(padded.copyOf().also { it[it.size - 1] = 0 })) // padding count 0
        assertNull(RtpPacket.parse(padded.copyOf().also { it[it.size - 1] = 9 })) // more padding than payload
        assertNull(RtpPacket.parse(good, 4, good.size)) // range beyond the array
        // a payload of zero bytes is a valid packet
        assertEquals(0, RtpPacket.parse(Rtp.packet(1, 2, ByteArray(0)))!!.payloadLength)
    }

    @Test
    fun randomBytesNeverBreakTheParser() {
        val random = Random(1)
        repeat(20_000) {
            val bytes = ByteArray(random.nextInt(64)).also { random.nextBytes(it) }
            val packet = RtpPacket.parse(bytes) ?: return@repeat
            assertTrue(packet.payloadOffset >= 12 && packet.payloadLength >= 0 && packet.payloadOffset + packet.payloadLength <= bytes.size)
        }
    }
}
