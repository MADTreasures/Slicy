package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How to reach a printer in the local network. */
data class PrinterEndpoint(
    val ip: String,
    val serial: String,
    /** The "access code" shown on the printer's screen (LAN mode). */
    val accessCode: String,
    /** Fingerprint of a certificate the user accepted for this printer, or null (see [PrinterTrustManager]). */
    val pinnedCertificate: String? = null,
    /** The printers use fixed ports; only tests against local stand-in servers change them. */
    val mqttPort: Int = 8883,
    val ftpPort: Int = 990,
    /** Model code if known, e.g. from the discovery ([DiscoveredPrinter.model]); "" otherwise. */
    val model: String = "",
)

enum class LinkProblem {
    /** No connection could be made (printer off, wrong address, other network). */
    UNREACHABLE,

    /** The printer refused the access code. */
    ACCESS_CODE,

    /** The printer's certificate is not signed by Bambu Lab; the user can accept it explicitly. */
    CERTIFICATE_UNKNOWN,

    /** The certificate differs from the one the user accepted. */
    CERTIFICATE_CHANGED,

    /** The device at this address is a printer with another serial number. */
    SERIAL_MISMATCH,

    /** The address is not an address of the local network. */
    NOT_LOCAL,

    /** An established connection broke. It is being re-established. */
    CONNECTION_LOST,
    OTHER,
}

data class CertificateInfo(val sha256: String, val commonName: String, val issuer: String, val validUntilMillis: Long) {
    companion object {
        fun of(certificate: X509Certificate) = CertificateInfo(
            sha256 = PrinterTrustManager.sha256(certificate),
            commonName = PrinterTrustManager.commonName(certificate),
            issuer = certificate.issuerX500Principal.name,
            validUntilMillis = certificate.notAfter.time,
        )
    }
}

sealed class LinkState {
    object Connecting : LinkState()

    object Online : LinkState()

    /**
     * @param retrying true if the session keeps trying on its own; false if the problem needs the
     *        user (wrong access code, certificate question) and [PrinterSession.retryNow] afterwards
     */
    data class Offline(val problem: LinkProblem, val detail: String, val certificate: CertificateInfo?, val retrying: Boolean) :
        LinkState()

    object Closed : LinkState()
}

/** An answer of the printer to a command (not a status report). */
data class CommandReply(val command: String, val sequenceId: String, val result: String, val reason: String, val errorCode: Long?) {
    val success: Boolean get() = result.equals("success", ignoreCase = true)

    /** The printer rejects commands that are not signed by Bambu Lab's software: Developer Mode is off. */
    val notSigned: Boolean get() = reason.contains("verify failed", ignoreCase = true) || errorCode == 0x05024007L
}

interface SessionListener {
    fun onLinkState(state: LinkState) {}

    fun onStatus(status: PrinterStatus) {}

    fun onReply(reply: CommandReply) {}
}

sealed class StartResult {
    /** The printer has taken the job. */
    object Accepted : StartResult()

    /** The printer answered with an error. */
    data class Refused(val reason: String, val errorCode: Long?) : StartResult()

    /** The printer ignores commands of this app: "Developer Mode" is not enabled. */
    object NotSigned : StartResult()

    /** No reaction within the waiting time. */
    object NoAnswer : StartResult()

    /** The connection to the printer was lost before it reacted. */
    object Disconnected : StartResult()
}

/**
 * A connection to one printer: keeps the MQTT link alive, tracks the printer's status and
 * sends commands. All network traffic stays in the local network (see [LanGuard]).
 */
class PrinterSession(val endpoint: PrinterEndpoint) : Closeable {
    private val listeners = CopyOnWriteArrayList<SessionListener>()
    private val lock = Object()
    private val sequence = AtomicInteger(40_000 + SecureRandom().nextInt(10_000))
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    private var client: MqttClient? = null

    @Volatile
    private var closed = false
    private var thread: Thread? = null
    private var wakeUp = false
    private var printState: JsonObject = JsonObject(emptyMap())
    private var versionInfo: JsonObject? = null
    private var lastMessageNanos = 0L
    private var lastPushAllNanos = 0L

    @Volatile
    var linkState: LinkState = LinkState.Connecting
        private set

    @Volatile
    var status: PrinterStatus = PrinterStatus()
        private set

