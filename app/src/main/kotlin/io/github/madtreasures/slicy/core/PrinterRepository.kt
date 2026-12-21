package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.wifi.WifiManager
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.camera.CameraPins
import io.github.madtreasures.slicy.core.history.JobDetails
import io.github.madtreasures.slicy.core.history.JobHistory
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.CommandReply
import io.github.madtreasures.slicy.printerlink.DiscoveredPrinter
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.FtpException
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.LanSockets
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.NozzleMappingResult
import io.github.madtreasures.slicy.printerlink.PrintJob
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterDiscovery
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterSession
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.SessionListener
import io.github.madtreasures.slicy.printerlink.StartResult
import io.github.madtreasures.slicy.printerlink.TransferCancelledException
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SendPhase { UPLOADING, STARTING, DONE, FAILED }

enum class SendProblem {
    /** the printer refused the access code */
    ACCESS_CODE,

    /** no storage medium in the printer, or it is full or read-only */
    STORAGE,

    /** the connection failed or broke */
    CONNECTION,

    /** the printer only takes commands from Bambu Lab's software: Developer Mode is off */
    NOT_SIGNED,

    /** the printer answered with an error */
    REFUSED,

    /** the file is on the printer, but the printer did not confirm the start */
    NO_ANSWER,

    /** The printer or one of the spools changed while sending the job. */
    SETUP_CHANGED,
}

data class SendState(
    val phase: SendPhase,
    val sent: Long = 0,
    val total: Long = 0,
    val problem: SendProblem? = null,
    val detail: String = "",
    val fileName: String = "",
    /** The user has cancelled the upload; it ends as soon as the printer lets it. */
    val cancelling: Boolean = false,
) {
    val inProgress: Boolean get() = phase == SendPhase.UPLOADING || phase == SendPhase.STARTING
}

sealed interface ProbeResult {
    /** [trusted] is false if the certificate is not signed by Bambu Lab and the user has to confirm it. */
    class Found(val certificate: CertificateInfo, val trusted: Boolean) : ProbeResult

    class Failed(val problem: LinkProblem, val detail: String) : ProbeResult
}

/** What logging in once with the data of a printer brought ([PrinterRepository.test]). */
sealed interface LoginResult {
    /** The printer took the login, and it is the printer with this serial number. */
    object Works : LoginResult

    class Failed(val problem: LinkProblem, val detail: String) : LoginResult

    /**
     * The printer took the login, but nothing came from it under the serial number: most
     * likely the number is not the printer's.
     */
    object NoReport : LoginResult
}

data class PrintersState(
    val loaded: Boolean = false,
    val printers: List<SavedPrinter> = emptyList(),
    val activeId: String = "",
    /** connection to the active printer; null while there is none */
    val link: LinkState? = null,
    val status: PrinterStatus = PrinterStatus(),
    val discovering: Boolean = false,
    val discoveryFailed: Boolean = false,
    val discovered: List<DiscoveredPrinter> = emptyList(),
    val send: SendState? = null,
    /** Changes on each connection, including a reconnect within the same session. */
    val connectionId: Long = 0,
    /** How many pauses, resumes, stops and switches of the lamp have not reached the printer; the screen tells each new one. */
    val failedCommands: Int = 0,
) {
    val active: SavedPrinter? get() = printers.firstOrNull { it.id == activeId }
    val isOnline: Boolean get() = link is LinkState.Online
}

/**
 * The printers of the user and the connection to the one that is in use. All connections go to
 * addresses in the local network only (see LanGuard in :printerlink).
 *
 * @param history keeps the jobs that were started, and learns from the printer how they went
 */
