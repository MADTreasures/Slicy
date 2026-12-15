package io.github.madtreasures.slicy.printerlink

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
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
                    printState = mergeJson(printState, print)
                    newStatus = StatusParser.parse(printState, versionInfo)
                } else {
                    reply = toReply(print, command)
                }
            } else if (info != null) {
                if (info.str("command") == "get_version" && info.arr("module") != null) {
                    versionInfo = info
                    newStatus = StatusParser.parse(printState, versionInfo)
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
        val address = LanGuard.resolve(endpoint.ip)
        val trust = PrinterTrustManager(endpoint.serial, endpoint.pinnedCertificate)
        val total = file.length()
        FtpsClient(address, PrinterTls.context(trust), endpoint.ftpPort).use { ftp ->
            ftp.connect("bblp", endpoint.accessCode)
            val path = "/$remoteName"
            ftp.delete(path) // an existing file of the same name cannot always be overwritten
            file.inputStream().use { input ->
                ftp.upload(path, input, total, progress = { sent -> progress(sent, total) }, cancelled = cancelled)
            }
        }
    }

    /**
     * Sends the start command for an uploaded file and waits for the printer's reaction.
     *
     * @param build creates the command for the given sequence id (see [PrintJob.startCommand])
     * @param jobId the job number used in the command
     */
    fun startPrint(jobId: String, timeoutMs: Long = 150_000, build: (sequenceId: String) -> JsonObject): StartResult {
        val sequenceId = nextSequenceId()
        val before: PrinterStatus
        val replyMark: Int
        synchronized(lock) {
            before = status
            replyMark = replies.size
        }
        if (!publish(build(sequenceId), qos = 1) && client == null) return StartResult.Disconnected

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