    // What is known about the model before the printer names it: the code given by the caller if
    // it is a known one, else what the serial number tells, else the caller's code as it is.
    private val modelHint: String = PrinterModels.resolve(endpoint.model, endpoint.serial).code

    /**
     * What this printer can do: taken from its reports, and from its model as long as it has
     * not reported anything.
     */
    val capabilities: PrinterCapabilities
        get() {
            val now = status
            return if (now.statusFormat != StatusFormat.UNKNOWN) now.capabilities else PrinterCapabilities.of(PrinterModels.byCode(modelHint))
        }

    private val requestTopic get() = "device/${endpoint.serial}/request"
    private val reportTopic get() = "device/${endpoint.serial}/report"

    fun addListener(listener: SessionListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: SessionListener) {
        listeners.remove(listener)
    }

    /** Starts connecting in the background. */
    fun start() {
        synchronized(lock) {
            if (thread != null || closed) return
            thread = Thread({ run() }, "slicy-printer-session").apply {
                isDaemon = true
                start()
            }
        }
    }

    /** Tries to connect again right away (after the user fixed a problem, or to skip the waiting time). */
    fun retryNow() {
        synchronized(lock) {
            wakeUp = true
            lock.notifyAll()
        }
    }

    private fun setLinkState(state: LinkState) {
        linkState = state
        for (listener in listeners) runCatching { listener.onLinkState(state) }
    }

    private fun run() {
        var delayMs = 2_000L
        while (!closed) {
            setLinkState(LinkState.Connecting)
            var retrying = true
            try {
                val address = try {
                    LanGuard.resolve(endpoint.ip)
                } catch (e: LanGuard.NotLocalException) {
                    throw LinkException(LinkProblem.NOT_LOCAL, e.message.orEmpty())
                }
                val trust = PrinterTrustManager(endpoint.serial, endpoint.pinnedCertificate)
                val mqtt = MqttClient(address, PrinterTls.context(trust), mqttListener, endpoint.mqttPort)
                try {
                    mqtt.connect(newClientId(), "bblp", endpoint.accessCode)
                } catch (e: Exception) {
                    throw classify(e, trust)
                }
                client = mqtt
                try {
                    mqtt.subscribe(reportTopic)
                    synchronized(lock) { lastMessageNanos = System.nanoTime() }
                    setLinkState(LinkState.Online)
                    delayMs = 2_000L
                    sendCommand("info", "get_version", qos = 1)
                    requestFullStatus(force = true)
                    watch(mqtt)
                } finally {
                    client = null
                    mqtt.close()
                }
                if (closed) break
                setLinkState(LinkState.Offline(LinkProblem.CONNECTION_LOST, "", null, retrying = true))
            } catch (e: LinkException) {
                retrying = e.problem == LinkProblem.UNREACHABLE || e.problem == LinkProblem.OTHER ||
                    e.problem == LinkProblem.CONNECTION_LOST
                if (closed) break
                setLinkState(LinkState.Offline(e.problem, e.message.orEmpty(), e.certificate, retrying))
            } catch (e: Exception) {
                if (closed) break
                setLinkState(LinkState.Offline(LinkProblem.OTHER, e.message ?: e.javaClass.simpleName, null, retrying = true))
            }
            // wait before the next attempt; problems that need the user wait until retryNow()
            synchronized(lock) {
                val deadline = System.nanoTime() + delayMs * 1_000_000
                while (!closed && !wakeUp) {
                    if (retrying) {
                        val remaining = (deadline - System.nanoTime()) / 1_000_000
                        if (remaining <= 0) break
                        lock.wait(remaining)
                    } else {
                        lock.wait()
                    }
                }
                wakeUp = false
            }
            delayMs = minOf(delayMs * 2, 30_000L)
        }
        setLinkState(LinkState.Closed)
    }

    /** Stays here while the connection is up. Asks for a full status when the printer went quiet. */
    private fun watch(mqtt: MqttClient) {
        while (!closed && mqtt.isConnected) {
            val quietFor: Long
            synchronized(lock) {
                lock.wait(5_000)
                quietFor = (System.nanoTime() - lastMessageNanos) / 1_000_000
            }
            if (!closed && mqtt.isConnected && quietFor > 30_000) requestFullStatus(force = false)
        }
    }

