package io.github.madtreasures.slicy.printerlink

import io.github.madtreasures.slicy.printerlink.standin.StandInFileServer
import io.github.madtreasures.slicy.printerlink.standin.StandInIdentity
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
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
}
