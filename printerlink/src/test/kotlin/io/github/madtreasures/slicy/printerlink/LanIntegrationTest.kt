package io.github.madtreasures.slicy.printerlink

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.conscrypt.Conscrypt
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
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Runs the module against real servers on this machine that stand in for a printer: an MQTT
 * broker and an FTPS server (see scripts/lan-testserver.sh). Enabled with
 * -PprinterlinkIt=<config file written by that script>.
 *
 * Every test runs twice: with the TLS implementation of the JDK and with Conscrypt, the
 * implementation that Android uses.
 */
@RunWith(Parameterized::class)
class LanIntegrationTest(private val tls: String) {
    private class Config(file: File) {
        private val properties = Properties().apply { file.inputStream().use { load(it) } }

        private fun value(key: String) = properties.getProperty(key) ?: error("$key is missing in $properties")

        val host = value("host")
        val mqttPort = value("mqttPort").toInt()
        val ftpPort = value("ftpPort").toInt()
        val serial = value("serial")
        val accessCode = value("accessCode")
        val certSha256 = value("certSha256")
        val caPem = File(value("caPem"))
        val otherCertPem = File(value("otherCertPem"))
        val ftpRoot = File(value("ftpRoot"))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun implementations(): List<Array<String>> = listOf(arrayOf("platform"), arrayOf("conscrypt"))
    }

    private lateinit var config: Config
    private val closeables = ArrayList<Closeable>()

    @Before
    fun setUp() {
        val path = System.getProperty("printerlink.it")
        Assume.assumeTrue("needs -PprinterlinkIt=<config file>, see scripts/lan-testserver.sh", !path.isNullOrBlank())
        config = Config(File(path!!))
        LanGuard.allowLoopback = true
        PrinterTls.provider = if (tls == "conscrypt") Conscrypt.newProvider() else null
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        for (file in serverFiles.reversed()) file.delete()
        downloadDirectory?.deleteRecursively()
        LanGuard.allowLoopback = false
        PrinterTls.provider = null
    }

    // Files that a test put into the directory of the FTPS server, and directories it made there.
    private val serverFiles = ArrayList<File>()
    private var downloadDirectory: File? = null

    /** A name that no other run on the shared servers uses. */
    private fun unique(what: String): String = "it_${what}_${tls}_" + java.lang.Long.toString(System.nanoTime(), 36)

    /** Puts a file where the FTPS server shows it under [path]; it is removed after the test. */
    private fun serverFile(path: String, content: ByteArray): File {
        val file = File(config.ftpRoot, path)
        serverDirectory(file.parentFile)
        file.writeBytes(content)
        serverFiles.add(file)
        return file
    }

    private fun serverDirectory(directory: File) {
        // Only a directory made here is removed again, and only if nothing else is in it by then.
        if (directory.mkdir()) serverFiles.add(directory)
        assertTrue("$directory", directory.isDirectory)
    }

    /** A directory on this computer for downloaded files. */
    private fun downloads(): File =
        downloadDirectory ?: java.nio.file.Files.createTempDirectory("slicy-it").toFile().also { downloadDirectory = it }

    private fun address() = LanGuard.resolve(config.host)

    private fun pinnedContext(): SSLContext = PrinterTls.context(PrinterTrustManager(config.serial, config.certSha256))

    private val reportTopic get() = "device/${config.serial}/report"
    private val requestTopic get() = "device/${config.serial}/request"

    private fun waitFor(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for: $what")
    }

    private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    // ---------------------------------------------------------------- MQTT

    private class Collector : MqttListener {
        val messages = LinkedBlockingQueue<Pair<String, ByteArray>>()

        @Volatile
        var disconnected = false

        @Volatile
        var cause: Throwable? = null

        override fun onMessage(topic: String, payload: ByteArray) {
            messages.add(topic to payload)
        }

        override fun onDisconnected(cause: Throwable?) {
            this.cause = cause
            disconnected = true
        }
    }

    private fun mqtt(listener: MqttListener, keepAlive: Int = 30, context: SSLContext = pinnedContext()): MqttClient =
        MqttClient(address(), context, listener, config.mqttPort, keepAlive).also { closeables.add(it) }

    @Test
    fun mqttMessagesTravelThroughTheBroker() {
        val received = Collector()
        val receiver = mqtt(received)
        receiver.connect("it-receiver-$tls", "bblp", config.accessCode)
        receiver.subscribe(reportTopic)
        val sender = mqtt(Collector())
        sender.connect("it-sender-$tls", "bblp", config.accessCode)

        val small = """{"print":{"command":"push_status","mc_percent":1}}""".toByteArray()
        assertTrue("the broker must acknowledge a QoS 1 message", sender.publish(reportTopic, small, qos = 1, ackTimeoutMs = 5_000))
        val first = received.messages.poll(5, TimeUnit.SECONDS)!!
        assertEquals(reportTopic, first.first)
        assertArrayEquals(small, first.second)

        // a large message: several length bytes in the header and many TLS records
        val large = ByteArray(300_000) { (it * 31).toByte() }
        assertTrue(sender.publish(reportTopic, large, qos = 0))
        assertArrayEquals(large, received.messages.poll(10, TimeUnit.SECONDS)!!.second)

        // messages of other topics do not arrive
        sender.publish(requestTopic, small, qos = 1, ackTimeoutMs = 5_000)
        assertNull(received.messages.poll(300, TimeUnit.MILLISECONDS))

        assertTrue(receiver.isConnected)
        receiver.close()
        assertTrue(received.disconnected)
        assertNull(received.cause)
        assertFalse(receiver.isConnected)
    }

    @Test
    fun mqttCloseReturnsOnceTheListenerKnowsTheEnd() {
        // The receiver thread notices a lost connection first and is still telling its listener
        // when close() is called: close() waits for it.
        val slow = object : MqttListener {
            @Volatile
            var told = false

            override fun onMessage(topic: String, payload: ByteArray) {}

            override fun onDisconnected(cause: Throwable?) {
                Thread.sleep(400)
                told = true
            }
        }
        val client = mqtt(slow)
        client.connect("it-slow-$tls", "bblp", config.accessCode)
        client.abortConnection()
        waitFor("the loss is noticed") { !client.isConnected }
        client.close()
        assertTrue(slow.told)
    }

    @Test
    fun mqttRefusesAWrongAccessCode() {
        try {
            mqtt(Collector()).connect("it-wrong-$tls", "bblp", "00000000")
            fail("the broker must refuse the login")
        } catch (e: MqttConnectException) {
            assertTrue("return code ${e.returnCode}", e.badCredentials)
        }
    }

    @Test
    fun mqttConnectionIsKeptAlive() {
        val listener = Collector()
        val client = mqtt(listener, keepAlive = 2)
        client.connect("it-keepalive-$tls", "bblp", config.accessCode)
        // a broker drops clients that stay silent for more than 1.5 keep-alive periods
        Thread.sleep(7_000)
        assertFalse("disconnected: ${listener.cause}", listener.disconnected)
        assertTrue(client.isConnected)
        assertTrue(client.publish(requestTopic, "{}".toByteArray(), qos = 1, ackTimeoutMs = 5_000))
    }

    @Test
    fun mqttNoticesALostConnection() {
        val listener = Collector()
        val client = mqtt(listener)
        client.connect("it-lost-$tls", "bblp", config.accessCode)
        client.abortConnection()
        waitFor("the loss is reported") { listener.disconnected }
        assertTrue(listener.cause != null)
        assertFalse(client.isConnected)
        assertFalse(runCatching { client.publish(requestTopic, "{}".toByteArray()) }.getOrDefault(false))
    }