    private class LinkException(val problem: LinkProblem, message: String, val certificate: CertificateInfo? = null) : Exception(message)

    private fun classify(e: Exception, trust: PrinterTrustManager): LinkException {
        val failure = trust.lastFailure
        if (failure != null && (e is SSLException || e is java.security.cert.CertificateException)) {
            val info = trust.lastCertificate?.let { CertificateInfo.of(it) }
            val problem = when (failure) {
                TrustFailure.SERIAL_MISMATCH -> LinkProblem.SERIAL_MISMATCH
                TrustFailure.PIN_MISMATCH -> LinkProblem.CERTIFICATE_CHANGED
                TrustFailure.UNKNOWN_ISSUER, TrustFailure.EXPIRED -> LinkProblem.CERTIFICATE_UNKNOWN
            }
            return LinkException(problem, info?.commonName.orEmpty(), info)
        }
        return when (e) {
            is LinkException -> e
            is MqttConnectException ->
                if (e.badCredentials) LinkException(LinkProblem.ACCESS_CODE, "") else LinkException(LinkProblem.OTHER, e.message.orEmpty())
            is LanGuard.NotLocalException -> LinkException(LinkProblem.NOT_LOCAL, e.message.orEmpty())
            is ConnectException, is NoRouteToHostException, is SocketTimeoutException ->
                LinkException(LinkProblem.UNREACHABLE, e.message.orEmpty())
            is IOException -> LinkException(LinkProblem.UNREACHABLE, e.message ?: e.javaClass.simpleName)
            else -> LinkException(LinkProblem.OTHER, e.message ?: e.javaClass.simpleName)
        }
    }

    private val mqttListener = object : MqttListener {
        override fun onMessage(topic: String, payload: ByteArray) {
            val root = try {
                json.parseToJsonElement(String(payload, Charsets.UTF_8)) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: return
            handleMessage(root)
        }

        override fun onDisconnected(cause: Throwable?) {
            synchronized(lock) { lock.notifyAll() }
        }
    }

    internal fun handleMessage(root: JsonObject) {
        var newStatus: PrinterStatus? = null
        var reply: CommandReply? = null
        synchronized(lock) {
            lastMessageNanos = System.nanoTime()
            val print = root.obj("print")
            val info = root.obj("info")
            if (print != null) {
                val command = print.str("command")
                if (command == null || command == "push_status") {
                    // Some printers only report what changed, so every report is merged
                    // into what is already known.
                    printState = mergeReport(printState, print)
                    newStatus = StatusParser.parse(printState, versionInfo, modelHint)
                } else {
                    reply = toReply(print, command)
                }
            } else if (info != null) {
                if (info.str("command") == "get_version" && info.arr("module") != null) {
                    versionInfo = info
                    newStatus = StatusParser.parse(printState, versionInfo, modelHint)
                }
            } else {
                for ((_, value) in root) {
                    val group = value as? JsonObject ?: continue
                    val command = group.str("command") ?: continue
                    if (group.str("result") != null) reply = toReply(group, command)
                }
            }
            if (newStatus != null) status = newStatus!!
            lock.notifyAll()
        }
        newStatus?.let { s -> for (listener in listeners) runCatching { listener.onStatus(s) } }
        reply?.let { r ->
            synchronized(lock) {
                replies.add(r)
                if (replies.size > 32) replies.removeAt(0)
                lock.notifyAll()
            }
            for (listener in listeners) runCatching { listener.onReply(r) }
        }
    }

    private val replies = ArrayList<CommandReply>()

    // The files of the last jobs this session started (job number to path), for [fetchPrintFile].
    private val startedJobs = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 16
    }

    private fun toReply(group: JsonObject, command: String) = CommandReply(
        command = command,
        sequenceId = group.str("sequence_id").orEmpty(),
        result = group.str("result").orEmpty(),
        reason = group.str("reason").orEmpty(),
        errorCode = group.long("err_code"),
    )

    private fun newClientId(): String {
        val bytes = ByteArray(6)
        SecureRandom().nextBytes(bytes)
        return "slicy-" + bytes.joinToString("") { "%02x".format(it) }
    }

    private fun nextSequenceId(): String = sequence.incrementAndGet().toString()

