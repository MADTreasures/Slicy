package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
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
 * File transfers against a small FTPS server inside the test, for what the stand-in server of
 * the integration tests cannot show: a server that does not know SIZE, listings in other forms
 * and a transfer that ends early.
 */
class FileServerVariantsTest {
    /** Key and certificate of the server; the certificate is the one a user would have accepted. */
    private class Identity(val context: SSLContext, val fingerprint: String)

    companion object {
        private const val ACCESS_CODE = "12345678"

        // of a key store that only exists while the certificate is being made
        private const val STORE_PASSWORD = "changeit"

        private val identity: Identity? by lazy { createIdentity() }

        /** Makes a key and a certificate with the keytool of the JDK; null if there is no keytool. */
        private fun createIdentity(): Identity? {
            val keytool = File(System.getProperty("java.home"), "bin/keytool")
            if (!keytool.canExecute()) return null
            val directory = Files.createTempDirectory("slicy-fileserver").toFile()
            try {
                val store = File(directory, "server.p12")
                val process = ProcessBuilder(
                    keytool.path, "-genkeypair", "-alias", "printer", "-keyalg", "RSA", "-keysize", "2048",
                    "-dname", "CN=${TestData.SERIAL}", "-validity", "2", "-storetype", "PKCS12",
                    "-keystore", store.path, "-storepass", STORE_PASSWORD,
                ).redirectErrorStream(true).start()
                process.outputStream.close() // it must not wait for an answer to a question
                val output = process.inputStream.bufferedReader().readText()
                check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed: $output" }

                val keys = KeyStore.getInstance("PKCS12")
                store.inputStream().use { keys.load(it, STORE_PASSWORD.toCharArray()) }
                val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                managers.init(keys, STORE_PASSWORD.toCharArray())
                val context = SSLContext.getInstance("TLSv1.2")
                context.init(managers.keyManagers, null, null)
                return Identity(context, PrinterTrustManager.sha256(keys.getCertificate("printer") as X509Certificate))
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    /**
     * A file server with fixed content that keeps to what [FtpsClient] uses: implicit TLS,
     * passive mode and protected data connections.
     *
     * @param sizeAnswer what it answers to SIZE instead of the size, e.g. "500 Unknown command."
     * @param longListing the lines it sends for LIST
     * @param listings the lines it sends for LIST of these paths, instead of [longListing]
     * @param names the lines it sends for NLST
     * @param cutAfter number of bytes after which it drops a download, without the closing message of TLS
     * @param answerAfterCut what it says about such a download
     * @param quitDelayMs how long it waits after QUIT has come before it takes and answers it
     */
    private class FileServer(
        private val context: SSLContext,
        private val files: Map<String, ByteArray> = emptyMap(),
        private val sizeAnswer: String? = null,
        private val longListing: List<String> = emptyList(),
        private val listings: Map<String, List<String>> = emptyMap(),
        private val names: List<String> = emptyList(),
        private val cutAfter: Int? = null,
        private val answerAfterCut: String = "226 Transfer complete.",
        private val quitDelayMs: Long = 0,
    ) : Closeable {
        private val loopback = InetAddress.getLoopbackAddress()
        private val listener: ServerSocket = context.serverSocketFactory.createServerSocket(0, 8, loopback)
        private val open = CopyOnWriteArrayList<Closeable>()

        /** The command lines received so far, without the access code. */
        val commands = CopyOnWriteArrayList<String>()

        val port: Int get() = listener.localPort

        init {
            thread(isDaemon = true, name = "file server") {
                while (true) {
                    val socket = try {
                        listener.accept()
                    } catch (e: IOException) {
                        break
                    }
                    open.add(socket)
                    thread(isDaemon = true, name = "file server connection") {
                        runCatching { serve(socket) }
                        runCatching { socket.close() }
                    }
                }
            }
        }

        private fun serve(socket: Socket) {
            val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val output = socket.getOutputStream()
            val say = { line: String ->
                output.write("$line\r\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }
            var passive: ServerSocket? = null
            say("220 ready")
            while (true) {
                val line = input.readLine() ?: return
                val verb = line.substringBefore(' ').uppercase()
                val argument = line.substringAfter(' ', "")
                if (verb == "QUIT") Thread.sleep(quitDelayMs)
                commands.add(if (verb == "PASS") "PASS" else line)
                when (verb) {
                    "USER" -> say("331 Please specify the password.")
                    "PASS" -> say(if (argument == ACCESS_CODE) "230 Login successful." else "530 Login incorrect.")
                    "PBSZ", "PROT", "TYPE" -> say("200 OK")
                    "SIZE" -> say(sizeAnswer ?: files[argument]?.let { "213 ${it.size}" } ?: "550 Could not get file size.")
                    "PASV" -> {
                        passive?.close()
                        val data = ServerSocket(0, 1, loopback)
                        open.add(data)
                        passive = data
                        say("227 Entering Passive Mode (127,0,0,1,${data.localPort shr 8},${data.localPort and 0xFF}).")
                    }
                    "RETR", "LIST", "NLST" -> {
                        val data = passive
                        passive = null
                        val content = when (verb) {
                            "RETR" -> files[argument]
                            "LIST" -> lines(listings[argument] ?: longListing)
                            else -> lines(names)
                        }
                        when {
                            data == null -> say("425 Use PASV first.")
                            content == null -> {
                                data.close()
                                say("550 Failed to open file.")
                            }
                            else -> send(data, content, if (verb == "RETR") cutAfter else null, say)
                        }
                    }
                    "QUIT" -> {
                        say("221 Goodbye.")
                        return
                    }
                    else -> say("500 Unknown command.")
                }
            }
        }

        private fun lines(lines: List<String>): ByteArray = lines.joinToString("") { "$it\r\n" }.toByteArray(Charsets.UTF_8)

        private fun send(data: ServerSocket, content: ByteArray, cut: Int?, say: (String) -> Unit) {
            say("150 Opening BINARY mode data connection.")
            val plain = data.use { it.accept() }
            open.add(plain)
            val tls = context.socketFactory.createSocket(plain, loopback.hostAddress, plain.port, true) as SSLSocket
            tls.useClientMode = false
            tls.startHandshake()
            if (cut == null) {
                try {
                    tls.outputStream.write(content)
                    tls.close()
                } catch (e: IOException) {
                    // the client dropped the data connection; the control connection goes on
                    runCatching { plain.close() }
                    say("426 Failure writing network stream.")
                    return
                }
                say("226 Transfer complete.")
            } else {
                tls.outputStream.write(content, 0, cut)
                tls.outputStream.flush()
                // The connection just ends: to the receiver that looks like the end of the file.
                plain.close()
                say(answerAfterCut)
            }
        }

        override fun close() {
            runCatching { listener.close() }
            for (closeable in open) runCatching { closeable.close() }
        }
    }

    private val closeables = ArrayList<Closeable>()
    private var downloadDirectory: File? = null

    @Before
    fun setUp() {
        Assume.assumeTrue("needs the keytool of the JDK to make a certificate for the server", identity != null)
        LanGuard.allowLoopback = true
    }

    @After
    fun tearDown() {
        for (closeable in closeables.reversed()) runCatching { closeable.close() }
        downloadDirectory?.deleteRecursively()
        LanGuard.allowLoopback = false
    }

    private fun server(
        files: Map<String, ByteArray> = emptyMap(),
        sizeAnswer: String? = null,
        longListing: List<String> = emptyList(),
        listings: Map<String, List<String>> = emptyMap(),
        names: List<String> = emptyList(),
        cutAfter: Int? = null,
        answerAfterCut: String = "226 Transfer complete.",
        quitDelayMs: Long = 0,
    ) = FileServer(identity!!.context, files, sizeAnswer, longListing, listings, names, cutAfter, answerAfterCut, quitDelayMs).also { closeables.add(it) }

    private fun client(server: FileServer): FtpsClient {
        val trust = PrinterTrustManager(TestData.SERIAL, identity!!.fingerprint)
        val client = FtpsClient(LanGuard.resolve("127.0.0.1"), PrinterTls.context(trust), server.port)
        closeables.add(client)
        client.connect("bblp", ACCESS_CODE)
        return client
    }

    /** A session that knows the job [jobName]; it only ever talks to the file server. */
    private fun session(server: FileServer, jobName: String = "", jobId: String = ""): PrinterSession {
        val endpoint = PrinterEndpoint(
            ip = "127.0.0.1",
            serial = TestData.SERIAL,
            accessCode = ACCESS_CODE,
            pinnedCertificate = identity!!.fingerprint,
            ftpPort = server.port,
        )
        val session = PrinterSession(endpoint)
        if (jobName.isNotEmpty()) {
            session.handleMessage(
                TestData.parse(
                    """{"print":{"command":"push_status","gcode_state":"RUNNING","subtask_name":"$jobName","subtask_id":"$jobId",
                        "gcode_file":"Metadata/plate_1.gcode"}}""",
                ),
            )
        }
        return session
    }

    private fun downloads(): File =
        downloadDirectory ?: Files.createTempDirectory("slicy-fileserver").toFile().also { downloadDirectory = it }

    private fun FileServer.requests(vararg verbs: String): List<String> = commands.filter { it.substringBefore(' ') in verbs }

    @Test
    fun printFileIsFetchedFromAServerThatDoesNotKnowSizes() {
        val content = ByteArray(300_000).also { Random(7).nextBytes(it) }
        val server = server(files = mapOf("/cache/Benchy plate.gcode.3mf" to content), sizeAnswer = "500 Unknown command.")

        // such a server cannot be asked where a file is
        try {
            client(server).firstExisting(listOf("/a.3mf", "/b.3mf"))
            fail("the server cannot tell")
        } catch (e: FtpException) {
            assertEquals(502, e.code)
        }
        assertEquals(listOf("SIZE /a.3mf"), server.requests("SIZE"))

        // So the session asks for the files themselves. Without the times of the files, "/cache"
        // comes first: a job of the same name that was sent by other means lies there, while
        // the root can still hold the file of an older job of that name.
        server.commands.clear()
        val target = File(downloads(), "job.3mf")
        val progress = ArrayList<Pair<Long, Long>>()
        val found = session(server, "Benchy plate").fetchPrintFile(target, progress = { received, total -> progress.add(Pair(received, total)) })
        assertEquals("/cache/Benchy plate.gcode.3mf", found)
        assertArrayEquals(content, target.readBytes())
        assertEquals(listOf("RETR /cache/Benchy plate.gcode.3mf"), server.requests("RETR"))
        // the size was not known beforehand
        assertEquals(Pair(content.size.toLong(), -1L), progress.last())

        // a job whose file is nowhere: every place is tried, nothing is left behind
        server.commands.clear()
        val none = File(downloads(), "none.3mf")
        assertNull(session(server, "Other").fetchPrintFile(none))
        assertFalse(none.exists())
        val places = PrintJob.printFileCandidates("Other", "Metadata/plate_1.gcode")
        assertEquals(10, places.size)
        val inCacheFirst = places.filter { it.startsWith("/cache/") } + places.filter { !it.startsWith("/cache/") }
        assertEquals(inCacheFirst.map { "RETR $it" }, server.requests("RETR"))
        // a file of that name that was fetched before stays as it was
        val earlier = File(downloads(), "earlier.3mf").apply { writeText("old") }
        assertNull(session(server, "Other").fetchPrintFile(earlier))
        assertEquals("old", earlier.readText())
        assertEquals(setOf("job.3mf", "earlier.3mf"), downloads().list()!!.toSet())

        // without a job there is nothing to ask for
        server.commands.clear()
        assertNull(session(server).fetchPrintFile(none))
        assertEquals(emptyList<String>(), server.commands.toList())
    }

    @Test
    fun closeReturnsOnceTheServerHasTakenTheEndOfTheSession() {
        // The server takes its time with QUIT. close() waits for its goodbye (up to 3 s), so
        // nothing of a session arrives at the server after close() has returned (which made
        // printFileIsFetchedFromAServerThatDoesNotKnowSizes see a late QUIT now and then).
        val server = server(quitDelayMs = 500)
        val client = client(server)
        val started = System.nanoTime()
        client.close()
        val took = (System.nanoTime() - started) / 1_000_000
        assertEquals("QUIT", server.commands.last())
        assertTrue("$took ms", took in 400..2_900)
        // a second close does nothing
        client.close()
        assertEquals(1, server.commands.count { it == "QUIT" })
    }

    @Test
    fun transferThatEndsEarlyIsNotTakenForTheFile() {
        val content = ByteArray(200_000).also { Random(8).nextBytes(it) }
        val target = File(downloads(), "part.3mf")

        // The server announces the size, drops the connection after a part of it and still calls that complete.
        val careless = server(files = mapOf("/part.3mf" to content), cutAfter = 70_000)
        try {
            session(careless).download("/part.3mf", target)
            fail("a part of a file must not be accepted")
        } catch (e: FtpException) {
            fail("the server had no objection: $e")
        } catch (e: TransferCancelledException) {
            fail("nobody cancelled: $e")
        } catch (e: IOException) {
            assertEquals("Incomplete download: 70000 of 200000 bytes arrived", e.message)
        }
        assertFalse(target.exists())
        assertEquals(listOf("RETR /part.3mf"), careless.requests("RETR"))

        // A server that does not tell sizes but reports the broken transfer.
        val honest = server(
            files = mapOf("/part.3mf" to content),
            sizeAnswer = "502 Command not implemented.",
            cutAfter = 70_000,
            answerAfterCut = "426 Failure writing network stream.",
        )
        try {
            session(honest).download("/part.3mf", target)
            fail("a part of a file must not be accepted")
        } catch (e: FtpException) {
            assertEquals(426, e.code)
        }
        assertFalse(target.exists())

        // the same file from a server that sends all of it
        val complete = server(files = mapOf("/part.3mf" to content))
        val seen = ArrayList<Pair<Long, Long>>()
        session(complete).download("/part.3mf", target, progress = { received, total -> seen.add(Pair(received, total)) })
        assertArrayEquals(content, target.readBytes())
        assertEquals(Pair(200_000L, 200_000L), seen.last())
    }

    @Test
    fun listingInAnotherFormStillGivesTheNames() {
        val server = server(
            longListing = listOf(
                "12-16-26  10:10AM              1234 cube.gcode.3mf",
                "12-16-26  10:11AM       <DIR>          cache",
            ),
            names = listOf("/cube.gcode.3mf", "/cache/", "/bell\u0007.3mf", "/", "."),
        )
        val client = client(server)
        assertEquals(listOf(RemoteFile("cube.gcode.3mf", null, false), RemoteFile("cache", null, true)), client.list("/"))
        assertEquals(listOf("LIST /", "NLST /"), server.requests("LIST", "NLST"))
        // the session hands the same entries on
        assertEquals(listOf(RemoteFile("cube.gcode.3mf", null, false), RemoteFile("cache", null, true)), session(server).listFiles())
    }

    @Test
    fun listingWithAHeadLineAndAnEmptyOne() {
        val full = server(
            longListing = listOf(
                "total 12",
                "-rw-r--r--   1 root     root         1234 Jan  1  2025 cube.gcode.3mf",
                "drwxr-xr-x   2 root     root         4096 Jan  1 00:00 cache",
                "lrwxrwxrwx   1 root     root            9 Jan  1 00:00 latest -> cache/a.3mf",
            ),
            names = listOf("never asked for"),
        )
        val client = client(full)
        assertEquals(
            listOf(RemoteFile("cube.gcode.3mf", 1234L, false), RemoteFile("cache", null, true), RemoteFile("latest", null, false)),
            client.list("/"),
        )
        assertTrue("the data connection resumes the TLS session of the control connection", client.lastDataSessionReused)
        assertEquals(listOf("LIST /"), full.requests("LIST", "NLST"))

        // nothing but the head line: an empty directory, no reason to ask again in another way
        val empty = server(longListing = listOf("total 0"), names = listOf("never asked for"))
        assertEquals(emptyList<RemoteFile>(), client(empty).list("/model"))
        assertEquals(listOf("LIST /model"), empty.requests("LIST", "NLST"))
    }

    /** A line of a listing in the form of "ls -l". */
    private fun entry(name: String, size: Int, date: String) = "-rw-r--r--    1 0        0       %10d %s %s".format(size, date, name)

    @Test
    fun theNewestFileThatFitsTheJobIsFetched() {
        val older = "an older job of the same name".toByteArray()
        val newer = "the job that runs now".toByteArray()

        // the same name in the root and in "/cache": the times in the listings decide
        fun fetch(rootDate: String, cacheDate: String): Pair<String?, String> {
            val server = server(
                files = mapOf("/cube.gcode.3mf" to "in the root".toByteArray(), "/cache/cube.gcode.3mf" to "in the cache".toByteArray()),
                listings = mapOf(
                    "/" to listOf("total 8", entry("cube.gcode.3mf", 11, rootDate), "drwxr-xr-x    2 0        0            4096 Jan 01  2025 cache"),
                    "/cache/" to listOf(entry("cube.gcode.3mf", 12, cacheDate)),
                ),
            )
            val target = File(downloads(), "cube.3mf")
            return Pair(session(server, "cube").fetchPrintFile(target), target.readText())
        }
        assertEquals(Pair("/cache/cube.gcode.3mf", "in the cache"), fetch("Jun 17  2025", "Jun 18  2025"))
        assertEquals(Pair("/cube.gcode.3mf", "in the root"), fetch("Jun 19  2025", "Jun 18  2025"))
        assertEquals(Pair("/cube.gcode.3mf", "in the root"), fetch("Jan 02  2026", "Dec 31  2025"))
        // recent files are listed to the minute, without the year
        val now = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC)
        val format = java.time.format.DateTimeFormatter.ofPattern("MMM dd HH:mm", java.util.Locale.US)
        fun ago(minutes: Long) = now.minusMinutes(minutes).format(format)
        assertEquals(Pair("/cube.gcode.3mf", "in the root"), fetch(ago(5), ago(65)))
        assertEquals(Pair("/cache/cube.gcode.3mf", "in the cache"), fetch(ago(65), ago(5)))
        assertEquals(Pair("/cache/cube.gcode.3mf", "in the cache"), fetch("Jun 17  2025", ago(5)))
        // the same time: "/cache", as without times
        assertEquals(Pair("/cache/cube.gcode.3mf", "in the cache"), fetch(ago(5), ago(5)))

        // Without times "/cache" wins: the root is where an older job of that name can have
        // been uploaded, by this app among others.
        val undated = server(
            files = mapOf("/cube.gcode.3mf" to older, "/cache/cube.gcode.3mf" to newer),
            longListing = listOf("12-16-26  10:10AM              1234 cube.gcode.3mf"),
        )
        val target = File(downloads(), "undated.3mf")
        assertEquals("/cache/cube.gcode.3mf", session(undated, "cube").fetchPrintFile(target))
        assertArrayEquals(newer, target.readBytes())
        // and the same if one of the two has no time
        val halfDated = server(
            files = mapOf("/cube.gcode.3mf" to older, "/cache/cube.gcode.3mf" to newer),
            listings = mapOf("/" to listOf(entry("cube.gcode.3mf", older.size, "Jun 19  2025")), "/cache/" to listOf("cube.gcode.3mf")),
        )
        assertEquals("/cache/cube.gcode.3mf", session(halfDated, "cube").fetchPrintFile(target))
        // a single file is taken without looking at any listing
        val single = server(files = mapOf("/cube.gcode.3mf" to older), longListing = listOf("never asked for"))
        assertEquals("/cube.gcode.3mf", session(single, "cube").fetchPrintFile(target))
        assertEquals(emptyList<String>(), single.requests("LIST", "NLST"))
    }

    @Test
    fun fileOfAJobThisSessionStartedWins() {
        val sent = "the file this session sent".toByteArray()
        val other = "a newer file of the same name".toByteArray()
        val files = mapOf("/cube.gcode.3mf" to sent, "/cache/cube.gcode.3mf" to other)
        val listings = mapOf(
            "/" to listOf(entry("cube.gcode.3mf", sent.size, "Jun 17  2025")),
            "/cache/" to listOf(entry("cube.gcode.3mf", other.size, "Jun 18  2025")),
        )
        val server = server(files = files, listings = listings)
        val session = session(server)
        // not connected to a printer: the start command goes nowhere, but the session knows the job's file
        val start = session.startPrint("4711", timeoutMs = 1) { sequenceId ->
            PrintJob.startCommand(sequenceId, "cube.gcode.3mf", 1, mapOf(0 to FilamentSource(0, 0)), PrintOptions(), session.capabilities, "4711")
        }
        assertEquals(StartResult.Disconnected, start)
        session.handleMessage(TestData.parse("""{"print":{"command":"push_status","gcode_state":"RUNNING","subtask_name":"cube","subtask_id":"4711"}}"""))
        val target = File(downloads(), "cube.3mf")
        assertEquals("/cube.gcode.3mf", session.fetchPrintFile(target))
        assertArrayEquals(sent, target.readBytes())
        // without asking for the listings
        assertEquals(emptyList<String>(), server.requests("LIST", "NLST"))

        // another job number: the newer file
        session.handleMessage(TestData.parse("""{"print":{"command":"push_status","subtask_id":"4712"}}"""))
        assertEquals("/cache/cube.gcode.3mf", session.fetchPrintFile(target))
        assertArrayEquals(other, target.readBytes())

        // a server without SIZE: the file of the session is asked for first
        val blind = server(files = files, sizeAnswer = "502 Command not implemented.")
        val again = session(blind)
        again.startPrint("4711", timeoutMs = 1) { sequenceId ->
            PrintJob.startCommand(sequenceId, "cube.gcode.3mf", 1, mapOf(0 to FilamentSource(0, 0)), PrintOptions(), again.capabilities, "4711")
        }
        again.handleMessage(TestData.parse("""{"print":{"command":"push_status","gcode_state":"RUNNING","subtask_name":"cube","subtask_id":"4711"}}"""))
        assertEquals("/cube.gcode.3mf", again.fetchPrintFile(target))
        assertEquals(listOf("RETR /cube.gcode.3mf"), blind.requests("RETR"))
    }

    @Test
    fun overlongListingsAreRefusedAndTheConnectionStaysUsable() {
        // a listing in a form that is not understood, so the names are asked for, and far too many of them
        val names = List(200_000) { "/print_file_number_$it.3mf" }
        val server = server(
            files = mapOf("/cube.gcode.3mf" to ByteArray(10)),
            longListing = listOf("12-16-26  10:10AM              1234 cube.gcode.3mf"),
            names = names,
        )
        assertTrue(names.sumOf { it.length + 2 } > 4 * 1024 * 1024)
        val client = client(server)
        try {
            client.list("/")
            fail("such a listing must not be read into memory")
        } catch (e: FtpException) {
            fail("the server did not refuse anything: $e")
        } catch (e: IOException) {
            assertEquals("Directory listing too long", e.message)
        }
        try {
            client.listNames("/")
            fail("such a listing must not be read into memory")
        } catch (e: FtpException) {
            fail("the server did not refuse anything: $e")
        } catch (e: IOException) {
            assertEquals("Directory listing too long", e.message)
        }
        // the answers to the broken transfers have been read: the next command gets its own
        assertEquals(10L, client.size("/cube.gcode.3mf"))
    }

    @Test
    fun exceptionOfACallbackDoesNotLeaveTheTransferOpen() {
        val content = ByteArray(2_000_000).also { Random(9).nextBytes(it) }
        val server = server(files = mapOf("/big.3mf" to content))
        val client = client(server)
        val started = System.nanoTime()
        try {
            client.download("/big.3mf", java.io.ByteArrayOutputStream(), progress = { if (it > 100_000) throw IllegalStateException("stop here") })
            fail("the exception of the callback must come through")
        } catch (e: IllegalStateException) {
            assertEquals("stop here", e.message)
        }
        assertEquals(content.size.toLong(), client.size("/big.3mf"))
        try {
            client.download("/big.3mf", java.io.ByteArrayOutputStream(), cancelled = { throw IllegalArgumentException("asked too often") })
            fail("the exception of the callback must come through")
        } catch (e: IllegalArgumentException) {
            assertEquals("asked too often", e.message)
        }
        assertEquals(content.size.toLong(), client.size("/big.3mf"))
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $millis ms", millis < 10_000)
    }

    @Test
    fun fullStorageOnThisSideIsNotAnErrorOfThePrinter() {
        // more than the buffers between the server and this test can hold, so that the server
        // notices the broken transfer and objects to it
        val content = ByteArray(32 * 1024 * 1024).also { Random(10).nextBytes(it) }
        val server = server(files = mapOf("/big.3mf" to content))
        val client = client(server)
        val full = object : java.io.OutputStream() {
            var written = 0L

            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                if (written + len > 300_000) throw IOException("No space left on device")
                written += len
            }
        }
        try {
            client.download("/big.3mf", full)
            fail("the error of the target must come through")
        } catch (e: FtpException) {
            fail("not an error of the printer: $e")
        } catch (e: IOException) {
            assertEquals("No space left on device", e.message)
        }
        // the server's answer to the broken transfer has been read
        assertEquals(content.size.toLong(), client.size("/big.3mf"))
    }
}
