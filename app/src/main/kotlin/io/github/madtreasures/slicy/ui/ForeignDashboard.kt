package io.github.madtreasures.slicy.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.foreign.ForeignFailure
import io.github.madtreasures.slicy.core.foreign.ForeignJob
import io.github.madtreasures.slicy.core.foreign.ForeignProblem
import io.github.madtreasures.slicy.core.foreign.extractForeign
import io.github.madtreasures.slicy.core.foreign.fetchForeign
import io.github.madtreasures.slicy.core.foreign.jobPlate
import io.github.madtreasures.slicy.core.foreign.loadForeignPaths
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun PrintersState.foreignJob(display: JobDisplay): ForeignJob? {
    if (!isOnline || !display.missing || display.loading) return null
    val printer = active ?: return null
    return with(status) {
        ForeignJob(printer.id, printer.serial, jobId.trim(), jobName.trim(), gcodeFile.trim(), jobPlate ?: 1)
            .takeIf { it.matches(this) }
    }
}

internal val EngineState.availableForPreview: Boolean
    get() = status == EngineStatus.READY && busy == null && paint == null && pendingImport == null && pendingStep == null

private fun EngineState.printBed(printers: PrintersState): Bed {
    val printer = printers.active ?: return Bed.DEFAULT
    val code = printers.status.model.takeIf { it.known }?.code ?: printer.resolvedModel.code
    val model = catalog.printerModelById(code) ?: catalog.printerModelBySerial(printer.serial) ?: return Bed.DEFAULT
    val size = model.bed
    return Bed.DEFAULT.copy(min = size.min, max = Point2(size.min.x + size.width, size.min.y + size.depth), height = size.height)
}

/** Remember only one job. A layer update does not restart the transfer or reset the viewing angle. */
internal class ForeignDashboard : ViewModel() {
    val cache = ForeignCache(viewModelScope)
}

@Composable
internal fun foreignPreview(
    printers: PrinterRepository,
    state: PrintersState,
    engine: EngineState,
    job: ForeignJob?,
    visible: Boolean,
): ForeignPreview? {
    val cache = viewModel<ForeignDashboard>().cache
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val allowed = visible && engine.availableForPreview && state.send?.inProgress != true
    val connection = state.connectionId
    val bed = if (job != null) engine.printBed(state) else Bed.DEFAULT

    // Stop immediately on pause, even when the window has stopped producing frames.
    DisposableEffect(cache, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            cache.foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            cache.foreground = false
        }
    }
    SideEffect {
        cache.update(job, connection, allowed) { target, approved, publish ->
            loadPreview(app, printers, connection, target, approved, bed, publish)
        }
    }
    // Never lend the GL view to a replacement print while waiting for the effect above.
    return cache.current?.takeIf { it.job == job && it.connection == connection }
}

internal typealias PreviewLoader = suspend (ForeignJob, Boolean, (ForeignState) -> Unit) -> JobSceneState.Ready

/** All decisions on the main thread. Work from a retiring viewer cannot affect its successor. */
internal class ForeignCache(private val scope: CoroutineScope, private val retentionMs: Long = 30_000L) {
    var current by mutableStateOf<ForeignPreview?>(null)
        private set
    private var allowed = false
    var foreground = false
        set(value) {
            field = value
            current?.enable(value && allowed)
        }

    fun update(job: ForeignJob?, connection: Long, allowed: Boolean, load: PreviewLoader) {
        this.allowed = allowed
        val old = current
        if (old?.job != job || old != null && old.connection != connection) {
            old?.close()
            current = job?.let { ForeignPreview(scope, it, connection, retentionMs) }
        }
        current?.let {
            it.load = load
            it.enable(foreground && allowed)
        }
    }
}