    /**
     * Publishes a command object.
     * @return false if there is no connection or the printer's broker did not acknowledge it
     */
    fun publish(command: JsonObject, qos: Int = 1): Boolean {
        val mqtt = client ?: return false
        return try {
            mqtt.publish(requestTopic, command.toString().toByteArray(Charsets.UTF_8), qos, if (qos == 1) 8_000 else 0)
        } catch (e: IOException) {
            false
        }
    }

    private fun sendCommand(group: String, command: String, qos: Int, extra: Map<String, String> = emptyMap()): String {
        val id = nextSequenceId()
        val message = buildJsonObject {
            put(
                group,
                buildJsonObject {
                    put("sequence_id", id)
                    put("command", command)
                    for ((key, value) in extra) put(key, value)
                },
            )
        }
        publish(message, qos)
        return id
    }

    /** Asks the printer for a complete status report (it normally only sends changes). */
    fun requestFullStatus(force: Boolean = false) {
        synchronized(lock) {
            val now = System.nanoTime()
            // The printers do not like being asked often.
            if (!force && now - lastPushAllNanos < 5_000_000_000L) return
            lastPushAllNanos = now
        }
        val message = buildJsonObject {
            put(
                "pushing",
                buildJsonObject {
                    put("sequence_id", nextSequenceId())
                    put("command", "pushall")
                    put("version", 1)
                    put("push_target", 1)
                },
            )
        }
        publish(message, qos = 0)
    }

    fun pausePrint(): String = sendCommand("print", "pause", qos = 1, extra = mapOf("param" to ""))

    fun resumePrint(): String = sendCommand("print", "resume", qos = 1, extra = mapOf("param" to ""))

    fun stopPrint(): String = sendCommand("print", "stop", qos = 1, extra = mapOf("param" to ""))

    /**
     * Uploads a print file to the printer's storage (external storage: USB stick / SD card).
     * Blocks until the printer has confirmed the file.
     *
     * @throws FtpException e.g. 530 wrong access code, 553/550/552 storage missing, full or read-only
     * @throws TransferCancelledException if [cancelled] returned true
     */
    fun upload(file: File, remoteName: String, progress: (sent: Long, total: Long) -> Unit, cancelled: () -> Boolean) {
        val total = file.length()
        val path = PrintJob.uploadPath(remoteName, capabilities.model)
        withFileServer { ftp ->
            ftp.delete(path) // an existing file of the same name cannot always be overwritten
            file.inputStream().use { input ->
                ftp.upload(path, input, total, progress = { sent -> progress(sent, total) }, cancelled = cancelled)
            }
        }
    }

    private fun <T> withFileServer(block: (FtpsClient) -> T): T {
        val address = LanGuard.resolve(endpoint.ip)
        val trust = PrinterTrustManager(endpoint.serial, endpoint.pinnedCertificate)
        return FtpsClient(address, PrinterTls.context(trust), endpoint.ftpPort).use { ftp ->
            ftp.connect("bblp", endpoint.accessCode)
            block(ftp)
        }
    }

