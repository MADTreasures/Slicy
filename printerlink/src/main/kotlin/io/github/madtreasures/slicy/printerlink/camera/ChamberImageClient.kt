package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.TlsRenegotiationException
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.SocketTimeoutException

/**
 * The JPEG stream on port 6000 of the P1 and A1 families, as OpenBambuAPI video.md documents it
 * and ha-bambulab (bambu_client.py, ChamberImageThread) and bambuddy (camera.py) implement it.
 *
 * After the TLS handshake the client sends an 80-byte login: four little-endian 32-bit words
 * 0x40 (size of what follows), 0x3000 (type), 0, 0, then the user name and the access code,
 * each padded with zero bytes to 32 bytes. The printer then sends picture after picture: a
 * 16-byte header (little-endian payload size, then 0, 1, 0) and the JPEG file of that size.
 */
internal object ChamberImage {
    const val USER = "bblp"
    const val AUTH_SIZE = 80
    const val HEADER_SIZE = 16

    /** Larger "pictures" are garbage (bambuddy camera.py:495 allows 10 MB; video.md: 1280x720 JPEGs). */
    const val MAX_PAYLOAD = 8 * 1024 * 1024

    /** The login packet. The code is encoded as UTF-8 (ASCII for real access codes), as bambuddy does. */
    fun authPacket(user: String, accessCode: String): ByteArray {
        val userBytes = user.toByteArray(Charsets.UTF_8)
        val codeBytes = accessCode.toByteArray(Charsets.UTF_8)
        require(userBytes.size <= 32) { "The user name is too long" }
        if (codeBytes.size > 32) throw AccessCodeTooLongException()
        val packet = ByteArray(AUTH_SIZE)
        putLittleEndian(packet, 0, 0x40)
        putLittleEndian(packet, 4, 0x3000)
        // bytes 8 to 15 stay 0
        userBytes.copyInto(packet, 16)
        codeBytes.copyInto(packet, 48)
        return packet
    }

    private fun putLittleEndian(target: ByteArray, offset: Int, value: Int) {
        for (i in 0 until 4) target[offset + i] = (value shr (8 * i)).toByte()
    }

    fun isJpeg(data: ByteArray): Boolean =
        data.size >= 4 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() &&
            data[data.size - 2] == 0xFF.toByte() && data[data.size - 1] == 0xD9.toByte()

    /** Width and height from the frame header (SOF marker, ITU-T T.81 B.2.2), or null if there is none before the scan. */
    fun jpegSize(data: ByteArray): Pair<Int, Int>? {
        fun u8(i: Int) = data[i].toInt() and 0xFF
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        var i = 2
        while (i + 3 < data.size) {
            if (u8(i) != 0xFF) return null
            val marker = u8(i + 1)
            when {
                marker == 0xFF -> i++ // fill byte
                marker == 0x01 || marker in 0xD0..0xD7 -> i += 2 // markers without a length
                marker == 0xDA || marker == 0xD9 -> return null // the scan starts: no frame header came
                else -> {
                    val length = u16(i + 2)
                    if (length < 2) return null
                    if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                        if (i + 8 >= data.size) return null
                        val height = u16(i + 5)
                        val width = u16(i + 7)
                        return if (width > 0 && height > 0) width to height else null
                    }
                    i += 2 + length
                }
            }
        }
        return null
    }
}

/**
 * Reads the frames of the port-6000 stream. A header whose size is impossible ends the stream
 * with a [ProtocolException] (the stream cannot be resynchronised: the header has no marker); a
 * payload of the right size that is not a JPEG file is skipped, but several in a row end the
 * stream as well.
 *
 * Reads go through [fill]: when the socket's read timeout expires, [idle] is called and the
 * read is repeated, so a timeout never loses data.
 */
internal class ChamberFrameReader(private val input: InputStream, private val idle: () -> Unit) {
    var framesSkipped = 0L
        private set
    var bytesReceived = 0L
        private set
    private var badInARow = 0

