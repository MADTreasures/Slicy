package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.standin.StandInFileServer
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * How sending a file ends when something happens that the file server of the integration tests
 * cannot be told to do. A stand-in inside the test plays the printer's file server.
 */
class UploadEndingsTest {
    companion object {
        private const val ACCESS_CODE = "12345678"
        private const val PATH = "/job.gcode.3mf"

        private val identity: StandInIdentity? by lazy { StandInIdentity.create(TestData.SERIAL) }
    }

    private val closeables = ArrayList<Closeable>()
    private lateinit var server: StandInFileServer

    @Before
    fun setUp() {
        Assume.assumeTrue("needs the keytool of the JDK to make a certificate for the server", identity != null)
        LanGuard.allowLoopback = true
        server = StandInFileServer(identity!!.context, InetAddress.getLoopbackAddress(), ACCESS_CODE).also { closeables.add(it) }
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        LanGuard.allowLoopback = false
    }

    private fun client(): FtpsClient {
        val trust = PrinterTrustManager(TestData.SERIAL, identity!!.fingerprint)
        val client = FtpsClient(LanGuard.resolve("127.0.0.1"), PrinterTls.context(trust), server.port)
        closeables.add(client)
        client.connect("bblp", ACCESS_CODE)
        return client
    }

    @Test
    fun cancelWhileThePrinterConfirmsTheFileStillCancels() {
        val content = ByteArray(300_000).also { Random(11).nextBytes(it) }
        val cancel = AtomicBoolean(false)
        // All of the file has gone out and the printer is writing it to its storage: the user
        // cancels now, while the upload waits for the printer to confirm.
        server.beforeStoreReply = { cancel.set(true) }
        val client = client()
        try {
            client.upload(PATH, ByteArrayInputStream(content), content.size.toLong(), cancelled = { cancel.get() })
            fail("the upload was cancelled before the printer had confirmed the file")
        } catch (e: TransferCancelledException) {
            // as for a cancel while the blocks go out
        }
        assertNull("the file must not stay on the printer", server.files[PATH])
        assertEquals(listOf("STOR $PATH", "DELE $PATH"), server.requests("STOR", "DELE"))
        // the connection is still in step: the next command gets its own answer
        assertNull(client.size(PATH))
    }

    @Test
    fun sessionRemovesAnUploadUnderThePathItWroteAndNothingElse() {
        val content = ByteArray(100_000).also { Random(12).nextBytes(it) }
        val directory = Files.createTempDirectory("slicy-upload").toFile()
        closeables.add(Closeable { directory.deleteRecursively() })
        val file = File(directory, "local name.3mf").apply { writeBytes(content) }
        val other = "/another job.gcode.3mf"
        server.files[other] = byteArrayOf(1, 2, 3)
        val endpoint = PrinterEndpoint(
            ip = "127.0.0.1",
            serial = TestData.SERIAL,
            accessCode = ACCESS_CODE,
            pinnedCertificate = identity!!.fingerprint,
            ftpPort = server.port,
        )
        val session = PrinterSession(endpoint)

        val path = session.upload(file, "job.gcode.3mf", { _, _ -> }, { false })
        assertEquals(PATH, path)
        assertArrayEquals(content, server.files[path])

        assertTrue(session.removeUpload(path))
        assertNull(server.files[path])
        assertArrayEquals(byteArrayOf(1, 2, 3), server.files[other])
        // first any older file of that name goes, then the file comes, then it goes again
        assertEquals(listOf("DELE $PATH", "STOR $PATH", "DELE $PATH"), server.requests("STOR", "DELE"))
        // nothing is there to remove a second time
        assertFalse(session.removeUpload(path))
    }

    @Test
    fun uploadThatThePrinterEndsWithAnErrorGivesThePrintersReasonAndLeavesNothing() {
        // All of the file went out, but the storage ran full: the printer keeps the part that
        // fitted and says why it stopped.
        val content = ByteArray(300_000).also { Random(13).nextBytes(it) }
        server.keepBytes = 100_000
        server.storeReply = "552 Requested file action aborted. Exceeded storage allocation."
        val client = client()
        try {
            client.upload(PATH, ByteArrayInputStream(content), content.size.toLong())
            fail("a part of a file must not be accepted")
        } catch (e: FtpException) {
            assertEquals(552, e.code)
        }
        assertNull("the cut-off file must not stay on the printer", server.files[PATH])
        assertEquals(listOf("STOR $PATH", "DELE $PATH"), server.requests("STOR", "DELE"))
        // the connection is still in step: the next command gets its own answer
        assertNull(client.size(PATH))
    }