internal class ForeignPreview(
    private val scope: CoroutineScope,
    val job: ForeignJob,
    val connection: Long,
    private val retentionMs: Long,
) {
    lateinit var load: PreviewLoader
    var state by mutableStateOf(ForeignState())
        private set
    private var active = false
    private var approved = false
    private var reading: Job? = null
    private var expiry: Job? = null

    fun enable(visible: Boolean) {
        if (visible == active) return
        active = visible
        if (active) {
            expiry?.cancel()
            if (state.stage == ForeignStage.FETCH) start()
        } else {
            if (reading?.isActive == true) {
                reading?.cancel()
                state = ForeignState()
            }
            if (state.scene != null) expiry = scope.launch {
                delay(retentionMs)
                state = ForeignState()
            }
        }
    }

    fun close() {
        active = false
        expiry?.cancel()
        reading?.cancel()
        state = ForeignState()
    }

    fun cancel() {
        reading?.cancel()
        state = ForeignState(ForeignStage.CANCELLED)
    }

    fun retry() {
        if (state.stage == ForeignStage.CONFIRM) approved = true
        state = ForeignState()
        if (active) start()
    }

    private fun start() {
        reading?.cancel()
        reading = scope.launch {
            val attempt = this
            val result = try {
                val scene = load(job, approved) { progress ->
                    scope.launch { if (attempt.isActive) state = progress }
                }
                ForeignState(ForeignStage.READY, scene = scene)
            } catch (e: ForeignFailure) {
                ForeignState(e.problem.stage(), bytes = e.bytes)
            } catch (_: CancellationException) {
                ForeignState(ForeignStage.CANCELLED)
            } catch (_: IOException) {
                ForeignState(ForeignStage.TRANSFER)
            } catch (_: Exception) {
                ForeignState(ForeignStage.BROKEN)
            } catch (_: OutOfMemoryError) {
                ForeignState(ForeignStage.TOO_LARGE)
            }
            ensureActive()
            state = result
        }
    }

    private fun ForeignProblem.stage() = when (this) {
        ForeignProblem.MISSING -> ForeignStage.MISSING
        ForeignProblem.CONFIRM -> ForeignStage.CONFIRM
        ForeignProblem.STORAGE -> ForeignStage.STORAGE
        ForeignProblem.TOO_LARGE -> ForeignStage.TOO_LARGE
        ForeignProblem.BROKEN -> ForeignStage.BROKEN
        ForeignProblem.TRANSFER -> ForeignStage.TRANSFER
    }
}

// An interrupted FTPS read can still be winding down when a new screen requests another print.
private val fileLock = Mutex()

private suspend fun loadPreview(
    app: Context,
    printers: PrinterRepository,
    connection: Long,
    job: ForeignJob,
    approved: Boolean,
    bed: Bed,
    publish: (ForeignState) -> Unit,
): JobSceneState.Ready = withContext(Dispatchers.IO) {
    fileLock.withLock {
        val session = printers.foreignSession(job.printerId, connection) ?: throw ForeignFailure(ForeignProblem.TRANSFER)
        val directory = File(app.cacheDir, "dashboard")
        if (!directory.deleteRecursively() || !directory.mkdirs()) throw ForeignFailure(ForeignProblem.STORAGE)
        try {
            var previous = ForeignState()
            fun report(value: ForeignState) {
                if (value != previous) {
                    previous = value
                    publish(value)
                }
            }

            val file = fetchForeign(session, job, directory, approved) { report(ForeignState(ForeignStage.FETCH, it)) }
            ensureActive()
            var extracting = ForeignState(ForeignStage.EXTRACT)
            report(extracting)
            val gcode = extractForeign(file, job.plate, thumbnail = {
                extracting = extracting.copy(thumbnail = it)
                report(extracting)
            }) { report(extracting.copy(percent = it)) }
            ensureActive()
            val reading = extracting.copy(stage = ForeignStage.READ)
            report(reading)
            val paths = loadForeignPaths(app, gcode) { report(reading.copy(percent = it)) }
            ensureActive()
            JobSceneState.toolpaths(paths, bed = bed)
        } finally {
            directory.deleteRecursively()
        }
    }
}