    /** The next JPEG picture, or null if the connection ended between two frames. */
    fun next(): ByteArray? {
        while (true) {
            val header = ByteArray(ChamberImage.HEADER_SIZE)
            if (!readFully(header, allowEnd = true)) return null
            val size = (header[0].toLong() and 0xFF) or ((header[1].toLong() and 0xFF) shl 8) or
                ((header[2].toLong() and 0xFF) shl 16) or ((header[3].toLong() and 0xFF) shl 24)
            if (size < 4 || size > ChamberImage.MAX_PAYLOAD) throw ProtocolException("unexpected data")
            val payload = ByteArray(size.toInt())
            readFully(payload, allowEnd = false)
            if (ChamberImage.isJpeg(payload)) {
                badInARow = 0
                return payload
            }
            framesSkipped++
            if (++badInARow >= MAX_BAD_IN_A_ROW) throw ProtocolException("unexpected data")
        }
    }

    /** @return false if the stream ended before the first byte and [allowEnd] */
    private fun readFully(target: ByteArray, allowEnd: Boolean): Boolean {
        var done = 0
        while (done < target.size) {
            val n = try {
                input.read(target, done, target.size - done)
            } catch (e: SocketTimeoutException) {
                idle()
                continue
            }
            if (n < 0) {
                if (done == 0 && allowEnd) return false
                throw EOFException("connection closed")
            }
            done += n
            bytesReceived += n
        }
        return true
    }

    private companion object {
        const val MAX_BAD_IN_A_ROW = 3
    }
}

/** The access code does not fit into the login packet (more than 32 bytes). Names neither the code nor its length. */
internal class AccessCodeTooLongException : IllegalArgumentException("The access code is too long")

/** The printer closed the port-6000 connection after the login without sending anything. */
internal class ChamberRefusedException : IOException("closed after the login")

/** Ends a client's read loop on request; not an error. */
internal class StopRequested : IOException("stopped")

/** One connection to the port-6000 stream: logs in and delivers pictures until stopped or broken. */
internal class ChamberImageClient(
    private val channel: CameraChannel,
    private val accessCode: String,
    private val onFrame: (JpegFrame) -> Unit,
    private val pollMs: Int = 250,
    private val stallMs: Long = 30_000,
    private val clock: () -> Long = System::nanoTime,
) {
    @Volatile
    var stopRequested = false

    var frames = 0L
        private set

    private var lastProgress = 0L

    private lateinit var reader: ChamberFrameReader

    /**
     * Runs until [stopRequested] (returns normally) or the connection fails (throws).
     * @throws ChamberRefusedException if the connection ended before anything came
     */
    fun run() {
        val packet = ChamberImage.authPacket(ChamberImage.USER, accessCode)
        try {
            channel.output.write(packet)
            channel.output.flush()
        } catch (e: IOException) {
            if (e is TlsRenegotiationException) throw e
            throw ChamberRefusedException()
        } finally {
            packet.fill(0)
        }
        channel.setReadTimeout(pollMs)
        lastProgress = clock()
        reader = ChamberFrameReader(channel.input) { idle() }
        try {
            while (true) {
                val data = try {
                    reader.next()
                } catch (e: IOException) {
                    // a renegotiation the printer started is no refusal of the login
                    if (e is StopRequested || e is SocketTimeoutException || e is TlsRenegotiationException) throw e
                    if (reader.bytesReceived == 0L) throw ChamberRefusedException()
                    throw e
                }
                if (data == null) {
                    if (reader.bytesReceived == 0L) throw ChamberRefusedException()
                    throw EOFException("connection closed")
                }
                lastProgress = clock()
                frames++
                onFrame(JpegFrame(data, lastProgress))
                if (stopRequested) throw StopRequested()
            }
        } catch (e: StopRequested) {
            return
        }
    }

    private fun idle() {
        if (stopRequested) throw StopRequested()
        if (clock() - lastProgress > stallMs * 1_000_000) throw SocketTimeoutException("no picture")
    }
}