    @Test
    fun printersReasonCountsAlsoWhereNothingOfTheFileIsLeft() {
        val content = ByteArray(300_000).also { Random(14).nextBytes(it) }
        // a printer that clears away what it could not store
        server.beforeStoreReply = { server.files.remove(it) }
        server.storeReply = "451 Requested action aborted. Local error in processing."
        val client = client()
        try {
            client.upload(PATH, ByteArrayInputStream(content), content.size.toLong())
            fail("the printer has not stored the file")
        } catch (e: FtpException) {
            assertEquals(451, e.code)
        }
        assertNull(client.size(PATH))
    }

    @Test
    fun cutOffFileThatThePrinterCallsCompleteIsNotAcceptedAndDoesNotStay() {
        val content = ByteArray(300_000).also { Random(15).nextBytes(it) }
        server.keepBytes = 100_000
        val client = client()
        try {
            client.upload(PATH, ByteArrayInputStream(content), content.size.toLong())
            fail("a part of a file must not be accepted")
        } catch (e: FtpException) {
            fail("the printer had no objection: $e")
        } catch (e: IOException) {
            assertEquals("Incomplete upload: 100000 of 300000 bytes arrived", e.message)
        }
        assertNull("the cut-off file must not stay on the printer", server.files[PATH])
        assertEquals(listOf("STOR $PATH", "DELE $PATH"), server.requests("STOR", "DELE"))
    }

    @Test
    fun fileThatArrivedCompleteCountsAlthoughThePrinterCallsTheTransferBroken() {
        // Some printers end a transfer that went well with an error (community software sees
        // "426 Failure reading network stream" from a P2S): what is on the storage decides.
        val content = ByteArray(300_000).also { Random(16).nextBytes(it) }
        server.storeReply = "426 Failure reading network stream."
        val client = client()
        client.upload(PATH, ByteArrayInputStream(content), content.size.toLong())
        assertArrayEquals(content, server.files[PATH])
        assertEquals(listOf("STOR $PATH"), server.requests("STOR", "DELE"))
    }

    /** A file of [length] bytes that is made up while it is read, so that a large one needs no memory. */
    private class Generated(private val length: Long) : InputStream() {
        private var position = 0L

