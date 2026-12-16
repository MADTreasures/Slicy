package io.github.madtreasures.slicy.printerlink.camera

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RtspMessagesTest {
    private fun interleaved(channel: Int, data: ByteArray) = byteArrayOf('$'.code.toByte(), channel.toByte(), (data.size shr 8).toByte(), data.size.toByte()) + data

    private class ChoppyInput(private val data: ByteArray, seed: Long, private val timeouts: Boolean) : InputStream() {
        private val random = Random(seed)
        private var position = 0
        private var calls = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (timeouts && (calls++ == 0 || random.nextInt(3) == 0)) throw SocketTimeoutException("test")
            if (position >= data.size) return -1
            val n = minOf(len, data.size - position, 1 + random.nextInt(9))
            System.arraycopy(data, position, b, off, n)
            position += n
            return n
        }
    }

    private fun items(bytes: ByteArray, seed: Long = 0, timeouts: Boolean = false, idle: () -> Unit = {}): List<RtspItem> {
        val reader = RtspReader(ChoppyInput(bytes, seed, timeouts), idle)
        val out = ArrayList<RtspItem>()
        while (true) out.add(reader.next() ?: return out)
    }

    @Test
    fun responsesAndInterleavedPacketsComeApartWhereverTheBytesAreCut() {
        val sdp = "v=0\r\nm=video 0 RTP/AVP 96\r\n".toByteArray()
        val stream = ByteArrayOutputStream()
        stream.write(interleaved(0, byteArrayOf(1, 2, 3)))
        stream.write("RTSP/1.0 200 OK\r\nCSeq: 3\r\nContent-Type: application/sdp\r\nContent-Length: ${sdp.size}\r\n\r\n".toByteArray())
        stream.write(sdp)
        stream.write(interleaved(1, ByteArray(0)))
        // bare LF line ends, a folded header, empty lines between messages
        stream.write("\r\n\nRTSP/1.0 401 Unauthorized\nCSeq: 4\nWWW-Authenticate: Digest realm=\"r\",\n  nonce=\"n\"\n\n".toByteArray())
        stream.write(interleaved(0, ByteArray(1500) { it.toByte() }))
        stream.write("GET_PARAMETER rtsp://192.168.1.5/x RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())
        val bytes = stream.toByteArray()
        for (seed in 0L until 30L) {
            var idles = 0
            val all = items(bytes, seed, timeouts = seed % 2 == 0L) { idles++ }
            assertEquals(6, all.size)
            assertArrayEquals(byteArrayOf(1, 2, 3), (all[0] as RtspItem.Interleaved).data)
            val ok = (all[1] as RtspItem.Message).message
            assertEquals(200, ok.statusCode)
            assertEquals(3, ok.cseq)
            assertArrayEquals(sdp, ok.body)
            assertEquals(1, (all[2] as RtspItem.Interleaved).channel)
            val refused = (all[3] as RtspItem.Message).message
            assertEquals(401, refused.statusCode)
            assertEquals("Digest realm=\"r\", nonce=\"n\"", refused.header("www-authenticate"))
            assertEquals(1500, (all[4] as RtspItem.Interleaved).data.size)
            val request = (all[5] as RtspItem.Message).message
            assertEquals("GET_PARAMETER", request.method)
            assertEquals(-1, request.statusCode)
            if (seed % 2 == 0L) assertTrue(idles > 0)
        }
    }

    @Test
    fun garbageAndOversizedMessagesAreRefused() {
        val cases = listOf(
            "\u0000\u0001junk".toByteArray(),
            "rtsp/1.0 200 OK\r\n\r\n".toByteArray(),
            "RTSP/1.0 200 OK\r\nno colon here\r\n\r\n".toByteArray(),
            "RTSP/1.0 200 OK\r\nContent-Length: -5\r\n\r\n".toByteArray(),
            "RTSP/1.0 200 OK\r\nContent-Length: ${RtspReader.MAX_BODY_BYTES + 1}\r\n\r\n".toByteArray(),
            "RTSP/1.0 200 OK\r\nX: ${"a".repeat(RtspReader.MAX_LINE_BYTES + 10)}\r\n\r\n".toByteArray(),
            ("RTSP/1.0 200 OK\r\n" + "X: y\r\n".repeat(RtspReader.MAX_HEADERS + 1) + "\r\n").toByteArray(),
            "RTSP/1.0 200 OK\r\nX: a\u0007b\r\n\r\n".toByteArray(),
            "\r\n".repeat(100).toByteArray(),
        )
        for (case in cases) {
            try {
                items(case)
                fail("accepted: ${String(case).take(40)}")
            } catch (e: ProtocolException) {
                // expected
            }
        }
    }

    @Test
    fun aMessageCutOffIsAnError() {
        val full = "RTSP/1.0 200 OK\r\nContent-Length: 10\r\n\r\n0123456789".toByteArray()
        for (cut in listOf(5, 20, full.size - 3)) {
            try {
                items(full.copyOf(cut))
                fail("cut at $cut accepted")
            } catch (e: EOFException) {
                // expected
            }
        }
        try {
            items(interleaved(0, ByteArray(100)).copyOf(50))
            fail("cut packet accepted")
        } catch (e: EOFException) {
            // expected
        }
        assertEquals(0, items(ByteArray(0)).size)
    }

    @Test
    fun randomBytesNeverBreakTheReader() {
        val random = Random(5)
        val prefixes = listOf("", "RTSP/1.0 200 OK\r\n", "$", "SETUP x RTSP/1.0\r\nContent-Length: 3\r\n")
        repeat(3000) { round ->
            val noise = ByteArray(random.nextInt(300)).also { random.nextBytes(it) }
            val bytes = prefixes[round % prefixes.size].toByteArray() + noise
            try {
                items(bytes, round.toLong())
            } catch (e: ProtocolException) {
                // recognised as garbage
            } catch (e: EOFException) {
                // cut off
            }
        }
    }

    @Test
    fun controlAddressesAreResolvedLikeCommonClientsDo() {
        val base = "rtsps://192.168.1.5:322/streaming/live/1"
        assertEquals(base, RtspUrls.resolve(base, null))
        assertEquals(base, RtspUrls.resolve(base, "*"))
        assertEquals("$base/trackID=0", RtspUrls.resolve(base, "trackID=0"))
        assertEquals("$base/trackID=0", RtspUrls.resolve("$base/", "trackID=0"))
        assertEquals("$base/track1", RtspUrls.resolve("$base/", "/track1"))
        assertEquals("rtsps://192.168.1.5:322/other/track", RtspUrls.resolve(base, "rtsps://192.168.1.5:322/other/track"))
        assertTrue(RtspUrls.usable(base))
        for (bad in listOf("", "rtsps://a b", "rtsps://a\r\nX: y", "rtsps://ä", "x".repeat(1025))) {
            assertTrue(bad, !RtspUrls.usable(bad))
        }
    }

    @Test
    fun onlyThePathOfAnAddressOfTheConfiguredPrinterIsUsed() {
        val ip = "192.168.1.5"
        fun path(url: String, reported: String?) = RtspUrls.streamPath(url, reported, ip)
        assertEquals("/streaming/live/1", path("rtsps://192.168.1.5:322/streaming/live/1", "/streaming/live/1"))
        assertEquals("/streaming/live/2", path("rtsps://192.168.1.5:322/streaming/live/2", "/streaming/live/2"))
        assertEquals("/streaming/live/2", path("rtsps://192.168.1.5/streaming/live/2", "/streaming/live/2"))
        // another host, also a public one or a name: its path is not taken either
        assertEquals(RtspUrls.DEFAULT_PATH, path("rtsps://192.168.1.6:322/streaming/live/2", "/streaming/live/2"))
        assertEquals(RtspUrls.DEFAULT_PATH, path("rtsps://203.0.113.7:322/x", "/x"))
        assertEquals(RtspUrls.DEFAULT_PATH, path("rtsps://printer.example.com/x", "/x"))
        assertEquals(RtspUrls.DEFAULT_PATH, path("rtsps://192.168.1.50/x", "/x"))
        // nothing reported, or a path that could break a request line
        assertEquals(RtspUrls.DEFAULT_PATH, path("", null))
        assertEquals(RtspUrls.DEFAULT_PATH, path("disable", null))
        assertEquals(RtspUrls.DEFAULT_PATH, path("rtsps://192.168.1.5/a\"b", "/a\"b"))
        assertEquals(RtspUrls.DEFAULT_PATH, path("rtsps://192.168.1.5/a b", "/a b"))
    }
}
