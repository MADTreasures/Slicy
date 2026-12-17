package io.github.madtreasures.slicy.printerlink.camera.standin

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * The JPEG stream of port 6000 (P1 and A1 printers) as OpenBambuAPI video.md documents it:
 * after TLS the client sends 80 bytes (0x40, 0x3000, 0, 0 as little-endian 32-bit words, then
 * "bblp" and the access code, each zero-padded to 32 bytes); the server then sends frames of a
 * 16-byte header (little-endian payload size, 0, 1, 0) and a JPEG file.
 *
 * A login that differs from the expected bytes in any byte is answered by closing the
 * connection without sending anything, as the printers do with a wrong access code
 * (ha-bambulab bambu_client.py:237-240, ChamberImageThread).
 *
 * It can start a TLS 1.2 renegotiation once per connection ([renegotiateAfterFrames]).
 */
class ChamberImageStandIn(context: SSLContext, accessCode: String, bindAddress: InetAddress, port: Int = 0) : TlsStandIn(context, bindAddress, port) {
    /** How the frames are cut into writes (and so into TLS records and TCP segments). */
    enum class Chunking {
        /** Header and picture in one write. */
        WHOLE,

        /** Random pieces of 1 to 700 bytes, each written on its own. */
        PIECES,

        /** Three frames at a time in one write. */
        MERGED,
    }

    /** The login a client has to send, built from the documented layout. */
    val expectedLogin: ByteArray = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0x40)
        putInt(0x3000)
        putInt(0)
        putInt(0)
        put("bblp".toByteArray(Charsets.US_ASCII).copyOf(32))
        put(accessCode.toByteArray(Charsets.US_ASCII).copyOf(32))
    }.array()

    /** The pictures to send, one after the other, again and again. */
    @Volatile
    var pictures: List<ByteArray> = emptyList()

    @Volatile
    var intervalMs = 40L

    @Volatile
    var chunking = Chunking.WHOLE

    /** Close the connection after this many frames (0 or less: never). */
    @Volatile
    var closeAfterFrames = -1

    /**
     * Start a TLS 1.2 renegotiation after this many frames (0: right after the login, before the
     * first one; less than 0: never), once per connection, sending as [renegotiation] says meanwhile.
     */
    @Volatile
    var renegotiateAfterFrames = -1

    @Volatile
    var renegotiation = Renegotiation.INTERLEAVED

    /** If set, called instead of sending pictures after a good login: sends whatever a test needs. */
    @Volatile
    var afterLogin: ((OutputStream) -> Unit)? = null

    /** Every login packet received, as received. */
    val logins = CopyOnWriteArrayList<ByteArray>()
    val goodLogins = AtomicInteger()
    val badLogins = AtomicInteger()
    val framesSent = AtomicInteger()

    private val random = Random(7)

    init {
        startAccepting()
    }

    override fun serve(socket: SSLSocket, input: InputStream, output: OutputStream) {
        val login = ByteArray(80)
        readFully(input, login)
        logins.add(login)
        if (!login.contentEquals(expectedLogin)) {
            badLogins.incrementAndGet()
            socket.close()
            return
        }
        goodLogins.incrementAndGet()
        afterLogin?.let {
            it(output)
            return
        }
        var sent = 0
        val pending = ByteArrayOutputStream()
        val renegotiateAfter = renegotiateAfterFrames
        // the client's part of a new handshake has to be read by someone
        if (renegotiateAfter >= 0) readInTheBackground(input)
        while (!socket.isClosed) {
            val list = pictures
            if (list.isEmpty()) {
                Thread.sleep(20)
                continue
            }
            if (sent == renegotiateAfter && pending.size() == 0) renegotiate(socket, renegotiation)
            val picture = list[sent % list.size]
            val frame = frame(picture)
            when (chunking) {
                Chunking.WHOLE -> {
                    output.write(frame)
                    output.flush()
                }
                Chunking.PIECES -> {
                    var at = 0
                    while (at < frame.size) {
                        val n = minOf(frame.size - at, 1 + random.nextInt(700))
                        output.write(frame, at, n)
                        output.flush()
                        at += n
                    }
                }
                Chunking.MERGED -> {
                    pending.write(frame)
                    if ((sent + 1) % 3 == 0) {
                        output.write(pending.toByteArray())
                        output.flush()
                        pending.reset()
                    }
                }
            }
            sent++
            framesSent.incrementAndGet()
            if (closeAfterFrames in 1..sent) {
                if (pending.size() > 0) {
                    output.write(pending.toByteArray())
                    output.flush()
                }
                socket.close()
                return
            }
            if (intervalMs > 0) Thread.sleep(intervalMs)
        }
    }

    private fun readInTheBackground(input: InputStream) {
        Thread({
            try {
                val buffer = ByteArray(4096)
                while (input.read(buffer) >= 0) {
                    // the client sends nothing after its login
                }
            } catch (e: IOException) {
                // the connection ended
            }
        }, "stand-in-reader-$port").apply {
            isDaemon = true
            start()
        }
    }

    companion object {
        /** A frame as the printer sends it: the 16-byte header, then the picture. */
        fun frame(picture: ByteArray): ByteArray =
            ByteBuffer.allocate(16 + picture.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(picture.size)
                putInt(0)
                putInt(1)
                putInt(0)
                put(picture)
            }.array()
    }
}