        override fun read(): Int = if (position >= length) -1 else (position++ and 0x7F).toInt()

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= length) return -1
            val n = minOf(len.toLong(), length - position).toInt()
            for (i in 0 until n) b[off + i] = ((position + i) and 0x7F).toByte()
            position += n
            return n
        }
    }

    /** An upload on a thread of its own, as one that hangs must not hang the test. */
    private class Upload(run: () -> Unit) {
        @Volatile
        var outcome: Throwable? = null

        @Volatile
        var returned = false
        val thread = thread(isDaemon = true, name = "upload") {
            try {
                run()
                returned = true
            } catch (e: Throwable) {
                outcome = e
            }
        }
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for: $what")
    }

    /** Waits until the upload has stopped moving: the printer takes no more data and the buffers on the way are full. */
    private fun waitUntilStuck(sent: AtomicLong) {
        waitFor("the printer to take the first part") { server.received.get() >= server.stallAfter!! }
        var last = -1L
        var since = System.nanoTime()
        waitFor("the upload to come to a halt") {
            val now = sent.get()
            if (now != last) {
                last = now
                since = System.nanoTime()
            }
            System.nanoTime() - since > 1_500_000_000L
        }
    }

    @Test
    fun uploadToAPrinterThatHasStoppedTakingDataCanBeCancelled() {
        // The printer takes the first part of the file and then nothing more, without closing
        // anything: switched off, out of reach of the Wi-Fi, or its file service hangs.
        server.stallAfter = 256 * 1024L
        val length = 256L * 1024 * 1024
        val cancel = AtomicBoolean(false)
        val sent = AtomicLong()
        val client = client()
        val upload = Upload { client.upload(PATH, Generated(length), length, progress = { sent.set(it) }, cancelled = { cancel.get() }) }
        waitUntilStuck(sent)
        assertTrue("the upload is waiting for the printer", upload.thread.isAlive)

        val cancelledAt = System.nanoTime()
        cancel.set(true)
        upload.thread.join(20_000)
        val took = (System.nanoTime() - cancelledAt) / 1_000_000
        assertFalse("Cancel had no effect: the upload is stuck in a write to the printer", upload.thread.isAlive)
        assertTrue("${upload.outcome}", upload.outcome is TransferCancelledException)
        assertTrue("the cancel took $took ms", took < 10_000)
        // and closing does not wait for a printer that says nothing
        val closing = System.nanoTime()
        client.close()
        assertTrue((System.nanoTime() - closing) / 1_000_000 < 2_000)
    }

    @Test
    fun cancelOfAStuckUploadRemovesWhatCameOfTheFileIfThePrinterStillAnswers() {
        // The printer has stopped taking data, but it is still there: a moment after the cancel
        // it reports the broken transfer, as one does that was only busy for a while.
        server.stallAfter = 256 * 1024L
        val length = 256L * 1024 * 1024
        val cancel = AtomicBoolean(false)
        val sent = AtomicLong()
        val client = client()
        val upload = Upload { client.upload(PATH, Generated(length), length, progress = { sent.set(it) }, cancelled = { cancel.get() }) }
        waitUntilStuck(sent)
        cancel.set(true)
        server.endStall()
        upload.thread.join(20_000)
        assertFalse("Cancel had no effect: the upload is stuck in a write to the printer", upload.thread.isAlive)
        assertTrue("${upload.outcome}", upload.outcome is TransferCancelledException)
        assertNull("the part of the file must not stay on the printer", server.files[PATH])
        client.close()
        assertEquals(listOf("STOR $PATH", "DELE $PATH", "QUIT"), server.requests("STOR", "DELE", "QUIT"))
    }

    @Test
    fun uploadToAPrinterThatHasStoppedTakingDataEndsByItself() {
        server.stallAfter = 256 * 1024L
        val length = 256L * 1024 * 1024
        val sent = AtomicLong()
        val client = client()
        val upload = Upload { client.upload(PATH, Generated(length), length, progress = { sent.set(it) }, stallTimeoutMs = 4_000) }
        waitUntilStuck(sent)
        // about 1.5 s of the 4 s have passed; then the transfer is dropped and the printer gets 3 s to say something
        upload.thread.join(25_000)
        assertFalse("the upload is stuck in a write to the printer", upload.thread.isAlive)
        val outcome = upload.outcome
        assertTrue("$outcome", outcome is SocketTimeoutException)
        assertEquals("The printer has stopped taking the file", outcome!!.message)
        assertTrue("${sent.get()} bytes were sent", sent.get() in server.stallAfter!!..length / 2)
    }

    @Test
    fun aSlowPrinterIsNotTakenForOneThatHasStopped() {
        // The printer takes about 800 KB a second, so the file needs about 10 s: far longer
        // than it may go without taking anything (3 s here), which is no limit for the upload.
        server.readPauseMs = 20
        val length = 8L * 1024 * 1024
        val client = client()
        val started = System.nanoTime()
        val lastBlockAt = AtomicLong()
        client.upload(PATH, Generated(length), length, progress = { lastBlockAt.set(System.nanoTime()) }, stallTimeoutMs = 3_000)
        val took = (System.nanoTime() - started) / 1_000_000
        val sending = (lastBlockAt.get() - started) / 1_000_000
        assertEquals(length, server.files[PATH]!!.size.toLong())
        assertTrue("the upload took $took ms", took > 6_000)
        // and it was the blocks that took their time, not only the wait for the confirmation
        assertTrue("the blocks went out within $sending ms", sending > 3_000)
    }

    @Test
    fun printerThatTakesNothingForAWhileStillGetsTheFile() {
        // The printer stops taking data for 6 s in the middle of the file, as one does that is
        // busy writing to its storage, and then goes on. Nobody cancels, and the pause is
        // shorter than what the upload allows (15 s here).
        server.pauseAfter = 256 * 1024L
        server.pauseMs = 6_000
        val length = 16L * 1024 * 1024
        val client = client()
        var lastBlockAt = System.nanoTime()
        var longestWait = 0L
        client.upload(
            PATH,
            Generated(length),
            length,
            progress = {
                val now = System.nanoTime()
                longestWait = maxOf(longestWait, (now - lastBlockAt) / 1_000_000)
                lastBlockAt = now
            },
            stallTimeoutMs = 15_000,
        )
        assertEquals(length, server.files[PATH]!!.size.toLong())
        // a block did wait for the printer, for longer than a cancel would have left it waiting
        assertTrue("the longest wait for a block was $longestWait ms", longestWait > 3_000)
    }
}