    @Test
    fun mqttChecksThePrintersCertificate() {
        val authority = BblCa.parsePem(config.caPem.readText())

        // signed by a known authority and for the expected serial number
        val good = PrinterTrustManager(config.serial, null, authority)
        mqtt(Collector(), context = PrinterTls.context(good)).connect("it-cert-$tls", "bblp", config.accessCode)
        assertEquals(config.serial, PrinterTrustManager.commonName(good.lastCertificate!!))
        assertEquals(config.certSha256, PrinterTrustManager.sha256(good.lastCertificate!!))

        fun refused(trust: PrinterTrustManager, expected: TrustFailure) {
            try {
                mqtt(Collector(), context = PrinterTls.context(trust)).connect("it-cert2-$tls", "bblp", config.accessCode)
                fail("the connection must not be made ($expected)")
            } catch (e: SSLException) {
                assertEquals(expected, trust.lastFailure)
            }
        }
        refused(PrinterTrustManager("094OTHER00000002", null, authority), TrustFailure.SERIAL_MISMATCH)
        refused(PrinterTrustManager(config.serial, null), TrustFailure.UNKNOWN_ISSUER)
        val otherPin = PrinterTrustManager.sha256(BblCa.parsePem(config.otherCertPem.readText()).single())
        refused(PrinterTrustManager(config.serial, otherPin), TrustFailure.PIN_MISMATCH)
    }

    // ---------------------------------------------------------------- FTPS

    private fun ftps(): FtpsClient = FtpsClient(address(), pinnedContext(), config.ftpPort).also { closeables.add(it) }

    @Test
    fun ftpsUploadsOverAResumedTlsSession() {
        val data = ByteArray(5 * 1024 * 1024 + 123).also { Random(42).nextBytes(it) }
        val name = "it_upload_$tls.gcode.3mf"
        val target = File(config.ftpRoot, name)
        target.delete()

        val client = ftps()
        client.connect("bblp", config.accessCode)
        assertNull(client.size("/$name"))

        val progress = ArrayList<Long>()
        client.upload("/$name", ByteArrayInputStream(data), data.size.toLong(), progress = { progress.add(it) })
        // the server is configured to refuse data connections that do not resume the session
        assertTrue("the data connection must resume the TLS session of the control connection", client.lastDataSessionReused)
        assertEquals(data.size.toLong(), progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b > a })
        assertEquals(data.size.toLong(), client.size("/$name"))
        assertTrue(client.listNames("/").toString(), client.listNames("/").any { it.endsWith(name) })
        assertArrayEquals(digest(data), digest(target.readBytes()))

        // replace it by other content, as the app does when a job is sent again
        val second = "second version".toByteArray()
        assertTrue(client.delete("/$name"))
        client.upload("/$name", ByteArrayInputStream(second), second.size.toLong())
        assertArrayEquals(second, target.readBytes())

