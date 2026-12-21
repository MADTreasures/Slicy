package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.Format
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.core.SliceOutcome
import io.github.madtreasures.slicy.engine.Point2
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The history as the screen sees it. */
data class HistoryState(
    /** false until the records have been read */
    val loaded: Boolean = false,
    /** newest first */
    val jobs: List<JobEntry> = emptyList(),
    /**
     * Folders of jobs whose records cannot be read (damaged, or written by a later version of the
     * app): not in [jobs], they stay until the history is cleared.
     */
    val unreadable: Int = 0,
) {
    fun job(id: String): JobEntry? = jobs.firstOrNull { it.record.id == id }
}

/**
 * What the history keeps of a job besides what sending it tells: its name, its plate, what the
 * slicer estimated, and the plate in 3D.
 */
class JobDetails(
    val name: String,
    /** the plate of the print file that is started (counted from 1) */
    val plate: Int,
    val estimate: JobEstimate,
    /** the plate for the snapshot; null if there is none */
    val snapshot: SnapshotSource? = null,
    /** the job of the history that this one sends again: its picture and snapshots are taken over */
    val earlier: JobEntry? = null,
    /** The other printable plates in the same file, by their numbers in the file (from 1). */
    val otherSnapshots: Map<Int, SnapshotSource> = emptyMap(),
) {
    companion object {
        private const val GREY = 0xFF808080.toInt()

        /** The plate chosen for printing, which can differ from the one open in the editor. */
        fun of(state: EngineState, outcome: SliceOutcome): JobDetails {
            val result = outcome.result
            val filaments = state.catalog.projectFilaments
            val colors = IntArray(filaments.size) { Format.parseColor(filaments[it].color) }
            fun source(slice: SliceOutcome) = snapshotOf(
                state.scene, state.meshes, colors, slice.layerHeights, slice.result.height.toFloat(), slice.plateIndex + 1, slice.runAreas,
            )
            return JobDetails(
                name = outcome.jobName,
                plate = outcome.plateIndex + 1,
                estimate = JobEstimate(
                    timeSeconds = result.timeSeconds,
                    weightGrams = result.weightGrams,
                    lengthMeters = result.lengthMeters,
                    layers = result.layers,
                    height = result.height,
                    filaments = result.filaments.map {
                        JobFilamentUse(it.index, it.preset, it.type, it.id, it.color, it.extruder, it.usedGrams, it.usedMeters)
                    },
                    filamentCount = filaments.size,
                    printerModelId = result.printerModelId,
                    printerModelName = result.printerModel,
                    nozzleDiameter = result.nozzleDiameter,
                    fileSize = result.size,
                    nozzleGrouping = result.nozzleGrouping,
                ),
                snapshot = source(outcome),
                otherSnapshots = buildMap {
                    for ((index, other) in state.slices) {
                        if (index == outcome.plateIndex || index != other.plateIndex || !other.result.printable || other.file != outcome.file) continue
                        source(other)?.let { put(index + 1, it) }
                    }
                },
            )
        }

        /**
         * The plate as a snapshot is written from: the arrays of the engine are taken as they are,
         * one mesh after the other while the file is written. Null if there is nothing to write.
         * [runAreas]: those of the runs of [layerZ] for a job printed object after object (see
         * [SnapshotHeader.runAreas]); left out if they do not fit the layers.
         */
        fun snapshotOf(
            scene: Scene,
            meshes: List<ObjectMesh>,
            colors: IntArray,
            layerZ: FloatArray?,
            height: Float,
            plate: Int,
            runAreas: FloatArray? = null,
        ): SnapshotSource? {
            if (scene.objects.isEmpty() || meshes.size != scene.objects.size) return null
            val bed = scene.bed
            fun flat(points: List<Point2>): FloatArray = FloatArray(points.size * 2) { i -> (if (i % 2 == 0) points[i / 2].x else points[i / 2].y).toFloat() }
            // Each object contributes one mesh, however many of its copies lie on this plate.
            // Instance matrices already give coordinates relative to their own plate.
            val data = ArrayList<SnapshotMesh>()
            val copies = ArrayList<SnapshotCopy>()
            scene.objects.forEachIndexed { i, obj ->
                val instances = obj.instances.filter { it.plate == plate - 1 }
                if (instances.isEmpty()) return@forEachIndexed
                val mesh = data.size
                val body = meshes[i].data
                data.add(SnapshotMesh(body.positions, body.indices, body.parts))
                val color = colors.getOrElse(obj.filament - 1) { GREY }
                for (instance in instances) copies.add(SnapshotCopy(mesh, obj.filament, color, instance.matrix.copyOf()))
            }
            if (copies.isEmpty()) return null
            val header = SnapshotHeader(
                plate = plate,
                bed = SnapshotBed(
                    minX = bed.min.x.toFloat(),
                    minY = bed.min.y.toFloat(),
                    maxX = bed.max.x.toFloat(),
                    maxY = bed.max.y.toFloat(),
                    height = bed.height.toFloat(),
                    area = flat(bed.area),
                    extruderAreas = bed.extruderAreas.map { flat(it) },
                    extruderHeights = FloatArray(bed.extruderHeights.size) { bed.extruderHeights[it].toFloat() },
                    exclude = flat(bed.exclude),
                ),
                layerHeights = layerZ?.copyOf() ?: FloatArray(0),
                totalHeight = height,
                filamentColors = colors.copyOf(),
                meshCount = data.size,
                copyCount = copies.size,
                runAreas = runAreas?.takeIf { layerZ != null && it.size == 4 * layerRuns(layerZ).size }?.copyOf() ?: FloatArray(0),
            )
            val sizes = data.map { Triple(it.positions.size / 3, it.indices.size, it.parts.size / 3) }
            return SnapshotSource(header, mesh = data::get, copies = copies, byteSize = JobSnapshot.sizeOf(header, sizes, copies.size))
        }
    }
}

