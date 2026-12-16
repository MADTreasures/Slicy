package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.camera.standin.ChamberImageStandIn
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.util.Random
import javax.imageio.ImageIO
import javax.net.ssl.SSLContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChamberImageTest {
    @Test
    fun theLoginPacketHasTheDocumentedLayout() {
        val packet = ChamberImage.authPacket("bblp", "12345678")
        // OpenBambuAPI video.md, "Authentication": four little-endian words, then user and code, 32 bytes each
        val expected = ByteArray(80)
        byteArrayOf(0x40, 0, 0, 0, 0x00, 0x30, 0, 0).copyInto(expected, 0)
        "bblp".toByteArray().copyInto(expected, 16)
        "12345678".toByteArray().copyInto(expected, 48)
        assertArrayEquals(expected, packet)
        assertEquals(80, packet.size)
        // the same as the stand-in server builds it on its own
        assertArrayEquals(standInLogin("12345678"), packet)
        // a code of the full 32 bytes still fits
        val long = "A".repeat(32)
        assertArrayEquals(standInLogin(long), ChamberImage.authPacket("bblp", long))
    }

    @Test
    fun aCodeThatDoesNotFitIsRefusedWithoutNamingIt() {
        val code = "Q".repeat(20) + "secret-part-33bytes"
        try {
            ChamberImage.authPacket("bblp", code)
            fail("accepted")
        } catch (e: AccessCodeTooLongException) {
            assertFalse(e.message.orEmpty().contains("secret"))
            assertFalse(e.message.orEmpty().contains(code.length.toString()))
        }
    }

    private fun standInLogin(code: String): ByteArray =
        ChamberImageStandIn(SSLContext.getDefault(), code, InetAddress.getLoopbackAddress()).use { it.expectedLogin }

    private fun jpeg(width: Int, height: Int, seed: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val random = Random(seed.toLong())
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, if ((x / 8 + y / 8) % 2 == 0) random.nextInt() else 0x204080)
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "jpg", out)
        return out.toByteArray()
    }

    /** Gives the bytes in pieces of random size, and (always first, then now and then) a read timeout in between. */
    private class ChoppyInput(private val data: ByteArray, seed: Long, private val maxPiece: Int, private val timeouts: Boolean) : InputStream() {
        private val random = Random(seed)
        private var position = 0
        private var calls = 0

        override fun read(): Int = throw UnsupportedOperationException()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (timeouts && (calls++ == 0 || random.nextInt(4) == 0)) throw SocketTimeoutException("test")
            if (position >= data.size) return -1
            val n = minOf(len, data.size - position, 1 + random.nextInt(maxPiece))
            System.arraycopy(data, position, b, off, n)
            position += n
            return n
        }
    }

    private fun readAll(input: InputStream, idle: () -> Unit = {}): List<ByteArray> {
        val reader = ChamberFrameReader(input, idle)
        val frames = ArrayList<ByteArray>()
        while (true) frames.add(reader.next() ?: return frames)
    }

    @Test
    fun framesComeOutWholeHoweverTheBytesArrive() {
        val pictures = listOf(jpeg(64, 48, 1), jpeg(32, 32, 2), jpeg(128, 72, 3), jpeg(8, 8, 4))
        val stream = ByteArrayOutputStream()
        for (picture in pictures) stream.write(ChamberImageStandIn.frame(picture))
        val bytes = stream.toByteArray()
        for (seed in 0L until 40L) {
            var idles = 0
            // pieces of 1 to 5 bytes split headers; up to the whole stream merges frames
            val maxPiece = if (seed % 2 == 0L) 5 else bytes.size
            val frames = readAll(ChoppyInput(bytes, seed, maxPiece, timeouts = seed % 3 == 0L)) { idles++ }
            assertEquals(pictures.size, frames.size)
            for (i in pictures.indices) assertArrayEquals(pictures[i], frames[i])
            if (seed % 3 == 0L) assertTrue(idles > 0)
        }
    }

    @Test
    fun anImpossibleSizeEndsTheStream() {
        for (size in listOf(0L, 3L, ChamberImage.MAX_PAYLOAD + 1L, 0xFFFFFFFFL)) {
            val header = ByteArray(16)
            for (i in 0 until 4) header[i] = (size shr (8 * i)).toByte()
            val input = (ChamberImageStandIn.frame(jpeg(16, 16, 1)) + header + ByteArray(64)).inputStream()
            val reader = ChamberFrameReader(input) {}
            assertTrue(reader.next() != null)
            try {
                reader.next()
                fail("size $size accepted")
            } catch (e: ProtocolException) {
                // expected
            }
        }
    }

    @Test
    fun aPayloadThatIsNoJpegIsSkippedButNotForever() {
        val good = jpeg(16, 16, 5)
        val noStart = good.copyOf().also { it[0] = 0 }
        val noEnd = good.copyOf().also { it[it.size - 1] = 0 }
        val frames = readAll((ChamberImageStandIn.frame(noStart) + ChamberImageStandIn.frame(good) + ChamberImageStandIn.frame(noEnd) + ChamberImageStandIn.frame(good)).inputStream())
        assertEquals(2, frames.size)
        frames.forEach { assertArrayEquals(good, it) }

        val reader = ChamberFrameReader((ChamberImageStandIn.frame(noStart) + ChamberImageStandIn.frame(noEnd) + ChamberImageStandIn.frame(noStart) + ChamberImageStandIn.frame(good)).inputStream()) {}
        try {
            reader.next()
            fail("three bad pictures in a row accepted")
        } catch (e: ProtocolException) {
            assertEquals(3L, reader.framesSkipped)
        }
    }

    @Test
    fun theEndOfTheStreamIsTold() {
        val frame = ChamberImageStandIn.frame(jpeg(16, 16, 6))
        // between frames: the end
        assertEquals(1, readAll(frame.inputStream()).size)
        // in a header or a picture: an error
        for (cut in listOf(frame.size + 7, frame.size + 16 + 10)) {
            val reader = ChamberFrameReader((frame + frame).copyOf(cut).inputStream()) {}
            reader.next()
            try {
                reader.next()
                fail("cut at $cut accepted")
            } catch (e: EOFException) {
                // expected
            }
        }
    }

    @Test
    fun randomBytesNeverBreakTheReader() {
        val random = Random(11)
        val good = ChamberImageStandIn.frame(jpeg(16, 16, 7))
        repeat(2000) { round ->
            val data = ByteArray(random.nextInt(200))
            random.nextBytes(data)
            // sometimes a plausible size in front, so that the payload checks run as well
            if (round % 2 == 0 && data.size >= 4) {
                val size = random.nextInt(300)
                for (i in 0 until 4) data[i] = (size shr (8 * i)).toByte()
            }
            val input = (if (round % 3 == 0) good + data else data).inputStream()
            try {
                readAll(input)
            } catch (e: ProtocolException) {
                // fine: garbage recognised
            } catch (e: EOFException) {
                // fine: cut off
            }
        }
    }

    @Test
    fun theSizeComesFromTheJpegFrameHeader() {
        assertEquals(64 to 48, ChamberImage.jpegSize(jpeg(64, 48, 1)))
        assertEquals(1280 to 720, ChamberImage.jpegSize(jpeg(1280, 720, 2)))
        assertNull(ChamberImage.jpegSize(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())))
        assertNull(ChamberImage.jpegSize(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)))
        val random = Random(3)
        repeat(1000) {
            val data = ByteArray(random.nextInt(64) + 2).also { random.nextBytes(it) }
            data[0] = 0xFF.toByte()
            data[1] = 0xD8.toByte()
            ChamberImage.jpegSize(data) // must not throw
        }
    }
}