class PrinterRepository(
    private val app: Application,
    private val prefs: Prefs,
    private val store: PrinterStore,
    private val history: JobHistory? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storeWriter = Dispatchers.IO.limitedParallelism(1)
    private val cameraPins = CameraPins(app)

    /** Opening and closing sockets must not happen on the main thread, and must happen in order. */
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "slicy-printers").apply { isDaemon = true } }

    private val mutableState = MutableStateFlow(PrintersState())
    val state: StateFlow<PrintersState> get() = mutableState

    @Volatile
    private var session: PrinterSession? = null
    private var visible = false
    private var closeJob: Job? = null
    private var discovery: PrinterDiscovery? = null // worker thread only
    private var multicastLock: WifiManager.MulticastLock? = null // worker thread only
    private val cancelSend = AtomicBoolean(false)

    init {
        // Every connection to a printer, whoever opens it, goes through the network of the phone
        // that the printer is in, also where the phone would pick another one (see PrinterNetwork).
        LanSockets.beforeConnect = PrinterNetwork(app)::bind
        scope.launch {
            val printers = withContext(Dispatchers.IO) {
                store.load().also { cameraPins.keepOnly(it.map(SavedPrinter::serial)) }
            }
            val active = prefs.activePrinterId.takeIf { id -> printers.any { it.id == id } } ?: printers.firstOrNull()?.id.orEmpty()
            mutableState.update { it.copy(loaded = true, printers = printers, activeId = active) }
            if (visible) openSession()
        }
    }

    // --- connection -----------------------------------------------------------------------------

    /** A dashboard load belongs to exactly the online connection it observed. */
    internal fun foreignSession(printerId: String, connection: Long): PrinterSession? {
        val current = session ?: return null
        val state = mutableState.value
        val printer = state.active ?: return null
        val endpoint = current.endpoint
        return current.takeIf {
            state.isOnline && printer.id == printerId && state.connectionId == connection &&
                printer.serial == endpoint.serial && printer.ip == endpoint.ip &&
                printer.pinnedCertificate == endpoint.pinnedCertificate && printer.accessCode == endpoint.accessCode &&
                current.linkState is LinkState.Online && current === session
        }
    }

    /** The app came to the screen or left it. Without a reason the connection is not kept open in the background. */
    fun setVisible(nowVisible: Boolean) {
        visible = nowVisible
        closeJob?.cancel()
        closeJob = null
        if (nowVisible) {
            val current = session
            if (current == null) openSession() else io.launch { runCatching { current.requestFullStatus() } }
        } else {
            closeJob = scope.launch {
                delay(CLOSE_DELAY_MS)
                while (mutableState.value.send?.inProgress == true) delay(5_000)
                if (!visible) closeSession()
            }
        }
    }

    private fun openSession() {
        closeSession()
        val printer = mutableState.value.active ?: return
        if (printer.accessCode.isEmpty()) {
            mutableState.update { it.copy(link = LinkState.Offline(LinkProblem.ACCESS_CODE, "", null, retrying = false)) }
            return
        }
        val created = PrinterSession(printer.toEndpoint())
        session = created
        created.addListener(object : SessionListener {
            override fun onLinkState(state: LinkState) {
                if (session !== created) return
                mutableState.update {
                    it.copy(link = state, connectionId = if (state is LinkState.Online && !it.isOnline) it.connectionId + 1 else it.connectionId)
                }
                // what the printer reports after a gap does not show what happened in it
                if (state !is LinkState.Online) history?.onLinkLost(printer.serial)
            }

            override fun onStatus(status: PrinterStatus) {
                if (session !== created) return
                mutableState.update { it.copy(status = status) }
                history?.onStatus(printer.serial, status)
                val product = status.productName
                val active = mutableState.value.active
                if (product.isNotEmpty() && active != null && active.withProduct(product) !== active) {
                    scope.launch {
                        if (session === created && mutableState.value.active?.serial == printer.serial) {
                            rememberProduct(printer.id, product)
                        }
                    }
                }
            }
        })
        mutableState.update { it.copy(link = LinkState.Connecting, status = PrinterStatus()) }
        created.start()
    }

    private fun closeSession() {
        val old = session
        session = null
        mutableState.update { it.copy(link = null, status = PrinterStatus()) }
        if (old != null) {
            history?.onLinkLost(old.endpoint.serial)
            worker.execute { runCatching { old.close() } }
        }
    }

    /** Tries again right away, e.g. after the printer was switched on. */
    fun reconnect() {
        val current = session
        if (current == null || current.linkState is LinkState.Closed) openSession() else current.retryNow()
    }

    // --- printers -------------------------------------------------------------------------------

    /** One after the other, so that the list that was saved last is the one that stays. */
    private fun persist(printers: List<SavedPrinter>) {
        cameraPins.keepOnly(printers.map(SavedPrinter::serial))
        io.launch(storeWriter) { store.save(printers) }
    }

    /** The printer has said what it is: that is its name on the screen until the user gives it one. */
    private fun rememberProduct(id: String, product: String) {
        val old = mutableState.value.printers
        val printers = old.map { if (it.id == id) it.withProduct(product) else it }
        if (printers == old) return
        mutableState.update { it.copy(printers = printers) }
        persist(printers)
    }

    /** Adds a printer or replaces the one with the same id, and makes it the active one. */
    fun save(printer: SavedPrinter) {
        val old = mutableState.value.printers
        val printers = if (old.any { it.id == printer.id }) old.map { if (it.id == printer.id) printer else it } else old + printer
        mutableState.update { it.copy(printers = printers, activeId = printer.id) }
        prefs.activePrinterId = printer.id
        persist(printers)
        if (visible) openSession()
    }

    fun delete(id: String) {
        val printers = mutableState.value.printers.filter { it.id != id }
        val wasActive = mutableState.value.activeId == id
        val active = if (wasActive) printers.firstOrNull()?.id.orEmpty() else mutableState.value.activeId
        mutableState.update { it.copy(printers = printers, activeId = active) }
        prefs.activePrinterId = active
        persist(printers)
        if (wasActive) {
            if (visible && active.isNotEmpty()) openSession() else closeSession()
        }
    }

    fun setActive(id: String) {
        if (mutableState.value.activeId == id || mutableState.value.printers.none { it.id == id }) return
        if (mutableState.value.send?.inProgress == true) return
        mutableState.update { it.copy(activeId = id, send = null) }
        prefs.activePrinterId = id
        if (visible) openSession()
    }

    /** The user has compared the certificate with the printer and accepts it. */
    fun acceptCertificate(sha256: String) {
        val printer = mutableState.value.active ?: return
        save(printer.copy(pinnedCertificate = sha256))
    }

    // --- finding printers -----------------------------------------------------------------------

    fun startDiscovery() {
        if (mutableState.value.discovering) return
        mutableState.update { it.copy(discovering = true, discoveryFailed = false, discovered = emptyList()) }
        worker.execute {
            try {
                // Without this lock the Wi-Fi chip drops the announcements of the printers.
                val wifi = app.applicationContext.getSystemService(WifiManager::class.java)
                multicastLock = runCatching {
                    wifi?.createMulticastLock("slicy-discovery")?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }.getOrNull()
                val created = PrinterDiscovery(localInterfaces()) { printer ->
                    mutableState.update { state ->
                        if (!state.discovering) state else
                            state.copy(discovered = (state.discovered.filter { it.serial != printer.serial } + printer).sortedBy { it.name.lowercase() })
                    }
                }
                created.start()
                discovery = created
            } catch (e: Exception) {
                releaseDiscovery()
                mutableState.update { it.copy(discovering = false, discoveryFailed = true) }
            }
        }
    }

    fun stopDiscovery() {
        mutableState.update { it.copy(discovering = false) }
        worker.execute { releaseDiscovery() }
    }

    private fun releaseDiscovery() {
        runCatching { discovery?.close() }
        discovery = null
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    /** The network interfaces of the phone on which printers are searched for ([searchesOn]). */
    private fun localInterfaces(): List<NetworkInterface> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { nif ->
            runCatching {
                searchesOn(
                    up = nif.isUp,
                    loopback = nif.isLoopback,
                    multicast = nif.supportsMulticast(),
                    pointToPoint = nif.isPointToPoint,
                    addresses = nif.inetAddresses.toList(),
                )
            }.getOrDefault(false)
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Asks the device at [ip] for its certificate: that tells which printer it is. */
    suspend fun probe(ip: String): ProbeResult = withContext(Dispatchers.IO) {
        try {
            val (certificate, trusted) = PrinterSession.probeCertificate(ip.trim())
            ProbeResult.Found(certificate, trusted)
        } catch (e: LanGuard.NotLocalException) {
            ProbeResult.Failed(LinkProblem.NOT_LOCAL, "")
        } catch (e: SSLException) {
            ProbeResult.Failed(LinkProblem.OTHER, e.message.orEmpty())
        } catch (e: IOException) {
            ProbeResult.Failed(LinkProblem.UNREACHABLE, e.message.orEmpty())
        } catch (e: Exception) {
            ProbeResult.Failed(LinkProblem.OTHER, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Logs in once to see whether address, serial number and access code fit together.
     *
     * A certificate that Bambu Lab signed names the printer's serial number, and the login
     * checks it. A certificate that the user accepted says nothing about the number, and a
     * printer takes the login under any number; it only never reports under a wrong one. With
     * such a certificate the login therefore counts once the printer's first message has come:
     * its answer to what a session asks right after the login. The wait ends with that message.
     *
     * @param timeoutMs how long the login may take
     * @param reportTimeoutMs how long the first message may take after the login
     */
    suspend fun test(endpoint: PrinterEndpoint, timeoutMs: Long = 25_000, reportTimeoutMs: Long = 15_000): LoginResult =
        withContext(Dispatchers.IO) {
            val login = CompletableDeferred<LinkState>()
            val report = CompletableDeferred<LoginResult>()
            val probe = PrinterSession(endpoint)
            probe.addListener(object : SessionListener {
                override fun onLinkState(state: LinkState) {
                    when (state) {
                        is LinkState.Online -> login.complete(state)
                        // the answer to the login, or after it: the connection ended before the printer said anything
                        is LinkState.Offline -> if (!login.complete(state)) report.complete(LoginResult.Failed(state.problem, state.detail))
                        else -> {}
                    }
                }

                override fun onStatus(status: PrinterStatus) {
                    report.complete(LoginResult.Works)
                }

                override fun onReply(reply: CommandReply) {
                    report.complete(LoginResult.Works)
                }
            })
            probe.start()
            try {
                when (val state = withTimeoutOrNull(timeoutMs) { login.await() }) {
                    null -> LoginResult.Failed(LinkProblem.UNREACHABLE, "")
                    is LinkState.Offline -> LoginResult.Failed(state.problem, state.detail)
                    else ->
                        if (endpoint.pinnedCertificate == null) LoginResult.Works
                        else withTimeoutOrNull(reportTimeoutMs) { report.await() } ?: LoginResult.NoReport
                }
            } finally {
                runCatching { probe.close() }
            }
        }

    fun newPrinterId(): String = UUID.randomUUID().toString()

    // --- commands -------------------------------------------------------------------------------

    /** Sends a command; [block] says whether it reached the printer, and one that did not is counted in [PrintersState.failedCommands]. */
    private fun command(block: (PrinterSession) -> Boolean) {
        val current = session ?: return commandFailed()
        io.launch { if (runCatching { block(current) }.getOrDefault(false) != true) commandFailed() }
    }

    private fun commandFailed() = mutableState.update { it.copy(failedCommands = it.failedCommands + 1) }

    fun pausePrint() = command { it.pausePrint() != null }

    fun resumePrint() = command { it.resumePrint() != null }

    /** Switches the lamp of the printer in use on or off; its status reports the new state. */
    fun setChamberLight(on: Boolean) = command { it.setChamberLight(on) }

    fun stopPrint() {
        val current = session ?: return commandFailed()
        // the end that the printer reports next is that of a job that was cancelled, not one that
        // failed: told before the command goes out, as the printer answers at once
        history?.onStopRequested(current.endpoint.serial, current.status, online = current.linkState is LinkState.Online)
        io.launch { if (runCatching { current.stopPrint() }.getOrNull() == null) commandFailed() }
    }

    // --- sending a job --------------------------------------------------------------------------

    /** Cancel an obsolete request promptly, including on reconnect to the same printer. */
    internal suspend fun requestNozzleMapping(request: RackRequest): RackConfirmation = withContext(Dispatchers.IO) {
        val current = session
        fun connected(): Boolean = current != null && session === current && current.linkState is LinkState.Online &&
            mutableState.value.connectionId == request.connectionId && current.capabilities == request.printer
        val answer = if (current == null || !connected()) NozzleMappingResult.Disconnected else try {
            current.requestNozzleMapping(request.context, request.sources, request.options, timeoutMs = 15_000) {
                !isActive || !connected()
            }
        } catch (_: IOException) {
            NozzleMappingResult.Disconnected
        }
        RackConfirmation(request, if (connected()) answer else NozzleMappingResult.Disconnected)
    }

    /**
     * Uploads the print file to the printer's storage and starts the print.
     *
     * @param filamentCount number of filaments of the project
     * @param sources spool for each used filament, by its 0-based index
     * @param plate the plate of the print file that is printed (counted from 1)
     * @param details what the history keeps of the job once it has started; null: nothing
     */
    fun send(
        file: File,
        jobName: String,
        filamentCount: Int,
        sources: Map<Int, FilamentSource>,
        options: PrintOptions,
        plate: Int = 1,
        details: JobDetails? = null,
        confirmedStatus: PrinterStatus = state.value.status,
        rack: RackConfirmation? = null,
    ) {
        val current = session ?: return
        if (mutableState.value.send?.inProgress == true) return
        val connection = mutableState.value
        val printer = connection.active
        val remoteName = PrintJob.remoteFileName(jobName)
        val total = file.length()
        cancelSend.set(false)
        mutableState.update { it.copy(send = SendState(SendPhase.UPLOADING, 0, total, fileName = remoteName)) }
        val token = WorkService.begin(app, app.getString(R.string.work_sending))
        // the history secures the file while it is uploaded: a change of the plate removes it
        val pending = if (details != null && printer != null) history?.prepare(file, details.earlier) else null
        io.launch {
            var recorded = false
            fun finish(problem: SendProblem?, detail: String = "") {
                mutableState.update {
                    it.copy(send = SendState(if (problem == null) SendPhase.DONE else SendPhase.FAILED, total, total, problem, detail, remoteName))
                }
            }
            fun canStart(capabilities: PrinterCapabilities): Boolean =
                current === session && current.linkState is LinkState.Online &&
                    connection.connectionId == mutableState.value.connectionId &&
                    (details == null || details.plate == plate) &&
                    SendRules.canStart(
                        capabilities, current.status, details?.estimate, sources, confirmedStatus,
                        rack, plate, options, connection.connectionId,
                    )
            try {
                // The printer's version, rack support or available spools may have changed since
                // the screen was drawn. Never upload an incompatible job, even on a direct call.
                if (!canStart(current.capabilities)) {
                    finish(SendProblem.SETUP_CHANGED)
                    return@launch
                }
                var lastPercent = -1
                val uploaded = current.upload(
                    file,
                    remoteName,
                    progress = { sent, size ->
                        val percent = if (size > 0) (sent * 100 / size).toInt() else 0
                        if (percent != lastPercent) {
                            lastPercent = percent
                            mutableState.update {
                                it.copy(send = SendState(SendPhase.UPLOADING, sent, size, fileName = remoteName, cancelling = cancelSend.get()))
                            }
                            WorkService.update(token, remoteName, percent)
                        }
                    },
                    cancelled = { cancelSend.get() },
                )
                // Until the start command goes out, a cancel still keeps the printer from
                // printing: the job ends like an upload that was cancelled, and the file that
                // this job has just put on the printer is removed again.
                fun cancelledBeforeStart(): Boolean {
                    if (!cancelSend.get()) return false
                    mutableState.update {
                        it.copy(send = SendState(SendPhase.UPLOADING, total, total, fileName = remoteName, cancelling = true))
                    }
                    runCatching { current.removeUpload(uploaded) }
                    mutableState.update { it.copy(send = null) }
                    return true
                }
                if (cancelledBeforeStart()) return@launch
                mutableState.update { it.copy(send = SendState(SendPhase.STARTING, total, total, fileName = remoteName)) }
                WorkService.update(token, remoteName, -1)
                val jobId = PrintJob.newJobId()
                val capabilities = current.capabilities
                if (!canStart(capabilities)) {
                    finish(SendProblem.SETUP_CHANGED)
                    return@launch
                }
                // The button to cancel is on the screen until it has drawn the new phase.
                if (cancelledBeforeStart()) return@launch
                val result = current.startPrint(jobId) { sequenceId ->
                    PrintJob.startCommand(
                        sequenceId, remoteName, filamentCount, sources, options,
                        printer = capabilities, jobId = jobId, plateIndex = plate, nozzleMapping = rack?.mapping,
                    )
                }
                when (result) {
                    is StartResult.Accepted -> {
                        if (pending != null && details != null && printer != null) {
                            history?.recordSent(pending, details, JobPrinter(printer.id, printer.title, capabilities.model.code, printer.serial), remoteName, jobId)
                            recorded = true
                        }
                        finish(null)
                    }
                    is StartResult.NotSigned -> finish(SendProblem.NOT_SIGNED)
                    is StartResult.Refused -> finish(SendProblem.REFUSED, result.reason)
                    is StartResult.NoAnswer -> finish(SendProblem.NO_ANSWER)
                    is StartResult.Disconnected -> finish(SendProblem.CONNECTION)
                }
            } catch (e: TransferCancelledException) {
                mutableState.update { it.copy(send = null) }
            } catch (e: FtpException) {
                when (e.code) {
                    530 -> finish(SendProblem.ACCESS_CODE)
                    550, 552, 553, 451, 452 -> finish(SendProblem.STORAGE, e.reply)
                    else -> finish(SendProblem.CONNECTION, e.message.orEmpty())
                }
            } catch (e: Exception) {
                finish(SendProblem.CONNECTION, e.message ?: e.javaClass.simpleName)
            } finally {
                // a job that was not started is not kept
                if (pending != null && !recorded) history?.discard(pending)
                WorkService.end(token)
            }
        }
    }

    /**
     * Cancels the job that is being sent, as long as the start command has not gone to the
     * printer: the upload stops, or the uploaded file is removed again, and nothing is printed.
     * A print that has been started is not affected.
     */
    fun cancelSend() {
        cancelSend.set(true)
        // Shown at once: the printer can take a while to confirm a file it has just received,
        // and the upload only ends after that.
        mutableState.update { state ->
            val send = state.send
            if (send?.phase == SendPhase.UPLOADING) state.copy(send = send.copy(cancelling = true)) else state
        }
    }

    /** Forgets the result of the last job. */
    fun clearSend() {
        mutableState.update { if (it.send?.inProgress == true) it else it.copy(send = null) }
    }

    companion object {
        private const val CLOSE_DELAY_MS = 120_000L

        /**
         * Whether printers are searched for on a network interface with these properties: the
         * search request goes out there, and the announcements of the printers are asked for.
         *
         * The local network is on the adapters for Wi-Fi, cable and USB: they are up, take
         * multicast and have a private IPv4 address. The interface of a tunnel (point-to-point,
         * as that of a VPN) can have all of that too, but what is sent there travels to the
         * other end of the tunnel, which is not the local network.
         */
        internal fun searchesOn(up: Boolean, loopback: Boolean, multicast: Boolean, pointToPoint: Boolean, addresses: List<InetAddress>): Boolean =
            up && !loopback && multicast && !pointToPoint && addresses.any { it is Inet4Address && LanGuard.isLocal(it) }
    }
}