        assertTrue(client.delete("/$name"))
        assertNull(client.size("/$name"))
        assertFalse(client.delete("/$name"))
        assertFalse(target.exists())
    }

    @Test
    fun ftpsRefusesAWrongAccessCode() {
        try {
            ftps().connect("bblp", "00000000")
            fail("the server must refuse the login")
        } catch (e: FtpException) {
            assertEquals(530, e.code)
        }
    }

    @Test
    fun ftpsUploadCanBeCancelled() {
        val name = "it_cancel_$tls.gcode.3mf"
        val client = ftps()
        client.connect("bblp", config.accessCode)
        val endless = object : InputStream() {
            override fun read(): Int = 0

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                java.util.Arrays.fill(b, off, off + len, 7)
                return len
            }
        }
        var polls = 0
        try {
            client.upload("/$name", endless, 1L shl 40, cancelled = { ++polls > 40 })
            fail("the upload must end with a cancellation")
        } catch (e: TransferCancelledException) {
            // expected
        }
        // the partial file is gone
        assertNull(client.size("/$name"))
        assertFalse(File(config.ftpRoot, name).exists())
        client.close()
        // and the next upload (on a new connection, as the app does it) works
        val next = ftps()
        next.connect("bblp", config.accessCode)
        val small = "ok".toByteArray()
        next.upload("/$name", ByteArrayInputStream(small), small.size.toLong())
        assertEquals(2L, next.size("/$name"))
        assertTrue(next.delete("/$name"))
    }

    @Test
    fun ftpsNoticesAFileThatChangesWhileSending() {
        val name = "it_short_$tls.gcode.3mf"
        val client = ftps()
        client.connect("bblp", config.accessCode)
        try {
            client.upload("/$name", ByteArrayInputStream(ByteArray(1000)), 2000)
            fail("a wrong length must be reported")
        } catch (e: java.io.IOException) {
            // expected
        }
        client.delete("/$name")
    }

    /** Keeps the SHA-256 and the length of what is written to it instead of the bytes. */
    private class Digesting : OutputStream() {
        private val sha = MessageDigest.getInstance("SHA-256")
        var length = 0L
            private set

        override fun write(b: Int) {
            sha.update(b.toByte())
            length++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            sha.update(b, off, len)
            length += len
        }

        fun digest(): ByteArray = sha.digest()
    }

    @Test
    fun ftpsDownloadsOverAResumedTlsSession() {
        val data = ByteArray(3 * 1024 * 1024 + 17).also { Random(43).nextBytes(it) }
        val name = unique("download") + ".gcode.3mf"
        serverFile(name, data)

        val client = ftps()
        client.connect("bblp", config.accessCode)
        val received = ByteArrayOutputStream()
        val progress = ArrayList<Long>()
        assertEquals(data.size.toLong(), client.download("/$name", received, progress = { progress.add(it) }))
        // the server is configured to refuse data connections that do not resume the session
        assertTrue("the data connection must resume the TLS session of the control connection", client.lastDataSessionReused)
        assertArrayEquals(digest(data), digest(received.toByteArray()))
        assertEquals(data.size.toLong(), progress.last())
        assertTrue(progress.size > 1 && progress.zipWithNext().all { (a, b) -> b > a })

        // the connection can be used again; this time the size is known beforehand
        val again = Digesting()
        assertEquals(data.size.toLong(), client.download("/$name", again, expectedSize = data.size.toLong()))
        assertArrayEquals(digest(data), again.digest())

        // a file without content
        val empty = unique("empty") + ".3mf"
        serverFile(empty, ByteArray(0))
        val nothing = ByteArrayOutputStream()
        assertEquals(0L, client.download("/$empty", nothing))
        assertEquals(0, nothing.size())

        // a file that is not there
        try {
            client.download("/missing_$name", nothing)
            fail("a missing file must be reported")
        } catch (e: FtpException) {
            assertEquals(550, e.code)
        }
        assertEquals(0, nothing.size())
        // after that answer the connection still transfers files (looking for a print file relies on it)
        val afterwards = Digesting()
        assertEquals(data.size.toLong(), client.download("/$name", afterwards))
        assertArrayEquals(digest(data), afterwards.digest())

        // another number of bytes than announced: the file is not taken as complete
        try {
            client.download("/$name", Digesting(), expectedSize = data.size + 1L)
            fail("a wrong length must be reported")
        } catch (e: FtpException) {
            fail("the server has no objection here: $e")
        } catch (e: TransferCancelledException) {
            fail("nobody cancelled: $e")
        } catch (e: java.io.IOException) {
            assertTrue(e.message, e.message!!.startsWith("Incomplete download"))
        }
        assertEquals(data.size.toLong(), client.size("/$name"))
    }

    @Test
    fun ftpsDownloadCanBeCancelled() {
        // more than the buffers between the server and this test can hold
        val data = ByteArray(24 * 1024 * 1024).also { Random(44).nextBytes(it) }
        val name = unique("cancel_download") + ".gcode.3mf"
        serverFile(name, data)

        val client = ftps()
        client.connect("bblp", config.accessCode)
        val received = Digesting()
        var polls = 0
        try {
            client.download("/$name", received, cancelled = { ++polls > 5 })
            fail("the download must end with a cancellation")
        } catch (e: TransferCancelledException) {
            // expected
        }
        assertTrue("${received.length} bytes", received.length >= 1 && received.length < data.size)
        client.close()

        // and the next download (on a new connection, as the app does it) gets all of it
        val next = ftps()
        next.connect("bblp", config.accessCode)
        val complete = Digesting()
        assertEquals(data.size.toLong(), next.download("/$name", complete))
        assertEquals(data.size.toLong(), complete.length)
        assertArrayEquals(digest(data), complete.digest())
    }

    @Test
    fun ftpsDownloadThatFailsOnThisSideLeavesTheConnectionUsable() {
        // more than the buffers between the server and this test can hold
        val data = ByteArray(24 * 1024 * 1024).also { Random(47).nextBytes(it) }
        val name = unique("local_failure") + ".gcode.3mf"
        serverFile(name, data)
        val client = ftps()
        client.connect("bblp", config.accessCode)

        // a callback that throws: its exception comes through as it is
        val started = System.nanoTime()
        try {
            client.download("/$name", Digesting(), progress = { if (it > 100_000) throw IllegalStateException("stop here") })
            fail("the exception of the callback must come through")
        } catch (e: IllegalStateException) {
            assertEquals("stop here", e.message)
        }
        // and the server's answer to the broken transfer has been read: the next command gets its own
        assertEquals(data.size.toLong(), client.size("/$name"))
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $millis ms", millis < 10_000)

        // the storage of this device is full: not an error of the printer
        val full = object : OutputStream() {
            var written = 0L

            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (written + len > 300_000) throw java.io.IOException("No space left on device")
                written += len
            }
        }
        try {
            client.download("/$name", full)
            fail("the error of the target must come through")
        } catch (e: FtpException) {
            fail("not an error of the printer: $e")
        } catch (e: java.io.IOException) {
            assertEquals("No space left on device", e.message)
        }
        assertEquals(data.size.toLong(), client.size("/$name"))

        // the next download (on a new connection, as the app does it) gets all of it
        val next = ftps()
        next.connect("bblp", config.accessCode)
        val complete = Digesting()
        assertEquals(data.size.toLong(), next.download("/$name", complete))
        assertArrayEquals(digest(data), complete.digest())
    }

    @Test
    fun ftpsUploadThatFailsOnThisSideLeavesTheConnectionUsable() {
        val data = ByteArray(8 * 1024 * 1024).also { Random(49).nextBytes(it) }
        val name = unique("upload_failure") + ".gcode.3mf"
        val stored = File(config.ftpRoot, name)
        serverFiles.add(stored) // in case it stays

        // a callback that throws: its exception comes through as it is
        val client = ftps()
        client.connect("bblp", config.accessCode)
        val started = System.nanoTime()
        try {
            client.upload("/$name", ByteArrayInputStream(data), data.size.toLong(), progress = { if (it > 1_000_000) throw IllegalStateException("stop here") })
            fail("the exception of the callback must come through")
        } catch (e: IllegalStateException) {
            assertEquals("stop here", e.message)
        }
        // the server's answer has been read, and the part of the file is gone
        assertNull(client.size("/$name"))
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $millis ms", millis < 10_000)
        assertFalse(stored.exists())

        // the file to send cannot be read any further: that error, not one of the printer
        val broken = object : InputStream() {
            var given = 0L

            override fun read(): Int = throw UnsupportedOperationException()

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (given > 500_000) throw java.io.IOException("the file is gone")
                given += len
                return len
            }
        }
        val next = ftps()
        next.connect("bblp", config.accessCode)
        try {
            next.upload("/$name", broken, data.size.toLong())
            fail("the error of the source must come through")
        } catch (e: FtpException) {
            fail("not an error of the printer: $e")
        } catch (e: java.io.IOException) {
            assertEquals("the file is gone", e.message)
        }
        assertNull(next.size("/$name"))
        assertFalse(stored.exists())
    }

    @Test
    fun ftpsListsWhenFilesWereChanged() {
        val mine = unique("times")
        val recent = serverFile("$mine.recent.3mf", ByteArray(3))
        val old = serverFile("$mine.old.3mf", ByteArray(4))
        serverDirectory(File(config.ftpRoot, "${mine}_dir"))
        val minute = 60_000L
        val now = System.currentTimeMillis()
        val anHourAgo = now - 60 * minute
        assertTrue(recent.setLastModified(anHourAgo))
        // 17 June 2025, 12:00 UTC: more than half a year ago, so listed with its year and without the time
        assertTrue(old.setLastModified(1_750_161_600_000L))

        val client = ftps()
        client.connect("bblp", config.accessCode)
        val times = client.modificationTimes("/").filterKeys { it.startsWith(mine) }
        assertEquals(
            mapOf("$mine.recent.3mf" to anHourAgo - anHourAgo % minute, "$mine.old.3mf" to 1_750_118_400_000L),
            times,
        )
        assertEquals(emptyMap<String, Long>(), client.modificationTimes("/${mine}_dir"))
    }

    @Test
    fun ftpsListsDirectoriesWithSizes() {
        // other tests use the same directory at the same time, so only these entries are looked at
        val mine = unique("list")
        val first = "$mine.gcode.3mf"
        val spaced = "$mine with spaces.3mf"
        val directory = "${mine}_dir"
        val emptyDirectory = "${mine}_emptydir"
        serverFile(first, ByteArray(1234))
        serverFile(spaced, ByteArray(0))
        serverFile("$directory/inside.txt", "hello".toByteArray())
        serverDirectory(File(config.ftpRoot, emptyDirectory))

        val client = ftps()
        client.connect("bblp", config.accessCode)
        val root = client.list("/")
        assertTrue("the data connection must resume the TLS session of the control connection", client.lastDataSessionReused)
        assertEquals(
            root.toString(),
            setOf(RemoteFile(first, 1234L, false), RemoteFile(spaced, 0L, false), RemoteFile(directory, null, true), RemoteFile(emptyDirectory, null, true)),
            root.filter { it.name.startsWith(mine) }.toSet(),
        )
        assertTrue(root.toString(), root.none { it.name == "." || it.name == ".." })
        // the plain listing names the same entries
        assertEquals(
            setOf(first, spaced, directory, emptyDirectory),
            client.listNames("/").map { it.substringAfterLast('/') }.filter { it.startsWith(mine) }.toSet(),
        )

        assertEquals(listOf(RemoteFile("inside.txt", 5L, false)), client.list("/$directory"))
        assertEquals(emptyList<RemoteFile>(), client.list("/$emptyDirectory"))

        // where a file is, asked without opening a data connection
        assertEquals(
            Pair("/$directory/inside.txt", 5L),
            client.firstExisting(listOf("/missing_$first", "/$directory", "/$directory/inside.txt", "/$first")),
        )
        assertEquals(Pair("/$spaced", 0L), client.firstExisting(listOf("/$spaced")))
        assertNull(client.firstExisting(listOf("/missing_$first", "/$directory/none")))
        assertNull(client.firstExisting(emptyList()))
    }

    // ---------------------------------------------------------------- session with a simulated printer

    /** Plays the printer's part on the broker: answers status requests and commands. */
    private inner class FakePrinter : Closeable, MqttListener {
        val requests = CopyOnWriteArrayList<JsonObject>()

        /** The same requests as they came, character by character. */
        val rawRequests = CopyOnWriteArrayList<String>()

        @Volatile
        var developerMode = true

        /** An H2C, which has a hotend rack, instead of an H2D. */
        @Volatile
        var rack = false

        /** What the printer answers to a nozzle mapping request: "print" objects, given the request's. */
        @Volatile
        var nozzleMappingAnswers: (JsonObject) -> List<JsonObject> = { emptyList() }

        @Volatile
        var gcodeState = "IDLE"

        @Volatile
        var jobId = ""

        @Volatile
        var jobName = ""
        private val client = MqttClient(address(), pinnedContext(), this, config.mqttPort)

        fun start() {
            client.connect("it-printer-${System.nanoTime()}", "bblp", config.accessCode)
            client.subscribe(requestTopic)
        }

        private fun send(message: JsonObject) {
            client.publish(reportTopic, message.toString().toByteArray(Charsets.UTF_8))
        }

        /** Sends an answer of the printer, given its "print" object. */
        fun sendPrint(print: JsonObject) = send(buildJsonObject { put("print", print) })

        /** Sends a report that names only what changed. */
        fun sendChanges(changes: JsonObject) = send(buildJsonObject { put("print", mergeJson(TestData.parse("""{"command":"push_status"}"""), changes)) })

        fun sendStatus(full: Boolean) {
            val changes = buildJsonObject {
                put("command", "push_status")
                put("gcode_state", gcodeState)
                put("subtask_id", jobId)
                put("subtask_name", jobName)
                // bit 29: commands must be signed; bit 60: hotend rack
                put(
                    "fun",
                    when {
                        rack -> if (developerMode) "14023FF18FFF9CB7" else "14023FF1AFFF9CB7"
                        else -> if (developerMode) "18FFF9CFF" else "1AFFF9CFF"
                    },
                )
            }
            val print = if (full) mergeJson(if (rack) TestData.h2cPrint() else TestData.h2dPrint(), changes) else changes
            send(buildJsonObject { put("print", print) })
        }

        private fun reply(command: String, sequenceId: String, result: String, reason: String, errorCode: Long?) = buildJsonObject {
            put(
                "print",
                buildJsonObject {
                    put("command", command)
                    put("sequence_id", sequenceId)
                    put("result", result)
                    put("reason", reason)
                    if (errorCode != null) put("err_code", errorCode)
                },
            )
        }

        override fun onMessage(topic: String, payload: ByteArray) {
            val text = String(payload, Charsets.UTF_8)
            rawRequests.add(text)
            val root = TestData.parse(text)
            requests.add(root)
            if (root.obj("pushing")?.str("command") == "pushall") sendStatus(full = true)
            if (root.obj("info")?.str("command") == "get_version") {
                send(if (rack) buildJsonObject { put("info", TestData.h2cVersion()) } else TestData.json("h2d_version.json"))
            }
            val print = root.obj("print") ?: return
            val command = print.str("command") ?: return
            val sequenceId = print.str("sequence_id").orEmpty()
            if (!developerMode) {
                send(reply(command, sequenceId, "failed", "mqtt message verify failed", 0x05024007L))
                return
            }
            when (command) {
                "project_file" -> {
                    jobId = print.str("subtask_id").orEmpty()
                    jobName = print.str("subtask_name").orEmpty()
                    gcodeState = "PREPARE"
                }
                "pause" -> gcodeState = "PAUSE"
                "resume" -> gcodeState = "RUNNING"
                "stop" -> gcodeState = "FAILED"
                NozzleMapping.COMMAND -> {
                    for (answer in nozzleMappingAnswers(print)) send(buildJsonObject { put("print", answer) })
                    return
                }
                else -> return
            }
            send(reply(command, sequenceId, "success", "", null))
            sendStatus(full = false)
        }

        override fun onDisconnected(cause: Throwable?) {}

        override fun close() = client.close()
    }

    private class Recorder : SessionListener {
        val links = CopyOnWriteArrayList<LinkState>()
        val replies = CopyOnWriteArrayList<CommandReply>()

        override fun onLinkState(state: LinkState) {
            links.add(state)
        }

        override fun onReply(reply: CommandReply) {
            replies.add(reply)
        }
    }

    private fun endpoint(
        accessCode: String = config.accessCode,
        pin: String? = config.certSha256,
        mqttPort: Int = config.mqttPort,
        ip: String = config.host,
    ) = PrinterEndpoint(ip, config.serial, accessCode, pin, mqttPort, config.ftpPort)

    private fun session(endpoint: PrinterEndpoint, recorder: Recorder = Recorder()): PrinterSession =
        PrinterSession(endpoint).also {
            closeables.add(it)
            it.addListener(recorder)
            it.start()
        }

    private fun printer(developerMode: Boolean = true): FakePrinter = FakePrinter().also {
        it.developerMode = developerMode
        closeables.add(it)
        it.start()
    }

    private fun startCommand(sequenceId: String, fileName: String, jobId: String) = PrintJob.startCommand(
        sequenceId = sequenceId,
        fileName = fileName,
        plateIndex = 1,
        filamentCount = 2,
        sources = mapOf(0 to FilamentSource(1, 0)),
        options = PrintOptions(),
        dualNozzle = true,
        jobId = jobId,
    )

    @Test
    fun sessionFollowsThePrinterSendsAFileAndStartsIt() {
        val printer = printer()
        val recorder = Recorder()
        val session = session(endpoint(), recorder)
        waitFor("the printer's status") { session.status.gcodeState == "IDLE" && session.status.productName.isNotEmpty() }
        assertEquals(LinkState.Online, session.linkState)
        assertEquals("Bambu Lab H2D", session.status.productName)
        assertEquals("01.02.00.00", session.status.firmware)
        assertEquals(true, session.status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, session.status.storage)
        assertTrue(session.status.isReadyForJob)
        assertTrue(session.status.isDualNozzle)

        // send the print file
        val data = ByteArray(700_000).also { Random(7).nextBytes(it) }
        val file = File.createTempFile("slicy-it", ".gcode.3mf").apply { writeBytes(data) }
        val remote = PrintJob.remoteFileName("Integrations Test $tls.3mf")
        var sentBytes = 0L
        try {
            session.upload(
                file,
                remote,
                progress = { sent, total ->
                    sentBytes = sent
                    assertEquals(data.size.toLong(), total)
                },
                cancelled = { false },
            )
        } finally {
            file.delete()
        }
        assertEquals(data.size.toLong(), sentBytes)
        val stored = File(config.ftpRoot, remote)
        assertArrayEquals(digest(data), digest(stored.readBytes()))

        // start it
        val jobId = PrintJob.newJobId()
        val result = session.startPrint(jobId, timeoutMs = 15_000) { sequenceId -> startCommand(sequenceId, remote, jobId) }
        assertEquals(StartResult.Accepted, result)
        val command = printer.requests.mapNotNull { it.obj("print") }.single { it.str("command") == "project_file" }
        assertEquals("ftp://$remote", command.str("url"))
        assertEquals(jobId, command.str("subtask_id"))
        waitFor("the job in the status") { session.status.gcodeState == "PREPARE" && session.status.jobId == jobId }
        assertTrue(session.status.isPrinting)
        assertFalse(session.status.isReadyForJob)
        // what only the complete report contained is still there after partial updates
        assertEquals(2, session.status.amsUnits.size)
        assertEquals(2, session.status.nozzles.size)

        session.pausePrint()
        waitFor("pause") { session.status.gcodeState == "PAUSE" }
        session.resumePrint()
        waitFor("resume") { session.status.gcodeState == "RUNNING" }
        session.stopPrint()
        waitFor("stop") { session.status.gcodeState == "FAILED" }
        assertTrue(recorder.replies.any { it.command == "pause" && it.success })
        stored.delete()

        session.close()
        waitFor("closed") { session.linkState == LinkState.Closed }
    }

    @Test
    fun sessionReportsThatThePrinterIgnoresItsCommands() {
        printer(developerMode = false)
        val session = session(endpoint())
        waitFor("the printer's status") { session.status.gcodeState == "IDLE" }
        assertEquals(false, session.status.acceptsLanCommands)
        val jobId = PrintJob.newJobId()
        val result = session.startPrint(jobId, timeoutMs = 15_000) { sequenceId -> startCommand(sequenceId, "x.gcode.3mf", jobId) }
        assertEquals(StartResult.NotSigned, result)
    }

    @Test
    fun startWithoutAnyReactionEndsAfterTheWaitingTime() {
        val session = session(endpoint()) // nobody answers on the broker
        waitFor("online") { session.linkState == LinkState.Online }
        val result = session.startPrint("5", timeoutMs = 1_500) { sequenceId -> startCommand(sequenceId, "x.gcode.3mf", "5") }
        assertEquals(StartResult.NoAnswer, result)
    }

    @Test
    fun sessionReconnectsAfterALostConnection() {
        val printer = printer()
        val recorder = Recorder()
        val session = session(endpoint(), recorder)
        waitFor("the printer's status") { session.status.gcodeState == "IDLE" }
        val requestsBefore = printer.requests.count { it.obj("pushing") != null }

        session.simulateConnectionLoss()
        waitFor("the loss is reported") {
            recorder.links.any { it is LinkState.Offline && it.problem == LinkProblem.CONNECTION_LOST && it.retrying }
        }
        waitFor("connected again", 15_000) { recorder.links.last() == LinkState.Online }
        waitFor("the status is requested again") { printer.requests.count { it.obj("pushing") != null } > requestsBefore }
    }

    @Test
    fun sessionExplainsWhyItCannotConnect() {
        fun offline(endpoint: PrinterEndpoint): LinkState.Offline {
            val session = session(endpoint)
            waitFor("an offline state for $endpoint") { session.linkState is LinkState.Offline }
            val state = session.linkState as LinkState.Offline
            session.close()
            return state
        }

        val wrongCode = offline(endpoint(accessCode = "00000000"))
        assertEquals(LinkProblem.ACCESS_CODE, wrongCode.problem)
        assertFalse(wrongCode.retrying)

        // certificate of an unknown authority, not confirmed by the user yet
        val unknown = offline(endpoint(pin = null))
        assertEquals(LinkProblem.CERTIFICATE_UNKNOWN, unknown.problem)
        assertFalse(unknown.retrying)
        assertEquals(config.certSha256, unknown.certificate!!.sha256)
        assertEquals(config.serial, unknown.certificate!!.commonName)

        val changed = offline(endpoint(pin = "ab".repeat(32)))
        assertEquals(LinkProblem.CERTIFICATE_CHANGED, changed.problem)
        assertFalse(changed.retrying)

        val closedPort = offline(endpoint(mqttPort = 9)) // nothing listens there
        assertEquals(LinkProblem.UNREACHABLE, closedPort.problem)
        assertTrue(closedPort.retrying)

        // addresses outside the local network and host names are refused without any connection
        val internet = offline(endpoint(ip = "8.8.8.8"))
        assertEquals(LinkProblem.NOT_LOCAL, internet.problem)
        assertFalse(internet.retrying)
        assertEquals(LinkProblem.NOT_LOCAL, offline(endpoint(ip = "printer.example.com")).problem)
    }

    @Test
    fun sessionReadsFilesOfThePrinter() {
        val data = ByteArray(400_000).also { Random(45).nextBytes(it) }
        val name = unique("session") + ".gcode.3mf"
        serverFile(name, data)
        // the file server is used without the connection to the broker
        val session = PrinterSession(endpoint()).also { closeables.add(it) }

        assertTrue(RemoteFile(name, data.size.toLong(), false) in session.listFiles())

        val target = File(downloads(), "copy.3mf")
        val progress = ArrayList<Pair<Long, Long>>()
        session.download("/$name", target, progress = { received, total -> progress.add(Pair(received, total)) })
        assertArrayEquals(digest(data), digest(target.readBytes()))
        assertEquals(Pair(data.size.toLong(), data.size.toLong()), progress.last())
        assertTrue(progress.all { it.second == data.size.toLong() })

        // nothing stays behind when a download fails or is cancelled
        val missing = File(downloads(), "missing.3mf")
        try {
            session.download("/missing_$name", missing)
            fail("a missing file must be reported")
        } catch (e: FtpException) {
            assertEquals(550, e.code)
        }
        assertFalse(missing.exists())
        val aborted = File(downloads(), "aborted.3mf")
        try {
            session.download("/$name", aborted, cancelled = { true })
            fail("the download must end with a cancellation")
        } catch (e: TransferCancelledException) {
            // expected
        }
        assertFalse(aborted.exists())

        // a file that is already there stays as it was when a download fails or is cancelled
        val earlier = File(downloads(), "earlier.3mf").apply { writeText("old") }
        try {
            session.download("/missing_$name", earlier)
            fail("a missing file must be reported")
        } catch (e: FtpException) {
            assertEquals(550, e.code)
        }
        assertEquals("old", earlier.readText())
        try {
            session.download("/$name", earlier, cancelled = { true })
            fail("the download must end with a cancellation")
        } catch (e: TransferCancelledException) {
            // expected
        }
        assertEquals("old", earlier.readText())
        // and is replaced by a download that arrives
        session.download("/$name", earlier)
        assertArrayEquals(digest(data), digest(earlier.readBytes()))
        // no part of a file is left anywhere
        assertEquals(setOf("copy.3mf", "earlier.3mf"), downloads().list()!!.toSet())

        // the access code is checked by the file server, too
        val wrong = PrinterSession(endpoint(accessCode = "00000000")).also { closeables.add(it) }
        try {
            wrong.listFiles()
            fail("the server must refuse the login")
        } catch (e: FtpException) {
            assertEquals(530, e.code)
        }
        try {
            wrong.download("/$name", missing)
            fail("the server must refuse the login")
        } catch (e: FtpException) {
            assertEquals(530, e.code)
        }
        assertFalse(missing.exists())
    }

    @Test
    fun sessionFetchesThePrintFileOfTheJob() {
        val job = "It Fetch $tls " + java.lang.Long.toString(System.nanoTime(), 36)
        FakePrinter().also {
            it.jobName = job
            it.gcodeState = "RUNNING"
            closeables.add(it)
            it.start()
        }
        val session = session(endpoint())
        waitFor("the job in the status") { session.status.jobName == job && session.status.isPrinting }

        // the file is nowhere on the printer's storage
        val target = File(downloads(), "job.3mf")
        assertNull(session.fetchPrintFile(target))
        assertFalse(target.exists())

        // in the directory where printers keep jobs that were sent by other means, under the
        // name that a slicer gives the file
        val stored = PrintJob.remoteFileName(job)
        assertFalse(stored, ' ' in stored)
        val inCache = ByteArray(300_000).also { Random(46).nextBytes(it) }
        val cacheFile = serverFile("cache/$stored", inCache)
        val progress = ArrayList<Pair<Long, Long>>()
        assertEquals("/cache/$stored", session.fetchPrintFile(target, progress = { received, total -> progress.add(Pair(received, total)) }))
        assertArrayEquals(digest(inCache), digest(target.readBytes()))
        assertEquals(Pair(inCache.size.toLong(), inCache.size.toLong()), progress.last())

        // Another file of that name in the root, where senders upload to: the newer one is the
        // job's (the server lists the times to the minute).
        val hour = 3_600_000L
        val now = System.currentTimeMillis()
        val inRoot = "sent to the root".toByteArray()
        val rootFile = serverFile("$job.3mf", inRoot)
        assertTrue(rootFile.setLastModified(now - 2 * hour))
        assertTrue(cacheFile.setLastModified(now - hour))
        assertEquals("/cache/$stored", session.fetchPrintFile(target))
        assertArrayEquals(digest(inCache), digest(target.readBytes()))
        assertTrue(rootFile.setLastModified(now - hour / 2))
        assertEquals("/$job.3mf", session.fetchPrintFile(target))
        assertArrayEquals(inRoot, target.readBytes())

        // cancelled: the file fetched before stays as it was, and no part of a file is left
        assertTrue(cacheFile.setLastModified(now))
        try {
            session.fetchPrintFile(target, cancelled = { true })
            fail("the download must end with a cancellation")
        } catch (e: TransferCancelledException) {
            // expected
        }
        assertArrayEquals(inRoot, target.readBytes())
        assertEquals(listOf("job.3mf"), downloads().list()!!.toList())
    }

    @Test
    fun printFileOfAJobThisSessionStartedIsTheOneItSent() {
        printer()
        val session = session(endpoint())
        waitFor("the printer's status") { session.status.gcodeState == "IDLE" && session.status.productName.isNotEmpty() }

        // the file this session sends, and a newer file of the same name in "/cache" (another
        // job of that name, sent by other means)
        val remote = PrintJob.remoteFileName(unique("own") + ".3mf")
        val sent = ByteArray(200_000).also { Random(48).nextBytes(it) }
        val now = System.currentTimeMillis()
        assertTrue(serverFile(remote, sent).setLastModified(now - 3_600_000L))
        serverFile("cache/$remote", "another job of that name".toByteArray())

        val jobId = PrintJob.newJobId()
        assertEquals(StartResult.Accepted, session.startPrint(jobId, timeoutMs = 15_000) { sequenceId -> startCommand(sequenceId, remote, jobId) })
        waitFor("the job in the status") { session.status.jobId == jobId }
        val target = File(downloads(), "own.3mf")
        assertEquals("/$remote", session.fetchPrintFile(target))
        assertArrayEquals(digest(sent), digest(target.readBytes()))

        // A session that did not start the job only has the times to go by.
        val other = session(endpoint())
        waitFor("the job in the status of the other session") { other.status.jobId == jobId }
        assertEquals("/cache/$remote", other.fetchPrintFile(target))
    }

    @Test
    fun sessionStartsAPlateWithWhatThePrinterReportedAboutItself() {
        val printer = printer()
        val session = session(endpoint())
        waitFor("the printer's status") { session.status.gcodeState == "IDLE" && session.status.productName.isNotEmpty() }
        val can = session.capabilities
        assertEquals("O1D", can.model.code)
        assertEquals(2, can.nozzleCount)
        assertEquals(mapOf(0 to AmsUnit.KIND_AMS_2_PRO, 1 to AmsUnit.KIND_AMS_2_PRO), can.amsKinds)

        val jobId = PrintJob.newJobId()
        val result = session.startPrint(jobId, timeoutMs = 15_000) { sequenceId ->
            PrintJob.startCommand(
                sequenceId = sequenceId,
                fileName = "plates.gcode.3mf",
                filamentCount = 2,
                sources = mapOf(0 to FilamentSource(1, 2), 1 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0)),
                options = PrintOptions(),
                printer = can,
                jobId = jobId,
                plateIndex = 2,
            )
        }
        assertEquals(StartResult.Accepted, result)
        val command = printer.requests.mapNotNull { it.obj("print") }.single { it.str("command") == "project_file" && it.str("subtask_id") == jobId }
        assertEquals("Metadata/plate_2.gcode", command.str("param"))
        assertEquals("ftp://plates.gcode.3mf", command.str("url"))
        assertEquals("[6,-1]", command.arr("ams_mapping").toString())
        assertEquals("""[{"ams_id":1,"slot_id":2},{"ams_id":254,"slot_id":0}]""", command.arr("ams_mapping2").toString())
        assertEquals(2, command.int("nozzle_offset_cali"))
        assertEquals(true, command.bool("use_ams"))
        waitFor("the job in the status") { session.status.gcodeState == "PREPARE" && session.status.jobId == jobId }
    }

    // ---------------------------------------------------------------- nozzle mapping of a printer with a hotend rack

    private fun rackPrinter(): FakePrinter = FakePrinter().also {
        it.rack = true
        closeables.add(it)
        it.start()
    }

    /** An answer to a nozzle mapping request (its "print" object). */
    private fun nozzleMappingAnswer(
        sequenceId: String,
        result: String? = "success",
        mapping: List<Int>? = null,
        errno: Int? = null,
        reason: String? = null,
        version: Int = 0,
    ) = buildJsonObject {
        put("command", NozzleMapping.COMMAND)
        put("sequence_id", sequenceId)
        if (result != null) put("result", result)
        if (reason != null) put("reason", reason)
        if (errno != null) put("errno", errno)
        put("type", "auto")
        put("version", version)
        if (mapping != null) put("mapping", JsonArray(mapping.map { JsonPrimitive(it) }))
    }

    /** The nozzle mapping requests the printer got, character by character. */
    private fun mappingRequests(printer: FakePrinter): List<String> =
        printer.rawRequests.filter { TestData.parse(it).obj("print")?.str("command") == NozzleMapping.COMMAND }

    private fun sequenceIdOf(request: String): String = TestData.parse(request).obj("print")!!.str("sequence_id")!!

    private fun onlineWithStatus(session: PrinterSession, productName: String) =
        waitFor("the printer's status") { session.status.productName == productName && session.status.gcodeState == "IDLE" }

    @Test
    fun sessionAsksAPrinterWithAHotendRackForItsNozzleMapping() {
        val printer = rackPrinter()
        printer.nozzleMappingAnswers = { request -> listOf(nozzleMappingAnswer(request.str("sequence_id")!!, mapping = listOf(20, 17))) }
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2C")
        assertTrue(session.capabilities.needsNozzleMapping)

        val result = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertEquals(listOf(20, 17), (result as NozzleMappingResult.Mapped).mapping)
        // the request is the one Bambu Studio sends for this job to this printer
        val request = mappingRequests(printer).single()
        assertEquals(TestData.h2cRequestV0(result.answer.sequenceId), request)
        // a spool given for a filament that the plate does not use is not part of it: Bambu
        // Studio's filament mapping only holds the plate's filaments
        val extra = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources + (4 to FilamentSource(0, 3)), timeoutMs = 15_000)
        assertEquals(TestData.h2cRequestV0((extra as NozzleMappingResult.Mapped).answer.sequenceId), mappingRequests(printer).last())

        // the table goes into the start command
        val jobId = PrintJob.newJobId()
        val started = session.startPrint(jobId, timeoutMs = 15_000) { sequenceId ->
            PrintJob.startCommand(
                sequenceId, "rack.gcode.3mf", 2, TestData.h2cSources, PrintOptions(), session.capabilities, jobId,
                nozzleMapping = result.mapping,
            )
        }
        assertEquals(StartResult.Accepted, started)
        val command = printer.requests.mapNotNull { it.obj("print") }.single { it.str("command") == "project_file" && it.str("subtask_id") == jobId }
        assertEquals("[20,17]", command.arr("nozzle_mapping").toString())
        assertEquals("nozzle_mapping", command.keys.last())

        // a plate with a dynamic nozzle map is asked for with version 1
        printer.nozzleMappingAnswers = { request ->
            listOf(nozzleMappingAnswer(request.str("sequence_id")!!, mapping = listOf(-1, 20, 17), version = 1))
        }
        val byNozzle = session.requestNozzleMapping(TestData.h2cPlate.copy(supportDynamicNozzleMap = true), TestData.h2cSources, timeoutMs = 15_000)
        assertEquals(listOf(-1, 20, 17), (byNozzle as NozzleMappingResult.Mapped).mapping)
        assertEquals(1, byNozzle.answer.version)
        assertEquals(
            """{"print":{"command":"get_auto_nozzle_mapping","group_info":[{"dia":0.4,"ext":2,"id":1,"vol":"Standard"},""" +
                """{"dia":0.4,"ext":2,"id":2,"vol":"Standard"}],"sequence_id":"${byNozzle.answer.sequenceId}","version":1}}""",
            mappingRequests(printer).last(),
        )
        assertEquals(3, mappingRequests(printer).size)
    }

    @Test
    fun nozzleMappingWithoutAnAnswerEndsAfterTheWaitingTime() {
        val printer = rackPrinter() // does not answer the request
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2C")

        val started = System.nanoTime()
        val result = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 2_500, resendAfterMs = 1_000)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(NozzleMappingResult.NoAnswer, result)
        assertTrue("$elapsedMs ms", elapsedMs in 2_500..8_000)
        // asked again while waiting, each time with a new sequence id
        waitFor("the repeated request") { mappingRequests(printer).size >= 2 }
        val ids = mappingRequests(printer).map { sequenceIdOf(it) }
        assertTrue("$ids", ids.size in 2..3)
        assertEquals(ids.size, ids.toSet().size)
        for (request in mappingRequests(printer)) assertEquals(TestData.h2cRequestV0(sequenceIdOf(request)), request)

        // without repeating
        val before = mappingRequests(printer).size
        assertEquals(NozzleMappingResult.NoAnswer, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 1_200, resendAfterMs = 0))
        waitFor("the request") { mappingRequests(printer).size > before }
        Thread.sleep(300)
        assertEquals(before + 1, mappingRequests(printer).size)
    }

    @Test
    fun nozzleMappingAnswersToOtherRequestsAreIgnored() {
        val printer = rackPrinter()
        fun stale(id: String) = listOf(
            // an earlier request's answer
            nozzleMappingAnswer("${id.toLong() - 1}", mapping = listOf(99)),
            // the same number, but not as text
            JsonObject(nozzleMappingAnswer(id, mapping = listOf(98)) + ("sequence_id" to JsonPrimitive(id.toLong()))),
            // without a result it is not an answer yet
            nozzleMappingAnswer(id, result = null, mapping = listOf(97)),
        )
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            stale(id) + nozzleMappingAnswer(id, mapping = listOf(16, 17))
        }
        val recorder = Recorder()
        val session = session(endpoint(), recorder)
        onlineWithStatus(session, "Bambu Lab H2C")
        val result = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertEquals(listOf(16, 17), (result as NozzleMappingResult.Mapped).mapping)

        // nothing but such answers: no table
        printer.nozzleMappingAnswers = { request -> stale(request.str("sequence_id")!!) }
        val none = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 2_000, resendAfterMs = 0)
        assertEquals(NozzleMappingResult.NoAnswer, none)
        // although they came
        val id = sequenceIdOf(mappingRequests(printer).last())
        waitFor("the answers") {
            recorder.replies.count { it.command == NozzleMapping.COMMAND && it.sequenceId == id } == 2 &&
                recorder.replies.any { it.command == NozzleMapping.COMMAND && it.sequenceId == "${id.toLong() - 1}" }
        }
    }

    /** Runs [action] after [delayMs] on a thread of its own, as a printer that takes its time. */
    private fun later(delayMs: Long, action: () -> Unit) {
        Thread {
            Thread.sleep(delayMs)
            action()
        }.apply { isDaemon = true }.start()
    }

    @Test
    fun nozzleMappingAnswerThatCameBeforeTheRequestIsNotTaken() {
        // Answers go to every client of the printer, and other clients count their sequence ids
        // the same way. An answer that came before a request with its id was sent cannot be the
        // answer to it.
        val printer = rackPrinter()
        val recorder = Recorder()
        val session = session(endpoint(), recorder)
        onlineWithStatus(session, "Bambu Lab H2C")
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!.toLong()
            (1L..5L).map { nozzleMappingAnswer("${id + it}", mapping = listOf(99)) }
        }
        assertEquals(NozzleMappingResult.NoAnswer, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 1_500, resendAfterMs = 0))
        val first = sequenceIdOf(mappingRequests(printer).single()).toLong()
        waitFor("the answers") { recorder.replies.count { it.command == NozzleMapping.COMMAND } == 5 }

        printer.nozzleMappingAnswers = { emptyList() }
        assertEquals(NozzleMappingResult.NoAnswer, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 1_000, resendAfterMs = 0))
        // the second request had one of the ids answered before
        val second = sequenceIdOf(mappingRequests(printer).last()).toLong()
        assertTrue("$first, $second", second in first + 1..first + 5)
    }

    @Test
    fun nozzleMappingAnswersToEarlierRequestsOfTheSameCall() {
        val printer = rackPrinter()
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2C")
        val seen = CopyOnWriteArrayList<String>()

        // An error for the first request comes after the second request was sent, and the table
        // for the second request after a third: the table wins, as in Bambu Studio, which only
        // listens to its latest request.
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            seen.add(id)
            when (seen.size) {
                1 -> later(1_700) { printer.sendPrint(nozzleMappingAnswer(id, result = "fail", errno = 7)) }
                2 -> later(1_600) { printer.sendPrint(nozzleMappingAnswer(id, mapping = listOf(16, 17))) }
            }
            emptyList()
        }
        val mapped = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 10_000, resendAfterMs = 1_000)
        assertEquals(listOf(16, 17), (mapped as NozzleMappingResult.Mapped).mapping)
        assertEquals(seen[1], mapped.answer.sequenceId)
        assertTrue("$seen", seen.size >= 3)

        // without anything else, the error for an earlier request is the answer in the end
        seen.clear()
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            seen.add(id)
            if (seen.size == 1) later(1_500) { printer.sendPrint(nozzleMappingAnswer(id, result = "fail", errno = 7)) }
            emptyList()
        }
        val started = System.nanoTime()
        val failed = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 3_000, resendAfterMs = 1_000)
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 3_000)
        assertEquals(NozzleMappingErrno.RACK_MOVING, (failed as NozzleMappingResult.Failed).answer.errnoName)
        assertEquals(seen[0], failed.answer.sequenceId)

        // A table for an earlier request that asked something else is not taken: here the hotend
        // on the right extruder changed in between, so the next request describes other nozzles.
        seen.clear()
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            seen.add(id)
            when (seen.size) {
                1 -> {
                    printer.sendChanges(TestData.parse("""{"device":{"nozzle":{"tar_id":19}}}"""))
                    later(1_500) { printer.sendPrint(nozzleMappingAnswer(id, mapping = listOf(99))) }
                }
                2 -> later(1_600) { printer.sendPrint(nozzleMappingAnswer(id, mapping = listOf(16, 17))) }
            }
            emptyList()
        }
        val other = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 10_000, resendAfterMs = 1_000)
        assertEquals(listOf(16, 17), (other as NozzleMappingResult.Mapped).mapping)
        assertEquals(seen[1], other.answer.sequenceId)
        val requests = seen.map { id -> mappingRequests(printer).single { sequenceIdOf(it) == id } }
        assertEquals(TestData.h2cRequestV0(seen[0]), requests[0])
        for (index in 1 until seen.size) {
            assertEquals(TestData.h2cRequestV0(seen[index]).replace(""""pos":20,""", """"pos":19,"""), requests[index])
        }

        // The same for an answer without a table: for an earlier request that asked something
        // else it is not taken, and without anything else the call ends without an answer (not
        // with NoTable, after which the app may start the job). Hotend 19 is still on the right
        // extruder from above, so the first request names it; then hotend 20 comes back.
        seen.clear()
        val secondAsked = LinkedBlockingQueue<Long>()
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            seen.add(id)
            if (seen.size == 1) {
                printer.sendChanges(TestData.parse("""{"device":{"nozzle":{"tar_id":20}}}"""))
                later(1_500) { printer.sendPrint(nozzleMappingAnswer(id, mapping = emptyList())) }
            }
            if (seen.size == 2) secondAsked.add(System.nanoTime())
            emptyList()
        }
        val arrivals = CopyOnWriteArrayList<Pair<String, Long>>()
        session.addListener(
            object : SessionListener {
                override fun onReply(reply: CommandReply) {
                    if (reply.command == NozzleMapping.COMMAND) arrivals.add(reply.sequenceId to System.nanoTime())
                }
            },
        )
        val outdatedStarted = System.nanoTime()
        val outdated = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 3_000, resendAfterMs = 1_000)
        val outdatedEnded = System.nanoTime()
        assertEquals(NozzleMappingResult.NoAnswer, outdated)
        assertTrue((outdatedEnded - outdatedStarted) / 1_000_000 >= 3_000)
        assertTrue("$seen", seen.size >= 2)
        val outdatedRequests = seen.map { id -> mappingRequests(printer).single { sequenceIdOf(it) == id } }
        assertEquals(TestData.h2cRequestV0(seen[0]).replace(""""pos":20,""", """"pos":19,"""), outdatedRequests[0])
        for (index in 1 until seen.size) assertEquals(TestData.h2cRequestV0(seen[index]), outdatedRequests[index])
        // the answer did come while the call was waiting, after the second request had been sent
        val arrived = arrivals.single { it.first == seen[0] }.second
        assertTrue(arrived > secondAsked.peek()!! && arrived < outdatedEnded)

        // An answer without a table for an earlier request that asked the same ends the call
        // right away, as one for the latest request would.
        seen.clear()
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            seen.add(id)
            if (seen.size == 1) later(1_500) { printer.sendPrint(nozzleMappingAnswer(id, mapping = emptyList())) }
            emptyList()
        }
        val sameStarted = System.nanoTime()
        val same = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 10_000, resendAfterMs = 1_000)
        assertEquals(emptyList<Int>(), (same as NozzleMappingResult.NoTable).answer.mapping)
        assertEquals(seen[0], same.answer.sequenceId)
        assertTrue("$seen", seen.size >= 2)
        assertTrue((System.nanoTime() - sameStarted) / 1_000_000 < 8_000)
        for (id in seen) assertEquals(TestData.h2cRequestV0(id), mappingRequests(printer).single { sequenceIdOf(it) == id })
    }

    @Test
    fun nozzleMappingWaitsAsLongAsAskedAndEndsWithTheConnection() {
        val printer = rackPrinter()
        val recorder = Recorder()
        val session = session(endpoint(), recorder)
        onlineWithStatus(session, "Bambu Lab H2C")

        // no limit: the answer that takes its time is waited for
        printer.nozzleMappingAnswers = { request ->
            val id = request.str("sequence_id")!!
            later(700) { printer.sendPrint(nozzleMappingAnswer(id, mapping = listOf(16, 17))) }
            emptyList()
        }
        val unlimited = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = Long.MAX_VALUE, resendAfterMs = Long.MAX_VALUE)
        assertEquals(listOf(16, 17), (unlimited as NozzleMappingResult.Mapped).mapping)
        assertEquals(1, mappingRequests(printer).size)

        // asking again after a very long time means asking once
        printer.nozzleMappingAnswers = { emptyList() }
        val started = System.nanoTime()
        assertEquals(NozzleMappingResult.NoAnswer, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 1_000, resendAfterMs = Long.MAX_VALUE))
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 1_000)
        Thread.sleep(200)
        assertEquals(2, mappingRequests(printer).size)

        // the connection breaks while waiting: an answer could no longer come
        val outcome = LinkedBlockingQueue<NozzleMappingResult>()
        Thread { outcome.put(session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 60_000)) }
            .apply { isDaemon = true }.start()
        waitFor("the request") { mappingRequests(printer).size == 3 }
        val onlineBefore = recorder.links.count { it == LinkState.Online }
        val cut = System.nanoTime()
        session.simulateConnectionLoss()
        assertEquals(NozzleMappingResult.Disconnected, outcome.poll(10, TimeUnit.SECONDS))
        assertTrue((System.nanoTime() - cut) / 1_000_000 < 5_000)

        // once the connection is back, asking again works
        waitFor("online again", 30_000) { recorder.links.count { it == LinkState.Online } > onlineBefore }
        printer.nozzleMappingAnswers = { request -> listOf(nozzleMappingAnswer(request.str("sequence_id")!!, mapping = listOf(20, 17))) }
        val again = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertEquals(listOf(20, 17), (again as NozzleMappingResult.Mapped).mapping)
    }

    @Test
    fun nozzleMappingThatThePrinterCannotMake() {
        val printer = rackPrinter()
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2C")

        printer.nozzleMappingAnswers = { request -> listOf(nozzleMappingAnswer(request.str("sequence_id")!!, result = "fail", errno = 7)) }
        val moving = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertEquals(NozzleMappingErrno.RACK_MOVING, (moving as NozzleMappingResult.Failed).answer.errnoName)

        printer.nozzleMappingAnswers = { request -> listOf(nozzleMappingAnswer(request.str("sequence_id")!!, result = "failed", reason = "busy")) }
        val refused = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertEquals("busy", (refused as NozzleMappingResult.Failed).answer.reason)

        // An answer without an error but without a table is an error for Bambu Studio too, but one
        // after which it still sends the job (without a table): kept apart from the two above.
        printer.nozzleMappingAnswers = { request -> listOf(nozzleMappingAnswer(request.str("sequence_id")!!, mapping = emptyList())) }
        val empty = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertEquals(emptyList<Int>(), (empty as NozzleMappingResult.NoTable).answer.mapping)
        printer.nozzleMappingAnswers = { request -> listOf(nozzleMappingAnswer(request.str("sequence_id")!!)) }
        val none = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000)
        assertNull((none as NozzleMappingResult.NoTable).answer.mapping)
        assertEquals("success", none.answer.result)
        printer.nozzleMappingAnswers = { request ->
            listOf(JsonObject(nozzleMappingAnswer(request.str("sequence_id")!!) + ("mapping" to JsonNull)))
        }
        assertTrue(session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000) is NozzleMappingResult.NoTable)
    }

    @Test
    fun nozzleMappingOfAPrinterThatRefusesUnsignedCommands() {
        val printer = rackPrinter()
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2C")

        // the printer refuses it like any other command: "failed", "verify failed" and the error code
        printer.developerMode = false
        assertEquals(NozzleMappingResult.NotSigned, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000))
        assertEquals(1, mappingRequests(printer).size)

        // once its status says so, it is not asked at all
        printer.sendStatus(full = false)
        waitFor("the status") { session.status.acceptsLanCommands == false }
        assertEquals(NozzleMappingResult.NotSigned, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000))
        printer.developerMode = true
        printer.sendStatus(full = false)
        waitFor("the status") { session.status.acceptsLanCommands == true }
        Thread.sleep(300)
        assertEquals(1, mappingRequests(printer).size)

        // a refusal with nothing but the error code
        printer.nozzleMappingAnswers = { request ->
            listOf(
                buildJsonObject {
                    put("command", NozzleMapping.COMMAND)
                    put("sequence_id", request.str("sequence_id")!!)
                    put("result", "failed")
                    put("reason", "")
                    put("err_code", 0x05024007L)
                },
            )
        }
        assertEquals(NozzleMappingResult.NotSigned, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000))

        // a printer that drops the request and only raises "0500-0500-0001-0007" in its status:
        // the wait ends then, not after the waiting time
        printer.nozzleMappingAnswers = { _ ->
            printer.sendChanges(TestData.parse("""{"hms":[{"attr":83887360,"code":65543}]}"""))
            emptyList()
        }
        val started = System.nanoTime()
        assertEquals(NozzleMappingResult.NotSigned, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 30_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
        assertEquals(3, mappingRequests(printer).size)
    }

    @Test
    fun nozzleMappingCanBeCancelledAndNeedsItsData() {
        val printer = rackPrinter() // does not answer the request
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2C")

        val missing = NozzleSliceContext(emptyList(), emptyMap(), emptyList(), supportDynamicNozzleMap = false)
        assertEquals(
            NozzleMappingResult.NotSent(NozzleMappingResult.Problem.PLATE_DATA_MISSING),
            session.requestNozzleMapping(missing, TestData.h2cSources),
        )
        assertEquals(
            NozzleMappingResult.NotSent(NozzleMappingResult.Problem.PLATE_DATA_MISSING),
            session.requestNozzleMapping(missing.copy(supportDynamicNozzleMap = true), TestData.h2cSources),
        )
        assertEquals(
            NozzleMappingResult.NotSent(NozzleMappingResult.Problem.SOURCES_MISSING),
            session.requestNozzleMapping(TestData.h2cPlate, emptyMap()),
        )
        // a plate that only uses the fixed hotend on the left needs none
        val left = LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 0, groupId = 0)
        val leftOnly = NozzleSliceContext(listOf(left), mapOf(0 to listOf(left)), listOf(0), supportDynamicNozzleMap = false)
        assertEquals(NozzleMappingResult.NotNeeded, session.requestNozzleMapping(leftOnly, mapOf(0 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0))))

        val started = System.nanoTime()
        val cancelled = session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 15_000) {
            System.nanoTime() - started > 500_000_000
        }
        assertEquals(NozzleMappingResult.Cancelled, cancelled)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        waitFor("the request") { mappingRequests(printer).size == 1 }

        session.close()
        assertEquals(NozzleMappingResult.Disconnected, session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources, timeoutMs = 5_000))
    }

    @Test
    fun nozzleMappingBeforeThePrinterHasReported() {
        // nobody answers on the broker: what is known comes from the model
        val session = session(endpoint().copy(model = "O1C2"))
        waitFor("online") { session.linkState == LinkState.Online }
        assertTrue(session.capabilities.needsNozzleMapping)
        assertEquals(
            NozzleMappingResult.NotSent(NozzleMappingResult.Problem.PRINTER_STATUS_MISSING),
            session.requestNozzleMapping(TestData.h2cPlate, TestData.h2cSources),
        )
        // version 1 does not describe the printer
        assertEquals(
            NozzleMappingResult.NoAnswer,
            session.requestNozzleMapping(TestData.h2cPlate.copy(supportDynamicNozzleMap = true), TestData.h2cSources, timeoutMs = 1_000),
        )
    }

    @Test
    fun printerWithoutAHotendRackIsNotAskedForANozzleMapping() {
        val printer = printer()
        val session = session(endpoint())
        onlineWithStatus(session, "Bambu Lab H2D")
        assertFalse(session.capabilities.needsNozzleMapping)
        for (plate in listOf(TestData.h2cPlate, TestData.h2cPlate.copy(supportDynamicNozzleMap = true))) {
            assertEquals(NozzleMappingResult.NotNeeded, session.requestNozzleMapping(plate, TestData.h2cSources))
        }
        // a command sent afterwards arrives, the request never did
        session.pausePrint()
        waitFor("pause") { printer.gcodeState == "PAUSE" }
        assertTrue(mappingRequests(printer).isEmpty())
    }

    @Test
    fun certificateOfANewPrinterCanBeRead() {
        val (info, signedByBambu) = PrinterSession.probeCertificate(config.host, port = config.mqttPort)
        assertEquals(config.serial, info.commonName)
        assertEquals(config.certSha256, info.sha256)
        assertFalse(signedByBambu)
    }
}
