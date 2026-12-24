package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
    /**
     * Fingerprint of a certificate the user accepted for the camera service, if it presents
     * another certificate than the one of [pinnedCertificate]; null otherwise. The camera
     * connection trusts this one, else [pinnedCertificate], else Bambu Lab's authorities.
     */
    val cameraPinnedCertificate: String? = null,
    /** Camera ports, fixed on the printers (JPEG stream 6000, RTSPS 322); only tests change them. */
    val chamberImagePort: Int = 6000,
    val rtspPort: Int = 322,
) {
    /** Never shows the access code. */
    override fun toString(): String =
        "PrinterEndpoint(ip=$ip, serial=$serial, accessCode=****, pinnedCertificate=$pinnedCertificate, mqttPort=$mqttPort, " +
            "ftpPort=$ftpPort, model=$model, cameraPinnedCertificate=$cameraPinnedCertificate, chamberImagePort=$chamberImagePort, rtspPort=$rtspPort)"
}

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

    // File transfers and start commands under way, and when the last of them ended: a printer
    // may say nothing while it takes a file or reads it to start a job (see [watch]).
    private var busyOperations = 0
    private var busyEndedNanos = 0L

    /**
     * How long the printer may say nothing at all, although it is asked for its status, before
     * the session ends the connection and connects again (see [watch]). Shorter in tests.
     */
    @Volatile
    internal var reconnectAfterSilenceMs = RECONNECT_AFTER_SILENCE_MS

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

    /**
     * Stays here while the connection is up. Asks for a full status when the printer went quiet,
     * and returns, so that [run] connects again, once the printer has said nothing at all for
     * [reconnectAfterSilenceMs]: its broker may still answer pings while the printer behind it
     * no longer reports, and its status would stay as it was. Not while a file transfer or a
     * start command is under way, nor before that time has passed since the last of them ended:
     * a printer can say nothing while it takes a large file.
     */
    private fun watch(mqtt: MqttClient) {
        while (!closed && mqtt.isConnected) {
            val limitMs = reconnectAfterSilenceMs
            val quietFor: Long
            val silentFor: Long
            synchronized(lock) {
                lock.wait((limitMs / 3).coerceIn(50L, 5_000L))
                val now = System.nanoTime()
                quietFor = (now - lastMessageNanos) / 1_000_000
                silentFor = if (busyOperations > 0) 0L else (now - maxOf(lastMessageNanos, busyEndedNanos)) / 1_000_000
            }
            if (closed || !mqtt.isConnected || silentFor >= limitMs) return
            if (quietFor > 30_000) requestFullStatus(force = false)
        }
    }

    /** Runs [block] as an operation during which the printer may say nothing (see [watch]). */
    private inline fun <T> busy(block: () -> T): T {
        synchronized(lock) { busyOperations++ }
        try {
            return block()
        } finally {
            endBusy()
        }
    }

    private fun endBusy() {
        synchronized(lock) {
            busyOperations--
            busyEndedNanos = System.nanoTime()
        }
    }

    /**
     * Holds the clock of [watch] for a transfer that does not go through this session, because it
     * opens a file server connection of its own, until the returned object is closed: meanwhile
     * the session does not connect again because the printer says nothing. Closing it again does
     * nothing.
     */
    fun transferStarted(): Closeable {
        synchronized(lock) { busyOperations++ }
        val open = AtomicBoolean(true)
        return Closeable { if (open.getAndSet(false)) endBusy() }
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
            is IOException -> LinkException(LinkProblem.UNREACHABLE, LanSockets.describe(e))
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
                    // The table and the error details are not part of a [CommandReply].
                    if (command == NozzleMapping.COMMAND) {
                        nozzleMappingArrivals++
                        nozzleMappingAnswers.add(Pair(nozzleMappingArrivals, print))
                        if (nozzleMappingAnswers.size > 16) nozzleMappingAnswers.removeAt(0)
                    }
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
                replyArrivals++
                replies.add(Pair(replyArrivals, r))
                if (replies.size > 32) replies.removeAt(0)
                lock.notifyAll()
            }
            for (listener in listeners) runCatching { listener.onReply(r) }
        }
    }

    // The last answers to commands, for [startPrint], each with its number in the order of
    // arrival: the list only keeps the newest, so a place in it says nothing about when an
    // answer came.
    private val replies = ArrayList<Pair<Long, CommandReply>>()
    private var replyArrivals = 0L

    // The last answers to "get_auto_nozzle_mapping" requests ("print" objects), for
    // [requestNozzleMapping], each with its number in the order of arrival: an answer only
    // belongs to a request that was sent before it came.
    private val nozzleMappingAnswers = ArrayList<Pair<Long, JsonObject>>()
    private var nozzleMappingArrivals = 0L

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
    fun publish(command: JsonObject, qos: Int = 1): Boolean = publishOrNull(command, qos) == true

    /** Like [publish]; null if the command did not go out at all: there is no connection, or sending failed. */
    private fun publishOrNull(command: JsonObject, qos: Int): Boolean? {
        val mqtt = client ?: return null
        return try {
            mqtt.publish(requestTopic, command.toString().toByteArray(Charsets.UTF_8), qos, if (qos == 1) 8_000 else 0)
        } catch (e: IOException) {
            null
        }
    }

    /** @return the sequence id of the command, or null if it did not reach the printer (see [publish]) */
    private fun sendCommand(group: String, command: String, qos: Int, extra: Map<String, String> = emptyMap()): String? {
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
        return if (publish(message, qos)) id else null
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

    /** @return the sequence id of the command, or null if it did not reach the printer */
    fun pausePrint(): String? = sendCommand("print", "pause", qos = 1, extra = mapOf("param" to ""))

    /** @return the sequence id of the command, or null if it did not reach the printer */
    fun resumePrint(): String? = sendCommand("print", "resume", qos = 1, extra = mapOf("param" to ""))

    /** @return the sequence id of the command, or null if it did not reach the printer */
    fun stopPrint(): String? = sendCommand("print", "stop", qos = 1, extra = mapOf("param" to ""))

    /**
     * Switches the chamber light on or off as Bambu Studio does (DevLamp::CtrlSetChamberLight):
     * one command for the light "chamber_light" and one for "chamber_light2", the second light of
     * the H2 printers, to every model; the printers ignore a light they do not have. Neither
     * command needs the developer mode of the LAN mode. The printer reports the new state with
     * its status ([PrinterStatus.chamberLight]).
     *
     * @return false if a command did not go out because there is no connection
     */
    fun setChamberLight(on: Boolean): Boolean {
        var sent = true
        for (node in CHAMBER_LIGHTS) {
            if (publishOrNull(lightCommand(nextSequenceId(), node, on), qos = 0) == null) sent = false
        }
        return sent
    }

    /**
     * Uploads a print file to the printer's storage (external storage: USB stick / SD card).
     * Blocks until the printer has confirmed the file.
     *
     * @param cancelled asked again and again while the file goes out, at times from another
     *        thread than the caller's (see [FtpsClient.upload])
     * @return the path the file has on the printer's storage (for [removeUpload])
     * @throws FtpException e.g. 530 wrong access code, 553/550/552 storage missing, full or read-only
     * @throws TransferCancelledException if [cancelled] returned true
     * @throws SocketTimeoutException if the printer stopped taking the file, or never confirmed it
     */
    fun upload(file: File, remoteName: String, progress: (sent: Long, total: Long) -> Unit, cancelled: () -> Boolean): String {
        val total = file.length()
        val path = PrintJob.uploadPath(remoteName, capabilities.model)
        withFileServer { ftp ->
            ftp.delete(path) // an existing file of the same name cannot always be overwritten
            file.inputStream().use { input ->
                ftp.upload(path, input, total, progress = { sent -> progress(sent, total) }, cancelled = cancelled)
            }
        }
        return path
    }

    /**
     * Removes a file that [upload] has put on the printer's storage and that is not going to be
     * printed after all.
     *
     * @param path what [upload] returned: nothing else is touched
     * @return false if the printer did not remove it (e.g. because it is no longer there)
     */
    fun removeUpload(path: String): Boolean = withFileServer { ftp -> ftp.delete(path) }

    private fun <T> withFileServer(block: (FtpsClient) -> T): T = busy {
        val address = LanGuard.resolve(endpoint.ip)
        val trust = PrinterTrustManager(endpoint.serial, endpoint.pinnedCertificate)
        FtpsClient(address, PrinterTls.context(trust), endpoint.ftpPort).use { ftp ->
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
    fun startPrint(jobId: String, timeoutMs: Long = 150_000, build: (sequenceId: String) -> JsonObject): StartResult = busy {
        startPrintNow(jobId, timeoutMs, build)
    }

    private fun startPrintNow(jobId: String, timeoutMs: Long, build: (sequenceId: String) -> JsonObject): StartResult {
        val sequenceId = nextSequenceId()
        val command = build(sequenceId)
        // Which file the job prints: the printer only reports the job's number and name later,
        // and [fetchPrintFile] needs the file. The command names it relative to the root of the
        // storage, where [upload] puts it.
        val file = command.obj("print")?.str("file")?.takeIf { name -> name.isNotBlank() && name.none { it.isISOControl() } }
        val uploaded = file?.let { PrintJob.uploadPath(it.substringAfterLast('/'), capabilities.model) }
        val before: PrinterStatus
        val replyMark: Long
        synchronized(lock) {
            before = status
            replyMark = replyArrivals
            if (uploaded != null && jobId.isNotEmpty()) startedJobs[jobId] = uploaded
        }
        // A command that went out is waited for, also when its connection ended before the
        // broker acknowledged it: the printer may have taken it all the same, and its status
        // tells once the session has connected again.
        if (publishOrNull(command, qos = 1) == null && client == null) return StartResult.Disconnected

        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(lock) {
            while (true) {
                // 1. an explicit answer to our command
                val answer = replies.firstOrNull { (arrival, reply) ->
                    arrival > replyMark && reply.command == "project_file" && (reply.sequenceId == sequenceId || reply.sequenceId.isEmpty())
                }?.second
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

    /**
     * Asks the printer which of its hotends prints what, as Bambu Studio does before it starts a
     * job on a printer with a hotend rack, and waits for the answer. Whether and in which form
     * the printer is asked follows Bambu Studio ([NozzleMapping.versionFor]): a printer without
     * a rack is never asked ([NozzleMappingResult.NotNeeded]). The request of version 0 describes
     * the filaments the plate uses, their spools and the printer's nozzles as last reported.
     *
     * Of what Bambu Studio checks before it asks (SelectMachine.cpp, update_show_status), this
     * checks the plate data, for version 0 a spool for every used filament in a slot that the
     * printer reports, and whether the printer takes commands from this app. The rest is the
     * caller's: as for any start, that the printer is idle and can take a job and that the chosen
     * spools may be used together (AMS and external spool, TPU on the left); and what Bambu
     * Studio checks on rack printers only, from fields that the status does not read: the rack is
     * not reading its hotends or moving, no hotend is lost, the hotends fit the plate, the AMS is
     * not setting up.
     *
     * While no answer has come, the request is sent again with a new sequence id every
     * [resendAfterMs] (0: never), as Bambu Studio does. Only an answer that comes after the
     * request it names counts. The answer to the latest request counts whatever it says. An
     * answer without an error that was sent for an earlier request of this call, with a table or
     * without one, counts as well if that request asked the same as the latest one; so such an
     * answer without a table can end the call with [NozzleMappingResult.NoTable]. Bambu Studio
     * takes only the answer to its latest request, which never comes while the printer needs
     * longer than [resendAfterMs]. An answer to an earlier request that asked something else
     * (the printer's nozzles changed in between) is not taken, unless it is an error ("fail" or
     * "failed"): an error sent for any earlier request of this call is returned if nothing else
     * has come by the end of the waiting time.
     *
     * @param context the plate's nozzle data from the slicer
     * @param sources the spool of each used filament, the same as for the start command
     * @param options the options of the start command; its flow calibration is part of the request
     * @param timeoutMs how long to wait at most. Bambu Studio waits without a limit, until an
     *        answer comes or the user leaves; [Long.MAX_VALUE] does the same here, with [cancelled]
     *        as the way out.
     * @param cancelled asked a few times a second; true ends the wait with [NozzleMappingResult.Cancelled]
     * @return [NozzleMappingResult.Mapped] with the table for [PrintJob.startCommand], or why there is none
     */
    fun requestNozzleMapping(
        context: NozzleSliceContext,
        sources: Map<Int, FilamentSource>,
        options: PrintOptions = PrintOptions(),
        timeoutMs: Long = 60_000,
        resendAfterMs: Long = NozzleMapping.RESEND_AFTER_MS,
        cancelled: () -> Boolean = { false },
    ): NozzleMappingResult {
        val printer = capabilities
        val version = NozzleMapping.versionFor(printer, context) ?: return NozzleMappingResult.NotNeeded
        val (reported, report) = synchronized(lock) { Pair(status, printState) }
        // The filaments the plate uses: Bambu Studio's filament mapping holds these and no others.
        val used = context.nozzlesByFilament.keys + context.filamentChangeSequence
        val spools = if (used.isEmpty()) sources else sources.filterKeys { it in used }
        val problem = when (version) {
            NozzleMappingVersion.V1 -> if (context.usedLogicNozzles.isEmpty()) NozzleMappingResult.Problem.PLATE_DATA_MISSING else null
            NozzleMappingVersion.V0 -> when {
                !context.isValid -> NozzleMappingResult.Problem.PLATE_DATA_MISSING
                spools.isEmpty() || used.any { it !in sources } -> NozzleMappingResult.Problem.SOURCES_MISSING
                reported.statusFormat == StatusFormat.UNKNOWN -> NozzleMappingResult.Problem.PRINTER_STATUS_MISSING
                spools.values.any { !NozzleMapping.isReported(report, it) } -> NozzleMappingResult.Problem.SOURCES_MISSING
                else -> null
            }
        }
        if (problem != null) return NozzleMappingResult.NotSent(problem)
        // The app does not send a job then either; the printer would refuse the request.
        if (reported.acceptsLanCommands == false) return NozzleMappingResult.NotSigned
        // the same choice as in the start command; "extrude_cali_manual_mode" is 0 there as well
        val flowCalibration = PrintJob.allowed(options.flowCalibration, printer.flowCalibration)
        val mqtt = client ?: return NozzleMappingResult.Disconnected

        // The requests of this call by sequence id: what each asked (without its id), and how
        // many answers had come before it was sent.
        class Sent(val question: Map<String, JsonElement>, val answersBefore: Long)
        val sent = HashMap<String, Sent>()
        var latest = ""
        fun send(): Boolean {
            val sequenceId = nextSequenceId()
            val now = synchronized(lock) { printState }
            val request = when (version) {
                NozzleMappingVersion.V0 -> NozzleMapping.requestV0(
                    sequenceId, context, NozzleMapping.mappedFilaments(now, spools), flowCalibration, 0,
                    NozzleMapping.reportedNozzles(now), NozzleMapping.replaceTarget(now),
                )
                NozzleMappingVersion.V1 -> NozzleMapping.requestV1(sequenceId, context.usedLogicNozzles)
            } ?: return false
            synchronized(lock) {
                sent[sequenceId] = Sent(request.obj("print").orEmpty() - "sequence_id", nozzleMappingArrivals)
                latest = sequenceId
            }
            // Bambu Studio sends it with QoS 0 (MachineObject::publish_json).
            publish(request, qos = 0)
            return true
        }

        if (!send()) return NozzleMappingResult.NotSent(NozzleMappingResult.Problem.PLATE_DATA_MISSING)
        val timeoutNs = saturatedNanos(timeoutMs)
        val resendNs = if (resendAfterMs > 0) saturatedNanos(resendAfterMs) else 0L
        val started = System.nanoTime()
        var lastSent = started
        var stale: NozzleMappingAnswer? = null
        while (true) {
            if (cancelled()) return NozzleMappingResult.Cancelled
            var result: NozzleMappingResult? = null
            var resend = false
            synchronized(lock) {
                for ((arrival, print) in nozzleMappingAnswers) {
                    val answer = NozzleMapping.parseAnswer(print)
                    val request = sent[answer.sequenceId] ?: continue
                    if (arrival <= request.answersBefore || !answer.hasResult) continue
                    if (!answer.usable && answer.notSigned) {
                        result = NozzleMappingResult.NotSigned
                        break
                    }
                    // An answer to an earlier request that is no error, with a table or without
                    // one, counts only if that request asked the same as the latest one: what
                    // the printer worked out for another question does not fit this one.
                    if (answer.sequenceId == latest || (!answer.failed && request.question == sent.getValue(latest).question)) {
                        result = nozzleMappingResult(answer)
                        break
                    }
                    if (answer.failed) stale = answer
                }
                // a printer that drops unsigned commands only says so in its status
                if (result == null && status.acceptsLanCommands == false) result = NozzleMappingResult.NotSigned
                if (result == null) {
                    val now = System.nanoTime()
                    when {
                        closed || !mqtt.isConnected -> result = NozzleMappingResult.Disconnected
                        now - started >= timeoutNs -> result = stale?.let { nozzleMappingResult(it) } ?: NozzleMappingResult.NoAnswer
                        resendNs > 0 && now - lastSent >= resendNs -> resend = true
                        else -> {
                            // answers, the status and the end of the connection wake this up;
                            // [cancelled] has to be asked
                            var waitNs = minOf(timeoutNs - (now - started), 200_000_000L)
                            if (resendNs > 0) waitNs = minOf(waitNs, resendNs - (now - lastSent))
                            lock.wait(maxOf(1L, (waitNs + 999_999) / 1_000_000))
                        }
                    }
                }
            }
            result?.let { return it }
            if (resend) {
                send()
                lastSent = System.nanoTime()
            }
        }
    }

    private fun nozzleMappingResult(answer: NozzleMappingAnswer): NozzleMappingResult = when {
        answer.usable -> NozzleMappingResult.Mapped(answer)
        answer.failed -> NozzleMappingResult.Failed(answer)
        else -> NozzleMappingResult.NoTable(answer)
    }

    /** [ms] in nanoseconds, at most what a Long holds: a very long time must not turn into a negative one. */
    private fun saturatedNanos(ms: Long): Long = ms.coerceIn(0L, Long.MAX_VALUE / 1_000_000) * 1_000_000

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
         * How long a printer may say nothing at all before a session connects to it again. Home
         * Assistant's Bambu Lab integration counts a printer as offline after 60 s without a
         * message; this stays above the 60 to 77 s after which sessions used to lose such a
         * connection by accident (see [MqttClient]'s pings).
         */
        internal const val RECONNECT_AFTER_SILENCE_MS = 90_000L

        /** The lights that [setChamberLight] switches, in Bambu Studio's order. */
        internal val CHAMBER_LIGHTS = listOf("chamber_light", "chamber_light2")

        /**
         * Bambu Studio's command for one light (DevLamp::command_set_chamber_light and
         * command_set_chamber_light2, with their default times, which only count for flashing).
         */
        internal fun lightCommand(sequenceId: String, node: String, on: Boolean): JsonObject = buildJsonObject {
            put(
                "system",
                buildJsonObject {
                    put("command", "ledctrl")
                    put("led_node", node)
                    put("sequence_id", sequenceId)
                    put("led_mode", if (on) "on" else "off")
                    put("led_on_time", 500)
                    put("led_off_time", 500)
                    put("loop_times", 1)
                    put("interval_time", 1000)
                },
            )
        }

        /**
         * Whether the printer of [endpoint] answers at the address of [endpoint]: connects once and
         * checks the certificate exactly as a login does, without logging in, so the access code
         * is not sent. Used to find a printer again that has got another address.
         *
         * @return false if nothing answers there, or something that cannot show the certificate
         *         this printer is known by
         */
        fun isPrinterAt(endpoint: PrinterEndpoint, connectTimeoutMs: Int = 3_000, handshakeTimeoutMs: Int = 5_000): Boolean {
            val plain = try {
                LanSockets.connect(LanGuard.resolve(endpoint.ip), endpoint.mqttPort, connectTimeoutMs)
            } catch (e: Exception) {
                return false
            }
            try {
                plain.soTimeout = handshakeTimeoutMs
                val trust = PrinterTrustManager(endpoint.serial, endpoint.pinnedCertificate)
                val tls = PrinterTls.context(trust).socketFactory.createSocket(plain, endpoint.ip, endpoint.mqttPort, true)
                    as javax.net.ssl.SSLSocket
                tls.enabledProtocols = PrinterTls.protocols
                tls.useClientMode = true
                tls.startHandshake()
                runCatching { tls.close() }
                return true
            } catch (e: Exception) {
                return false
            } finally {
                runCatching { plain.close() }
            }
        }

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
            val plain = LanSockets.connect(address, port, timeoutMs)
            try {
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