/** A job that is being sent: its files are secured while it is uploaded (see [JobHistory.prepare]). */
class PendingJob internal constructor(internal val id: String) {
    /** set on the history's thread; null if the job could not be started in the store */
    internal var staged: JobStore.Staged? = null
}

/**
 * The jobs that were sent: kept in [JobStore], followed by what the printers report ([JobTracker]).
 * All work with the files happens on one thread of its own; [state] changes there.
 */
class JobHistory(root: File, limits: JobStore.Limits = JobStore.Limits(), private val clock: () -> Long = System::currentTimeMillis) {
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "slicy-history").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val store = JobStore(root, limits)

    private val mutableState = MutableStateFlow(HistoryState())
    val state: StateFlow<HistoryState> get() = mutableState

    private val unsavedJobs = Channel<Unit>(Channel.CONFLATED)

    /**
     * A job was started on a printer, but the history could not keep it (the phone's storage is
     * full, say): told once, to whoever listens then.
     */
    val unsaved: Flow<Unit> = unsavedJobs.receiveAsFlow()

    // only touched on the history's thread:
    /** What each printer reported last (by serial number), on the connection it is on. */
    private val lastStatus = HashMap<String, PrinterStatus>()

    /** The job that each printer was seen working on (by serial number), on the connection it is on. */
    private val busy = HashMap<String, String>()

    /** Allow a short interruption, e.g. when backgrounding the app during a long pause. */
    private val reconnectUntil = HashMap<String, Long>()

    /** Marks open jobs unknown once they cannot be running anymore. */
    private var expiry: Job? = null

    init {
        scope.launch {
            publish(runCatching { store.load() }.getOrDefault(emptyList()))
            // jobs that cannot be running anymore were not seen to end
            expire()
        }
    }

    private fun publish(jobs: List<JobEntry>) {
        mutableState.value = HistoryState(loaded = true, jobs = jobs, unreadable = store.unreadableCount)
        scheduleExpiry(jobs)
    }

    private fun change(record: JobRecord) {
        runCatching { publish(store.update(record)) }
    }

    /** A name alone is ambiguous past the estimate. An explicit live ID is conclusive. */
    private fun JobRecord.confirmedBusy(): Boolean {
        val status = lastStatus[printer.serial] ?: return false
        return outcome.open && busy[printer.serial] == id && status.isPrinting && JobTracker.sameId(this, status)
    }

    /** Open jobs that cannot be running anymore at [now] were not seen to end: their outcome is unknown. */
    private fun expire(now: Long = clock(), timer: Boolean = false) {
        var jobs: List<JobEntry>? = null
        for (entry in store.jobs) {
            val record = entry.record
            val outcome = JobTracker.expired(record, now) ?: continue
            if (record.confirmedBusy() || now <= (reconnectUntil[record.printer.serial] ?: Long.MIN_VALUE)) continue
            val expired = record.copy(outcome = outcome, outcomeAt = now, expired = true)
            jobs = runCatching { store.update(expired) }.getOrNull() ?: jobs
        }
        if (jobs != null) publish(jobs)
        // An early wake (e.g. the clock moved back) must not lose the next deadline.
        else if (timer) scheduleExpiry(store.jobs)
    }

    /** Wakes up when the first open job cannot be running anymore: the list shows it while the app runs. */
    private fun scheduleExpiry(jobs: List<JobEntry>) {
        expiry?.cancel()
        expiry = null
        val due = jobs.asSequence().map { it.record }
            .filter { it.outcome.open && !it.confirmedBusy() }
            .minOfOrNull { maxOf(JobTracker.plausibleUntil(it), reconnectUntil[it.printer.serial] ?: Long.MIN_VALUE) }
            ?: return
        expiry = scope.launch {
            delay((due - clock() + 1).coerceAtLeast(MIN_WAIT_MS))
            expire(timer = true)
        }
    }

    /** Waits until all that was asked of the history before is done. */
    suspend fun idle() {
        withContext(dispatcher) {}
    }

    /**
     * A job is about to be sent: its print file is secured on the history's thread while it is
     * uploaded, as the app removes the file when the plate changes and writes the next one to the
     * same place. A job that repeats [earlier] secures its picture and snapshots as well. Then
     * [recordSent] once the printer has started it, or [discard].
     */
    fun prepare(printFile: File, earlier: JobEntry? = null): PendingJob {
        val pending = PendingJob(newId(clock()))
        scope.launch { pending.staged = runCatching { store.begin(pending.id, printFile, earlier) }.getOrNull() }
        return pending
    }

    /** The job of [pending] was not started: what was secured for it goes. */
    fun discard(pending: PendingJob) {
        scope.launch { pending.staged?.let { store.abandon(it) } }
    }

    /**
     * A job was started on a printer: it goes into the history, on the history's own thread.
     *
     * @param fileName the name of the file on the printer
     * @param jobId the number the job was started under
     */
    fun recordSent(pending: PendingJob, details: JobDetails, printer: JobPrinter, fileName: String, jobId: String) {
        val now = clock()
        scope.launch {
            val staged = pending.staged ?: run {
                unsavedJobs.trySend(Unit)
                return@launch
            }
            val record = JobRecord(
                id = pending.id,
                name = details.name,
                sentAt = now,
                printer = printer,
                plate = details.plate,
                estimate = details.estimate,
                fileName = fileName,
                jobId = jobId,
            )
            // the printer has moved on to this job: how the ones before ended was not seen
            for (entry in store.jobs) {
                val old = entry.record
                if (old.outcome.open && old.printer.serial == printer.serial) change(old.copy(outcome = JobOutcome.UNKNOWN, outcomeAt = now))
            }
            busy.remove(printer.serial)
            reconnectUntil.remove(printer.serial)
            val snapshot = details.snapshot?.let { source -> { file: File -> JobSnapshot.write(file, source) } }
            runCatching { publish(store.complete(staged, record, snapshot, details.otherSnapshots)) }.onFailure { unsavedJobs.trySend(Unit) }
            // the printer may have reported the new job before it was in the history
            lastStatus[printer.serial]?.let { follow(printer.serial, it, now) }
        }
    }

    /** A job was started on a printer: [prepare] and [recordSent] in one, for a file that stays where it is. */
    fun recordSent(details: JobDetails, printer: JobPrinter, printFile: File, fileName: String, jobId: String) {
        recordSent(prepare(printFile, details.earlier), details, printer, fileName, jobId)
    }

    /** What the printer with [serial] reports, on the connection the app has to it. */
    fun onStatus(serial: String, status: PrinterStatus) {
        if (serial.isEmpty() || status.gcodeState.isEmpty()) return
        // the time it came: the history's thread may get to it a moment later
        val now = clock()
        scope.launch {
            // An exact ID can still identify a busy job or its end beyond the time estimate.
            follow(serial, status, now)
            expire(now)
        }
    }

    /**
     * The connection to the printer with [serial] is gone: what it reports next comes after a gap,
     * in which a job may have ended unseen.
     */
    fun onLinkLost(serial: String) {
        val now = clock()
        scope.launch {
            val record = store.jobs.firstOrNull { it.record.printer.serial == serial }?.record
            val wasConfirmed = record?.confirmedBusy() == true
            lastStatus.remove(serial)
            busy.remove(serial)
            if (wasConfirmed) {
                reconnectUntil[serial] = now + JobTracker.GRACE_MS
                scheduleExpiry(store.jobs)
            }
        }
    }

    /** Only the newest job of the printer is followed: while it is open, and for a moment after its end. */
    private fun follow(serial: String, status: PrinterStatus, now: Long) {
        val record = store.jobs.firstOrNull { it.record.printer.serial == serial }?.record
        val wasConfirmed = record?.confirmedBusy() == true
        val reconnected = reconnectUntil.remove(serial) != null
        lastStatus[serial] = status
        if (record == null) return
        val next = JobTracker.next(record, status, now, live = busy[serial] == record.id)
        // the printer works on the job: how it ends, the app sees
        if (status.isPrinting && next.outcome == JobOutcome.PRINTING) busy[serial] = record.id
        if (next != record) change(next)
        // A report may change the timer without changing anything on disk.
        else if (reconnected || wasConfirmed != next.confirmedBusy()) scheduleExpiry(store.jobs)
    }

    /**
     * The app tells the printer with [serial] to stop: the job that [status] (its last report) shows
     * it working on was cancelled if it ends soon after. Without a connection ([online] false) the
     * command reaches nothing, and the last report may be old: then it is about no job.
     */
    fun onStopRequested(serial: String, status: PrinterStatus, online: Boolean) {
        if (!online || !status.isPrinting) return
        val now = clock()
        scope.launch {
            val entry = JobTracker.current(store.jobs, serial, status, now)?.takeIf { it.record.outcome.open } ?: return@launch
            change(entry.record.copy(stopRequestedAt = now))
        }
    }

    fun delete(id: String) {
        scope.launch { runCatching { publish(store.delete(id)) } }
    }

    fun clear() {
        scope.launch { runCatching { publish(store.clear()) } }
    }

    /** The time of the last id handed out: no two jobs get the same one, even when sent within a millisecond. */
    private val lastId = AtomicLong()

    /** The time it was sent and a random number, so that it sorts by time and does not repeat after a restart. */
    private fun newId(now: Long): String {
        val time = lastId.updateAndGet { maxOf(it + 1, now) }
        return String.format(Locale.ROOT, "%013d-%04x", time, ThreadLocalRandom.current().nextInt(0x10000))
    }

    private companion object {
        /** The timer of [expire] never wakes up more often than this, whatever the clock does. */
        const val MIN_WAIT_MS = 1_000L
    }
}