    /**
     * Downloads a file from the printer's storage into [target]. Blocks until it is complete.
     * The file arrives next to [target] and only replaces it once all of it is there: after a
     * failure or a cancellation an existing [target] is left as it was, and nothing else stays
     * behind.
     *
     * @param progress called with the bytes received and the size of the file (-1 if unknown)
     * @throws FtpException e.g. 530 wrong access code, 550 no such file
     * @throws TransferCancelledException if [cancelled] returned true
     */
    fun download(
        remotePath: String,
        target: File,
        progress: (received: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ) {
        withFileServer { ftp -> downloadTo(ftp, remotePath, target, ftp.size(remotePath), progress, cancelled) }
    }

    private fun downloadTo(
        ftp: FtpsClient,
        remotePath: String,
        target: File,
        size: Long?,
        progress: (received: Long, total: Long) -> Unit,
        cancelled: () -> Boolean,
    ) {
        val directory = target.absoluteFile.parentFile ?: throw IOException("No directory for $target")
        val part = File.createTempFile(target.name.take(60) + ".download-", ".part", directory)
        var complete = false
        try {
            part.outputStream().use { output ->
                ftp.download(remotePath, output, progress = { received -> progress(received, size ?: -1) }, cancelled = cancelled, expectedSize = size)
            }
            replace(part, target)
            complete = true
        } finally {
            if (!complete) part.delete()
        }
    }

    /** Puts [file] in the place of [target], in one step where the file system can do that. */
    private fun replace(file: File, target: File) {
        try {
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** The files and directories in a directory of the printer's storage. */
    fun listFiles(directory: String = "/"): List<RemoteFile> = withFileServer { ftp -> ftp.list(directory) }

    /**
     * Fetches the print file (.3mf) of the job that the printer is working on or has finished
     * last. The printer does not report where that file is, so the likely places are looked at
     * (see [PrintJob.printFileCandidates]). Where several files fit the job's names, the file
     * that this session uploaded for the job wins if it started the job itself; otherwise the
     * newest file, if the server's listings tell the times of all of them; otherwise the one in
     * "/cache", where printers keep the jobs they received by other means.
     *
     * The file server only shows the external storage (memory card or USB stick). A job that
     * Bambu Lab's own software sent into the printer's internal storage is not there.
     *
     * Like [download], this leaves an existing [target] as it was unless the file arrived.
     *
     * @return the path the file was found at, or null if it is not on the file server
     * @throws FtpException e.g. 530 wrong access code
     * @throws TransferCancelledException if [cancelled] returned true
     */
    fun fetchPrintFile(
        target: File,
        progress: (received: Long, total: Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): String? {
        val now = status
        val own = if (now.jobId.isEmpty()) null else synchronized(lock) { startedJobs[now.jobId] }
        val candidates = listOfNotNull(own) + PrintJob.printFileCandidates(now.jobName, now.gcodeFile).filter { it != own }
        if (candidates.isEmpty()) return null
        return withFileServer { ftp ->
            val found = try {
                ftp.existing(candidates)
            } catch (e: FtpException) {
                if (e.code != 502) throw e
                // The server cannot be asked for sizes: try to fetch one path after the other,
                // in the order that holds without knowing the times of the files.
                return@withFileServer fetchFirst(ftp, preferred(candidates, own), target, progress, cancelled)
            }
            val best = choosePrintFile(ftp, found, own) ?: return@withFileServer null
            downloadTo(ftp, best.first, target, best.second, progress, cancelled)
            best.first
        }
    }

    /**
     * Picks the job's file among those that exist ([found], in the order of the candidates):
     * see [fetchPrintFile]. An older job of the same name can have left its file in the root
     * (where this app and other senders upload to) or in "/cache"; community software also takes
     * the newest file and, without times, the one in "/cache".
     */
    private fun choosePrintFile(ftp: FtpsClient, found: List<Pair<String, Long>>, own: String?): Pair<String, Long>? {
        if (found.size <= 1) return found.firstOrNull()
        found.firstOrNull { it.first == own }?.let { return it }
        val times = HashMap<String, Long>()
        for (directory in found.map { it.first.substringBeforeLast('/') + "/" }.distinct()) {
            val listed = try {
                ftp.modificationTimes(directory)
            } catch (e: IOException) {
                continue // without the times of this directory the files cannot be compared
            }
            for ((name, time) in listed) times[directory + name] = time
        }
        val ordered = found.sortedBy { if (inCache(it.first)) 0 else 1 }
        if (ordered.any { it.first !in times }) return ordered.first()
        // newest first; for the same time the order above
        return ordered.sortedByDescending { times.getValue(it.first) }.first()
    }

    /** [paths] in the order that holds without the times of the files: see [fetchPrintFile]. */
    private fun preferred(paths: List<String>, own: String?): List<String> =
        listOfNotNull(own) + paths.filter { it != own }.sortedBy { if (inCache(it)) 0 else 1 }

    private fun inCache(path: String): Boolean = path.startsWith("/cache/")

    private fun fetchFirst(
        ftp: FtpsClient,
        candidates: List<String>,
        target: File,
        progress: (received: Long, total: Long) -> Unit,
        cancelled: () -> Boolean,
    ): String? {
        for (path in candidates) {
            try {
                downloadTo(ftp, path, target, null, progress, cancelled)
                return path
            } catch (e: FtpException) {
                if (e.code != 550 && e.code != 553 && e.code != 450) throw e // anything but "no such file"
            }
        }
        return null
    }

    /**
     * Sends the start command for an uploaded file and waits for the printer's reaction.
     *
     * @param build creates the command for the given sequence id (see [PrintJob.startCommand])
     * @param jobId the job number used in the command
     */
    fun startPrint(jobId: String, timeoutMs: Long = 150_000, build: (sequenceId: String) -> JsonObject): StartResult {
        val sequenceId = nextSequenceId()
        val command = build(sequenceId)
        // Which file the job prints: the printer only reports the job's number and name later,
        // and [fetchPrintFile] needs the file. The command names it relative to the root of the
        // storage, where [upload] puts it.
        val file = command.obj("print")?.str("file")?.takeIf { name -> name.isNotBlank() && name.none { it.isISOControl() } }
        val uploaded = file?.let { PrintJob.uploadPath(it.substringAfterLast('/'), capabilities.model) }
        val before: PrinterStatus
        val replyMark: Int
        synchronized(lock) {
            before = status
            replyMark = replies.size
            if (uploaded != null && jobId.isNotEmpty()) startedJobs[jobId] = uploaded
        }
        if (!publish(command, qos = 1) && client == null) return StartResult.Disconnected

        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(lock) {
            while (true) {
                // 1. an explicit answer to our command
                val answer = replies.drop(minOf(replyMark, replies.size))
                    .firstOrNull { it.command == "project_file" && (it.sequenceId == sequenceId || it.sequenceId.isEmpty()) }
                if (answer != null) {
                    if (answer.notSigned) return StartResult.NotSigned
                    if (answer.result.isNotEmpty() && !answer.success) {
                        return StartResult.Refused(answer.reason.ifEmpty { answer.result }, answer.errorCode)
                    }
                    if (answer.success) return StartResult.Accepted
                }
                // 2. the status shows the new job
                val now = status
                if (now.hms.any { it.text == PrinterStatus.HMS_COMMAND_NOT_SIGNED }) return StartResult.NotSigned
                val jobChanged = now.jobId == jobId || (now.jobId.isNotEmpty() && now.jobId != before.jobId)
                if (now.isPrinting && (jobChanged || !before.isPrinting)) return StartResult.Accepted
                if (now.gcodeState == "FAILED" && before.gcodeState != "FAILED" && now.printError != 0L) {
                    return StartResult.Refused("%08X".format(now.printError), now.printError)
                }
                if (closed) return StartResult.Disconnected
                val remaining = (deadline - System.nanoTime()) / 1_000_000
                if (remaining <= 0) return StartResult.NoAnswer
                lock.wait(minOf(remaining, 2_000))
            }
        }
    }

    /** Cuts the connection as a network failure would (for tests). */
    internal fun simulateConnectionLoss() {
        client?.abortConnection()
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
        client?.close()
    }

    companion object {
        /**
         * Connects once to read the printer's certificate, without logging in. Used when a printer
         * is added by its IP address: the serial number is the certificate's common name.
         *
         * @return the certificate, and whether it is signed by Bambu Lab (if not, the serial number
         *         is only a claim and the user has to confirm the certificate)
         */
        fun probeCertificate(ip: String, timeoutMs: Int = 8_000, port: Int = 8883): Pair<CertificateInfo, Boolean> {
            val address = LanGuard.resolve(ip)
            val trust = PrinterTrustManager(serial = null, pinnedSha256 = null)
            val plain = java.net.Socket()
            try {
                plain.connect(java.net.InetSocketAddress(address, port), timeoutMs)
                plain.soTimeout = timeoutMs
                val tls = PrinterTls.context(trust).socketFactory.createSocket(plain, address.hostAddress, port, true)
                    as javax.net.ssl.SSLSocket
                tls.enabledProtocols = PrinterTls.protocols
                try {
                    tls.startHandshake()
                } catch (e: SSLException) {
                    val certificate = trust.lastCertificate ?: throw e
                    if (trust.lastFailure == null) throw e
                    return Pair(CertificateInfo.of(certificate), false)
                } finally {
                    runCatching { tls.close() }
                }
                val certificate = trust.lastCertificate ?: throw IOException("The printer sent no certificate")
                return Pair(CertificateInfo.of(certificate), true)
            } finally {
                runCatching { plain.close() }
            }
        }
    }
}
