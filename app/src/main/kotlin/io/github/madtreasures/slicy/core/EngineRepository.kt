package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.history.runAreasOf
import io.github.madtreasures.slicy.core.step.StepClient
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.ImportInfo
import io.github.madtreasures.slicy.engine.ImportOptions
import io.github.madtreasures.slicy.engine.MeshData
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintKinds
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.PrinterModel
import io.github.madtreasures.slicy.engine.ProgressListener
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SettingInfo
import io.github.madtreasures.slicy.engine.SettingsLayout
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.StepOptions
import io.github.madtreasures.slicy.engine.StepReport
import io.github.madtreasures.slicy.engine.SupportEnforcers
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.engine.Vec3
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class EngineStatus { STARTING, READY, FAILED }

enum class BusyKind { STARTING, OPENING, IMPORTING, ARRANGING, SLICING, WORKING, STEP, WRITING }

/** A running task of the engine. [percent] is -1 while unknown. */
data class Busy(val kind: BusyKind, val percent: Int = -1, val message: String = "", val cancelling: Boolean = false)

/** The triangles of an object. [id] changes whenever the geometry, colours or marks change. */
class ObjectMesh(val id: Long, val data: MeshData, val marks: PaintSurface? = null)

/** A sliced plate: the print file and what the engine says about it. */
class SliceOutcome(
    /** Its size is 0 as long as the plate is in no file that may be saved or sent. */
    val result: SliceResult,
    /** null if the tool paths did not fit into memory; the print file is fine nevertheless */
    val toolpaths: ToolpathData?,
    val file: File,
    val jobName: String,
    /** Shared by all plates of a slicing run. Selecting a plate does not start another run. */
    val serial: Long,
    val plateIndex: Int = 0,
    /** History needs the heights even after another plate has taken over the preview. */
    val layerHeights: FloatArray? = toolpaths?.layerZ,
    /** For a plate printed object after object, where each run of [layerHeights] lies (see [runAreasOf]). */
    val runAreas: FloatArray? = toolpaths?.let(::runAreasOf),
)

/**
 * A file that was read and waits for the user's decision how to put it onto the plate. [plateIsEmpty]: there are no
 * objects yet; [targetIsEmpty]: none on the plate that the import goes to.
 */
class PendingImport(val info: ImportInfo, val file: ImportedFile, val plateIsEmpty: Boolean, val targetIsEmpty: Boolean = plateIsEmpty) {
    /** How many pauses, filament changes and G-codes that the file plans at layers the import with [options] leaves out. */
    fun lostLayerChanges(options: ImportOptions): Int = info.lostLayerChanges(options, targetIsEmpty)
}

sealed interface Notice {
    /** A short remark. */
    class Message(val textRes: Int, val args: List<Any> = emptyList()) : Notice

    /**
     * Something went wrong and the user should read why.
     * @param infoRes a text that explains [detail] and waits behind its info symbol, or 0
     */
    class Failure(val titleRes: Int, val detail: String, val infoRes: Int = 0) : Notice
}

/** A file that has been sliced already was opened: it holds no model. */
private class PrintFileException : IOException("a print file holds no model")

data class EngineState(
    val status: EngineStatus = EngineStatus.STARTING,
    val startError: String = "",
    val catalog: Catalog = Catalog.EMPTY,
    val scene: Scene = Scene.EMPTY,
    /** parallel to the objects of [scene] */
    val meshes: List<ObjectMesh> = emptyList(),
    val selectedObject: Int = -1,
    val selectedInstance: Int = 0,
    val busy: Busy? = Busy(BusyKind.STARTING),
    val pendingImport: PendingImport? = null,
    val slice: SliceOutcome? = null,
    /** name of the first file on the plate, without extension */
    val projectName: String = "",
    /** counts up whenever presets or settings may have changed */
    val settingsVersion: Int = 0,
    /** Valid slices, indexed by their 0-based project plate. Only [slice] holds full tool paths. */
    val slices: Map<Int, SliceOutcome> = emptyMap(),
    /** Copies that did not fit when increasing the number on this plate. */
    val pendingCopies: Int = 0,
    val paint: Painting? = null,
    /** The original CAD file stays in private cache until the quality dialog is resolved. */
    val pendingStep: ImportedFile? = null,
)

/**
 * The slicer as the user interface sees it: one observable state, and operations that change it.
 * All work happens on the engine's own thread; the state is updated when an operation is done.
 */
class EngineRepository internal constructor(
    private val app: Application,
    private val prefs: Prefs,
    private val stepClientFactory: () -> StepClient,
) {
    constructor(app: Application, prefs: Prefs) : this(app, prefs, { StepClient(app) })

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> get() = mutableState

    private val noticeChannel = Channel<Notice>(Channel.BUFFERED)
    val notices: Flow<Notice> = noticeChannel.receiveAsFlow()

    private val incoming = ArrayDeque<Uri>()
    @Volatile private var stepClient: StepClient? = null
    private val paintQueue = PaintQueue()
    private var finishAfterEdits: Boolean? = null
    private val meshIds = AtomicLong()
    private var sliceSerial = 0L
    private var overflowObject = -1
    private var started = false
    // Accessed only on the engine thread, like the nozzle inventory itself.
    private var hotends = HotendSettings()
    // The print file holds the G-code of all valid plates, but the model of before the last edits
    // (see change()). Written only on the engine thread; read on the main thread to name the task that writes it.
    @Volatile
    private var staleModel = false

    private val outputFile: File get() = File(File(app.filesDir, "output"), "plate.gcode.3mf")
    private val stagingFile: File get() = File(outputFile.parentFile, "pending.gcode.3mf")

    private class Snapshot(
        val scene: Scene,
        val meshes: List<ObjectMesh>,
        val catalog: Catalog,
        val selections: Selections?,
        val failure: Throwable?,
    )

    // --- start ----------------------------------------------------------------------------------

    fun start() {
        if (started) return
        started = true
        scope.launch {
            try {
                val resources = withContext(Dispatchers.IO) {
                    ImportFiles.clearCache(app)
                    outputFile.delete()
                    stagingFile.delete()
                    ResourceInstaller.install(app)
                }
                val saved = prefs.selections
                val language = engineLanguage()
                val snapshot = SlicerEngine.run {
                    if (!isInitialized) initialize(resources, File(app.filesDir, "engine/data"), language)
                    hotends = HotendSettings(saved.hotends)
                    val restored = restoreProfile(saved, hotends)
                    takeSnapshot(emptyList(), { true }, persist = !restored, failure = null)
                }
                // Replace stale names once, so the next launch needs no warning.
                snapshot.selections?.let {
                    prefs.selections = it
                    profileFallback()
                }
                mutableState.update {
                    it.copy(status = EngineStatus.READY, catalog = snapshot.catalog, scene = snapshot.scene, meshes = snapshot.meshes, busy = null)
                }
                pump()
            } catch (e: Throwable) {
                mutableState.update { it.copy(status = EngineStatus.FAILED, startError = describe(e), busy = null) }
            }
        }
    }

    private fun engineLanguage(): String {
        val locales = app.resources.configuration.locales
        val language = if (locales.isEmpty) "en" else locales[0].language
        return if (language == "de") "de" else "en"
    }

    /** The language of the device or of the app has been changed. */
    fun onLanguageChanged() {
        if (mutableState.value.status != EngineStatus.READY) return
        val language = engineLanguage()
        scope.launch {
            runCatching {
                val catalog = SlicerEngine.run {
                    setLanguage(language)
                    catalog()
                }
                mutableState.update { it.copy(catalog = catalog, settingsVersion = it.settingsVersion + 1) }
            }
        }
    }

    private fun profileFallback() {
        notify(Notice.Failure(R.string.tab_profile, app.getString(R.string.profile_restored_default), R.string.profile_restored_default_info))
    }

    // --- plumbing -------------------------------------------------------------------------------

    private fun EngineSession.takeSnapshot(old: List<ObjectMesh>, reload: (Int) -> Boolean, persist: Boolean, failure: Throwable?): Snapshot {
        val scene = scene()
        val reuse = failure == null && old.size <= scene.objects.size
        val meshes = scene.objects.indices.map { index ->
            val previous = if (reuse && !reload(index)) old.getOrNull(index) else null
            previous ?: ObjectMesh(
                meshIds.incrementAndGet(),
                try {
                    objectMesh(index)
                } catch (e: Throwable) {
                    MeshData(FloatArray(0), IntArray(0), IntArray(0)) // too large to show; it can still be sliced
                },
                objectMarks(index, scene.objects[index].paint),
            )
        }
        val catalog = catalog()
        return Snapshot(scene, meshes, catalog, if (persist) readSelections(catalog) else null, failure)
    }

    /** Colors already live in objectMesh(). Load just the additional overlays, once per mesh. */
    private fun EngineSession.objectMarks(index: Int, paint: PaintKinds): PaintSurface? {
        val kind = when {
            paint.support && paint.seam -> null
            paint.support -> PaintKind.SUPPORT
            paint.seam -> PaintKind.SEAM
            else -> return null
        }
        return try {
            PaintSurface().updated(objectPaint(index, kind), includeColors = false)
        } catch (e: EngineException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** Reads back what is selected in the engine, so that exactly this can be restored at the next start. */
    private fun EngineSession.readSelections(catalog: Catalog): Selections {
        val process = if (!catalog.processModified) emptyMap() else
            describeSettings(EngineSession.SCOPE_PROCESS, PROCESS_KEYS).filter { it.modified }.associate { it.key to it.value }
        val filaments = catalog.projectFilaments.mapIndexed { index, filament ->
            if (!filament.modified) emptyMap() else
                describeSettings(EngineSession.filamentScope(index), FILAMENT_KEYS).filter { it.modified }.associate { it.key to it.value }
        }
        return Selections(
            printer = catalog.printer,
            printerModelId = catalog.printerModelId,
            nozzle = catalog.currentPrinter?.nozzle.orEmpty(),
            hotends = hotends.choices,
            process = catalog.process,
            bedType = catalog.bedType,
            nozzleTypes = catalog.extruders.filter { it.nozzleType.isNotEmpty() }.associate { it.index to it.nozzleType },
            filaments = catalog.projectFilaments.map { FilamentChoice(it.preset, it.color, it.extruder) },
            processOverrides = process,
            filamentOverrides = filaments,
        )
    }

    private fun apply(snapshot: Snapshot, slices: Map<Int, SliceOutcome>) {
        snapshot.selections?.let {
            // Opening plain geometry does not count as editing the initial profile.
            if (!prefs.profileUntouched || mutableState.value.catalog != snapshot.catalog) prefs.selections = it
        }
        mutableState.update { old ->
            old.copy(
                scene = snapshot.scene,
                meshes = snapshot.meshes,
                catalog = snapshot.catalog,
                slice = slices[snapshot.scene.currentPlate],
                slices = slices,
                pendingCopies = 0,
                paint = null,
                projectName = if (snapshot.scene.isEmpty) "" else old.projectName,
                settingsVersion = old.settingsVersion + 1,
            ).selectCopy(if (snapshot.scene.currentPlate == old.scene.currentPlate) old.selectedObject else -1, old.selectedInstance)
        }
    }

    /**
     * Runs [block] on the engine thread and takes over the resulting plate. Also when the block
     * fails: the engine may have changed something before it gave up.
     */
    private suspend fun change(
        reload: (Int) -> Boolean = { false },
        removed: Int = -1,
        persist: Boolean = false,
        selectOnly: Boolean = false,
        removedPlate: Int = -1,
        slicing: Slicing? = null,
        block: EngineSession.() -> Unit,
    ) {
        val before = mutableState.value
        val old = before.meshes.let { list -> if (removed in list.indices) list.filterIndexed { i, _ -> i != removed } else list }
        var archiveError: Throwable? = null
        val (snapshot, slices) = SlicerEngine.run {
            val failure = try {
                block()
                null
            } catch (e: Throwable) {
                e
            }
            // Even a failed slice cannot have changed the object meshes. In particular, avoid
            // allocating all of them again after cancellation or an out-of-memory error.
            val snapshot = if (slicing != null || selectOnly) Snapshot(scene(), old, catalog(), null, failure)
            else takeSnapshot(old, reload, persist, failure)
            val scene = snapshot.scene
            val output = outputFile
            val stale = staleModel
            fun cancelled() = slicing != null && isCancelling()
            fun reusable() = !stale && (selectOnly || cancelled()) && scene.matchesArchive(before.slices, output.length())
            // The file also holds the model of every plate, and writing it takes seconds for large
            // plates. But it is saved or sent only from a plate with a result. While another plate is
            // on the screen, an edit of the plates that leaves every slice valid therefore keeps the
            // file as it is: from then on the results count as not in a file (size 0), so that
            // nothing saves or sends the older model, until the file is written. That happens as soon
            // as a plate with a result is on the screen again, and with every slice. A change of the
            // profile (persist) does not wait: it can be made with the send screen still open.
            fun postponable() = slicing == null && !persist && !scene.showsResult() &&
                scene.matchesArchive(before.slices, output.length(), sized = !stale)
            var postponed = false
            // A cancel does not take away what was sliced before it: that is written like the result
            // of a whole run. Only where the file cannot be written it stays behind what is sliced.
            var behind = false
            val size = try {
                when {
                    reusable() -> output.length()
                    postponable() -> {
                        postponed = true
                        0L
                    }
                    else -> updateArchive(scene, slicing, failure)
                }
            } catch (e: Throwable) {
                archiveError = e
                when {
                    // The printer file may have been ready before we were asked to cancel the export.
                    reusable() -> output.length()
                    // The cancel stopped the writing itself, or what was sliced before the cancel could
                    // not be written. The file of before stays if all that it holds is still valid.
                    cancelled() -> {
                        behind = true
                        if (!stale && scene.keepsArchive(before.slices, output.length())) {
                            output.length()
                        } else {
                            output.delete()
                            0L
                        }
                    }
                    else -> {
                        output.delete()
                        0L
                    }
                }
            } finally {
                stagingFile.delete()
            }
            staleModel = postponed
            val name = before.projectName.ifBlank { app.getString(R.string.app_name) }
            val dropped = if (scene.plates.size < before.scene.plates.size) removedPlate else -1
            val previous = when {
                dropped < 0 && scene.plates.size < before.scene.plates.size -> emptyMap()
                slicing?.all == false && failure == null && !isCancelling() -> before.slices - scene.currentPlate
                else -> before.slices
            }
            if (slicing != null && failure == null && !isCancelling()) sliceSerial++
            val outcomes = try {
                scene.sliceOutcomes(previous, dropped, output, size, name, sliceSerial, behind) { plate ->
                    previewPaths(plate, slicing)
                }
            } finally {
                if (slicing != null) releaseToolpaths()
            }
            snapshot to outcomes
        }
        apply(snapshot, slices)
        snapshot.failure?.let { throw it }
        archiveError?.let { throw it }
        if (slicing != null && mutableState.value.busy?.cancelling == true) throw EngineException(EngineException.CANCELED, "")
    }

    /** Starts a task unless another one is running. Returns false if it was not started. */
    private fun task(kind: BusyKind, finishingPaint: Boolean = false, block: suspend () -> Unit): Boolean {
        val current = mutableState.value
        if (current.status != EngineStatus.READY || current.busy != null) return false
        if (current.paint != null && !finishingPaint) return false
        mutableState.update { it.copy(busy = Busy(kind)) }
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                report(e)
            } finally {
                mutableState.update { it.copy(busy = null) }
                pump()
            }
        }
        return true
    }

    private fun progress(percent: Int, message: String) {
        mutableState.update { state ->
            val busy = state.busy ?: return@update state
            if (busy.percent == percent && busy.message == message) state else state.copy(busy = busy.copy(percent = percent, message = message))
        }
    }

    private fun notify(notice: Notice) {
        noticeChannel.trySend(notice)
    }

    private fun describe(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    private fun report(e: Throwable) {
        if (e is EngineException) {
            if (e.code == EngineException.CANCELED) {
                notify(Notice.Message(R.string.notice_cancelled))
                return
            }
            val title = when (e.code) {
                EngineException.EMPTY_PLATE -> R.string.error_empty_plate
                EngineException.OUTSIDE_PLATE -> R.string.error_outside_plate
                EngineException.VALIDATION -> R.string.error_validation
                EngineException.SLICING -> R.string.error_slicing
                EngineException.EXPORT -> R.string.error_export
                EngineException.FILE -> R.string.error_file
                EngineException.MEMORY -> R.string.error_memory
                else -> R.string.error_generic
            }
            // For an empty plate and for memory the engine's sentence says what the title says, and so does a text
            // that is the title itself (a print file that could not be written, without a reason).
            val text = describe(e)
            val repeats = e.code == EngineException.EMPTY_PLATE || e.code == EngineException.MEMORY || text.removeSuffix(".") == app.getString(title)
            notify(Notice.Failure(title, if (repeats) "" else text))
        } else if (e is PrintFileException) {
            notify(Notice.Failure(R.string.error_file, app.getString(R.string.error_file_sliced), R.string.error_file_sliced_info))
        } else if (e is InvalidStepFileException) {
            stepFailure()
        } else if (e is UnsupportedFileException) {
            notify(Notice.Failure(R.string.error_file_type, e.displayName))
        } else if (e is ImportFailure) {
            notify(Notice.Failure(R.string.error_file, app.getString(e.textRes), e.infoRes))
        } else if (e is OutOfMemoryError) {
            notify(Notice.Failure(R.string.error_memory, ""))
        } else if (e is IOException) {
            notify(Notice.Failure(R.string.error_file, describe(e)))
        } else {
            notify(Notice.Failure(R.string.error_generic, describe(e)))
        }
    }

    private fun stepFailure() {
        notify(Notice.Failure(R.string.error_file, app.getString(R.string.step_failed), R.string.step_failed_info))
    }

    /**
     * Bodies of an imported STEP file that are surfaces, not solids, and so are not printed as drawn: an open one is
     * filled like a solid (Bambu Studio warns about these too), a flat one was left out. One notice tells both.
     */
    private fun stepSurfaces(report: StepReport) {
        val lines = buildList {
            if (report.openShells > 0) add(app.getString(R.string.step_open_surfaces, report.openShells))
            if (report.leftOut > 0) add(app.getString(R.string.step_flat_surfaces, report.leftOut))
        }
        if (lines.isNotEmpty()) notify(Notice.Failure(R.string.step_surfaces, lines.joinToString("\n"), R.string.step_surfaces_info))
    }

    // --- files ----------------------------------------------------------------------------------

    /** Puts model files onto the plate, one after the other. */
    fun open(uris: List<Uri>) {
        if (mutableState.value.status == EngineStatus.FAILED) return
        incoming.addAll(uris)
        pump()
    }

    private fun pump() {
        val current = mutableState.value
        if (current.status != EngineStatus.READY || current.busy != null || current.paint != null) return
        if (current.pendingImport != null || current.pendingStep != null) return
        val uri = incoming.removeFirstOrNull() ?: return
        task(BusyKind.OPENING) { openOne(uri) }
    }

    private suspend fun openOne(uri: Uri) {
        val imported = withContext(Dispatchers.IO) {
            ImportFiles.copyToCache(app, uri) { if (isCancelling()) throw EngineException(EngineException.CANCELED, "") }
        }
        if (isCancelling()) {
            imported.clearCache()
            throw EngineException(EngineException.CANCELED, "")
        }
        if (imported.isStep) {
            // Never give raw STEP to the scene engine, including on hosts that could open it.
            mutableState.update { it.copy(pendingStep = imported) }
            return
        }
        try {
            val info = SlicerEngine.run { openFile(imported.file) { percent, message -> progress(percent, message) } }
            // The engine reads a file to its end. A cancel that came meanwhile counts from here on.
            if (isCancelling()) throw EngineException(EngineException.CANCELED, "")
            if (info.objects == 0) {
                SlicerEngine.run { discardPending() }
                throw EngineException(EngineException.FILE, app.getString(R.string.error_file_empty))
            }
            val scene = mutableState.value.scene
            val plateIsEmpty = scene.isEmpty
            val pending = PendingImport(info, imported, plateIsEmpty, scene.plates.getOrNull(scene.currentPlate)?.isEmpty ?: plateIsEmpty)
            val hasChoices = if (info.isProject) {
                // (a pause or filament change that the project plans must not go without a word)
                info.plates.size > 1 || info.plates.any { it.settings.isNotEmpty() } || pending.lostLayerChanges(ImportOptions()) > 0 ||
                    (plateIsEmpty && (info.filaments.isNotEmpty() || info.settings.isNotEmpty()))
            } else {
                info.unitHint.isNotEmpty()
            }
            if (hasChoices) {
                mutableState.update { it.copy(pendingImport = pending) }
            } else {
                import(imported, ImportOptions())
            }
        } catch (e: Throwable) {
            val cancelled = e is EngineException && e.code == EngineException.CANCELED
            // What the engine has read of a file that was given up must not wait for a later import.
            if (cancelled) withContext(NonCancellable) { runCatching { SlicerEngine.run { discardPending() } } }
            val printFile = withContext(NonCancellable + Dispatchers.IO) {
                val sliced = e is EngineException && !cancelled && ImportFiles.isPrintFile(imported.file)
                imported.delete()
                sliced
            }
            // the engine only finds that there is nothing in the file; the user should learn why
            if (printFile) throw PrintFileException()
            throw e
        }
    }

    fun cancelStep() {
        val pending = mutableState.value.pendingStep ?: return
        task(BusyKind.WORKING) {
            mutableState.update { it.copy(pendingStep = null) }
            pending.clearCache()
        }
    }

    fun confirmStep(options: StepOptions) {
        val pending = mutableState.value.pendingStep ?: return
        val accepted = task(BusyKind.STEP) {
            mutableState.update { it.copy(pendingStep = null) }
            // (as slicing: the app and the worker are not frozen or ended first while the app is not on screen)
            val token = WorkService.begin(app, app.getString(R.string.work_step))
            try {
                val converted = File(pending.file.parentFile, "model.slicystep")
                val client = stepClientFactory()
                stepClient = client
                if (isCancelling()) throw EngineException(EngineException.CANCELED, "")
                val found = client.convert(pending.file, converted, options) { percent ->
                    if (stepClient === client) {
                        progress(percent, "")
                        WorkService.update(token, "", percent)
                    }
                }
                stepClient = null
                if (isCancelling()) throw EngineException(EngineException.CANCELED, "")
                // The worker returned successfully. The scene engine validates the bounded
                // triangle file and only stages it. Cancellation is still possible at this point.
                val info = SlicerEngine.run { openFile(converted) }
                if (info.objects == 0) throw InvalidStepFileException()
                importIntoScene(pending.displayName, ImportOptions())
                stepSurfaces(found)
            } catch (e: Throwable) {
                // A failed parse or cancel after openFile must not leave a model to import later.
                withContext(NonCancellable) { runCatching { SlicerEngine.run { discardPending() } } }
                when {
                    e is CancellationException -> throw e
                    isCancelling() || (e is EngineException && e.code == EngineException.CANCELED) ->
                        notify(Notice.Message(R.string.notice_cancelled))
                    mutableState.value.busy?.kind == BusyKind.STEP || (e is EngineException && e.code == EngineException.FILE) ->
                        stepFailure()
                    else -> throw e
                }
            } finally {
                WorkService.end(token)
                stepClient = null
                // The directory contains the original and any partial or completed output.
                pending.clearCache()
            }
        }
        if (!accepted) notify(Notice.Message(R.string.notice_busy))
    }

    private suspend fun ImportedFile.clearCache() = withContext(NonCancellable + Dispatchers.IO) { delete() }

    fun confirmImport(options: ImportOptions) {
        val pending = mutableState.value.pendingImport ?: return
        val accepted = task(BusyKind.IMPORTING) {
            mutableState.update { it.copy(pendingImport = null) }
            import(pending.file, options)
        }
        if (!accepted) notify(Notice.Message(R.string.notice_busy))
    }

    fun cancelImport() {
        val pending = mutableState.value.pendingImport ?: return
        mutableState.update { it.copy(pendingImport = null) }
        scope.launch {
            runCatching { SlicerEngine.run { discardPending() } }
            pending.file.clearCache()
            pump()
        }
    }

    private suspend fun import(file: ImportedFile, options: ImportOptions) {
        try {
            importIntoScene(file.displayName, options)
        } finally {
            file.clearCache()
        }
    }

    private suspend fun importIntoScene(displayName: String, options: ImportOptions) {
        val wasEmpty = mutableState.value.scene.isEmpty
        // Stop accepting cancellations atomically with the last check before committing.
        mutableState.update { state ->
            if (state.busy?.cancelling == true) throw EngineException(EngineException.CANCELED, "")
            state.copy(busy = Busy(BusyKind.IMPORTING))
        }
        change(persist = true) { importPending(options) }
        if (wasEmpty) {
            val name = displayName.substringBeforeLast('.').ifBlank { displayName }
            mutableState.update { it.copy(projectName = name) }
        }
        // Files shows the warning next to the move action until everything fits.
    }

    // --- plate ----------------------------------------------------------------------------------

    fun select(objectIndex: Int, instanceIndex: Int = 0) {
        mutableState.update { if (it.paint == null) it.selectCopy(objectIndex, instanceIndex).copy(pendingCopies = 0) else it }
    }

    fun addPlate() {
        task(BusyKind.WORKING) { change { addPlate() } }
    }

    fun selectPlate(index: Int) {
        if (index == mutableState.value.scene.currentPlate) return
        // A plate with a result needs the file: if it waits for the model of the last edits, it is written now.
        val writes = staleModel && mutableState.value.slices.containsKey(index)
        task(if (writes) BusyKind.WRITING else BusyKind.WORKING) { change(selectOnly = true) { selectPlate(index) } }
    }

    fun renamePlate(index: Int, name: String) {
        task(BusyKind.WORKING) { change { renamePlate(index, name) } }
    }

    fun removePlate(index: Int) {
        task(BusyKind.WORKING) {
            select(-1)
            change(removedPlate = index) { removePlate(index) }
        }
    }

    fun moveToPlate(objectIndex: Int, instanceIndex: Int = EngineSession.ALL_COPIES, plate: Int = EngineSession.NEW_PLATE) {
        task(BusyKind.ARRANGING) {
            var target = plate
            change { target = moveToPlate(objectIndex, instanceIndex, plate) }
            if (mutableState.value.scene.plates.getOrNull(target)?.allInside == false) notify(Notice.Message(R.string.notice_not_all_inside))
        }
    }

    fun arrangeAll() {
        task(BusyKind.ARRANGING) {
            var fits = true
            change { fits = arrangeAll() }
            if (!fits) notify(Notice.Message(R.string.notice_arrange_no_room))
        }
    }

    fun moveOutsideToNewPlates() {
        task(BusyKind.ARRANGING) {
            val state = mutableState.value
            val index = overflowObject
            var fits = true
            change {
                fits = if (state.pendingCopies > 0) {
                    placeCopiesOnNewPlates(state.scene, index, state.pendingCopies)
                } else {
                    moveOutsideToNewPlates() > 0
                }
            }
            if (!fits || !mutableState.value.scene.allInside) notify(Notice.Message(R.string.notice_arrange_no_room))
        }
    }

    /** setInstanceCount discards copies that do not fit. Recreate just that remainder. */
    private fun EngineSession.placeCopiesOnNewPlates(scene: Scene, index: Int, count: Int): Boolean {
        val copies = scene.objects[index].instances
        val source = copies.first { it.plate == scene.currentPlate }
        val first = copies.first()
        var nextInstance = copies.size
        var remaining = count
        var plates = scene.plates.size
        try {
            while (remaining > 0 && plates < EngineSession.MAX_PLATES) {
                val added = addPlate()
                // On an empty plate the engine clones the first copy in the project. If the
                // original plate's copy differs, give the new plate its own template first.
                if (source.scale != first.scale || source.rotation != first.rotation) {
                    if (setInstanceCount(index, 1) == 0) {
                        removePlate(added)
                        break
                    }
                    setInstanceTransform(index, nextInstance, source.offset, source.rotation, source.scale)
                }
                val made = setInstanceCount(index, remaining)
                if (made == 0) {
                    removePlate(added)
                    break
                }
                nextInstance += made
                remaining -= made
                plates++
            }
        } finally {
            selectPlate(scene.currentPlate)
        }
        return remaining == 0
    }

    fun removeObject(index: Int) {
        task(BusyKind.WORKING) {
            select(-1)
            val scene = mutableState.value.scene
            val shared = scene.objects.getOrNull(index)?.instances?.any { it.plate != scene.currentPlate } == true
            change(removed = if (shared) -1 else index) { removeObject(index) }
        }
    }

    fun clearPlate() {
        task(BusyKind.WORKING) {
            select(-1)
            val scene = mutableState.value.scene
            change {
                if (scene.plates.size <= 1) {
                    clearScene()
                } else {
                    // Removing the last copy also removes its object, shifting later indices down.
                    for (obj in scene.objects.asReversed()) {
                        if (obj.instances.any { it.plate == scene.currentPlate }) removeObject(obj.index)
                    }
                }
            }
        }
    }

    fun setCopies(index: Int, count: Int) {
        val wanted = count.coerceIn(1, MAX_COPIES)
        task(BusyKind.ARRANGING) {
            var made = wanted
            change { made = setInstanceCount(index, wanted) }
            if (made < wanted) {
                overflowObject = index
                mutableState.update { it.copy(pendingCopies = wanted - made) }
                notify(Notice.Message(R.string.notice_copies_limited, listOf(made)))
            }
        }
    }

    fun rotate(index: Int, axis: Int, degrees: Double) {
        task(BusyKind.WORKING) { change { rotateObject(index, axis, Math.toRadians(degrees)) } }
    }

    fun autoOrient(index: Int) {
        task(BusyKind.ARRANGING) { change(reload = { it == index }) { autoOrient(index) } }
    }

    /** Sets the size of all copies on this plate relative to the size in the file. */
    fun setScale(index: Int, factor: Double) {
        val scene = mutableState.value.scene
        val obj = scene.objects.getOrNull(index) ?: return
        if (!(factor > 0.0) || factor.isNaN() || factor.isInfinite()) return
        val scale = Vec3(factor, factor, factor)
        task(BusyKind.WORKING) {
            change {
                for (instance in obj.instances) {
                    if (instance.plate == scene.currentPlate) setInstanceTransform(index, instance.index, instance.offset, instance.rotation, scale)
                }
                dropToBed(index)
            }
        }
    }

    /** Moves one copy on the plate by a distance in mm. */
    fun moveInstance(index: Int, instanceIndex: Int, dx: Double, dy: Double) {
        val instance = mutableState.value.scene.objects.getOrNull(index)?.instances?.getOrNull(instanceIndex) ?: return
        val offset = Vec3(instance.offset.x + dx, instance.offset.y + dy, instance.offset.z)
        task(BusyKind.WORKING) {
            change { setInstanceTransform(index, instanceIndex, offset, instance.rotation, instance.scale) }
        }
    }

    fun arrange() {
        task(BusyKind.ARRANGING) {
            var fits = true
            change { fits = arrange() }
            if (!fits) notify(Notice.Message(R.string.notice_arrange_no_room))
        }
    }

    /** @param filament 1-based */
    fun setObjectFilament(index: Int, filament: Int) {
        task(BusyKind.WORKING) { change(reload = { it == index }) { setObjectFilament(index, -1, filament) } }
    }

    // --- painting -------------------------------------------------------------------------------

    fun beginPainting(kind: PaintKind) {
        val before = mutableState.value
        val index = before.selectedObject
        val obj = before.scene.objects.getOrNull(index) ?: return
        if (before.pendingImport != null || before.pendingStep != null) return
        if (obj.instances.none { it.index == before.selectedInstance && it.plate == before.scene.currentPlate }) return
        if (kind == PaintKind.COLOR && before.catalog.projectFilaments.size < 2) return
        task(BusyKind.WORKING) {
            val (paint, mesh, scene) = SlicerEngine.run {
                try {
                    val session = beginPainting(index, kind)
                    val surface = PaintSurface().updated(paintDisplay())
                    val active = Painting(session, before.selectedInstance, session.initialBrush(obj.filament), surface)
                    // A color session supplies its own overlay. Ask for the plain mesh underneath it.
                    Triple(active, ObjectMesh(meshIds.incrementAndGet(), objectMesh(index)), scene())
                } catch (e: Throwable) {
                    endPainting(false)
                    throw e
                }
            }
            mutableState.update {
                it.copy(
                    paint = paint,
                    scene = scene,
                    meshes = it.meshes.toMutableList().also { list -> list[index] = mesh },
                    selectedObject = index,
                    selectedInstance = paint.instanceIndex,
                    pendingCopies = 0,
                )
            }
        }
    }

    fun paintBrush(brush: Brush) {
        mutableState.update { state ->
            val active = state.paint ?: return@update state
            if (state.busy != null || finishAfterEdits != null) return@update state
            val checked = active.session.checkedBrush(brush) ?: return@update state
            state.copy(paint = active.copy(brush = checked))
        }
    }

    fun paintSamples(rays: List<Ray>, start: Boolean, end: Boolean) {
        val active = mutableState.value.paint ?: return
        if (rays.isEmpty() && !start && !end) return
        enqueuePaint(PaintEdit.Samples(rays.toList(), active.brush, start, end))
    }

    fun paintUndo() = enqueuePaint(PaintEdit.Undo)

    fun paintRedo() = enqueuePaint(PaintEdit.Redo)

    fun paintClear() = enqueuePaint(PaintEdit.Clear)

    /** Area in square mm of the part's mesh. The engine assigns the surrounding state. */
    fun paintFillGaps(area: Double) {
        val session = mutableState.value.paint?.session ?: return
        if (session.gapFill && area in 0.0..session.gapAreaMax) enqueuePaint(PaintEdit.FillGaps(area))
    }

    /** An explicit height above the plate uses the same band width and state as a touch. */
    fun paintHeightRange(bottom: Double) {
        val active = mutableState.value.paint ?: return
        if (bottom.isFinite() && PaintTool.HEIGHT_RANGE in active.session.tools) {
            enqueuePaint(PaintEdit.HeightRange(bottom, active.brush))
        }
    }

    private fun enqueuePaint(edit: PaintEdit) {
        val current = mutableState.value
        val active = current.paint ?: return
        if (current.busy != null || finishAfterEdits != null) return
        paintQueue.add(edit)
        if (active.pending) return
        mutableState.update { it.copy(paint = active.copy(pending = true)) }
        scope.launch {
            while (paintQueue.hasEdits()) {
                val before = mutableState.value.paint ?: break
                val result = try {
                    SlicerEngine.run { editPainting(before, paintQueue.take()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    report(e)
                    // End a failed stroke without losing earlier work. Leave the editor only
                    // when even the native session or its display can no longer be recovered.
                    runCatching {
                        val up = PaintEdit.Samples(emptyList(), before.brush, start = false, end = true)
                        SlicerEngine.run { editPainting(before, up) }
                    }.getOrElse {
                        paintQueue.clear()
                        finishAfterEdits = false
                        before.copy(cursor = null)
                    }
                }
                mutableState.update { state ->
                    // The slider or swatch may already have changed while this batch was running.
                    state.copy(paint = result.copy(brush = state.paint?.brush ?: result.brush, pending = paintQueue.hasEdits()))
                }
            }
            finishAfterEdits?.let { apply ->
                finishAfterEdits = null
                endPainting(apply)
            }
        }
    }

    fun endPainting(apply: Boolean) {
        val state = mutableState.value
        val active = state.paint ?: return
        if (state.busy != null || finishAfterEdits != null) return
        if (active.pending) {
            // Finish after all samples already sent, including an up event with no new ray.
            finishAfterEdits = apply
            return
        }
        task(BusyKind.WORKING, finishingPaint = true) {
            val changed = SlicerEngine.run { endPainting(apply && active.session.modified) }
            val index = active.session.objectIndex
            if (changed) {
                change(reload = { it == index }) {}
            } else {
                // Cancel and a completely undone session do not touch the print archive or preview.
                val snapshot = SlicerEngine.run { takeSnapshot(state.meshes, { it == index }, persist = false, failure = null) }
                this@EngineRepository.apply(snapshot, state.slices)
            }
        }
    }

    // --- presets --------------------------------------------------------------------------------

    /** Adjust support settings only for committed enforcers. Canceling an edit never changes a preset. */
    fun enablePaintSupports() {
        val state = mutableState.value
        if (state.paint != null || state.scene.objects.none { it.supportEnforcers == SupportEnforcers.SUPPORTS_OFF }) return
        task(BusyKind.WORKING) { change(persist = true) { enableSupportForEnforcers() } }
    }

    private fun configure(block: EngineSession.() -> Unit) {
        val accepted = task(BusyKind.WORKING) { change(reload = { true }, persist = true, block = block) }
        if (!accepted) notify(Notice.Message(R.string.notice_busy))
    }

    fun selectPrinter(name: String) = configure {
        selectPrinter(name)
        if (!hotends.applyTo(this)) profileFallback()
    }

    fun selectPrinter(model: String, nozzle: String) = configure {
        val target = catalog().printerModels.firstOrNull { it.name == model }
            ?: throw EngineException(EngineException.ERROR, "Unknown printer model")
        selectPrinter(target, nozzle)
        if (!hotends.applyTo(this)) profileFallback()
    }

    fun selectPrinter(model: PrinterModel, nozzle: String = model.defaultNozzle) = selectPrinter(model.name, nozzle)

    fun selectProcess(name: String) = configure { selectProcess(name) }

    fun setBedType(key: String) = configure { setBedType(key) }

    fun setNozzleType(extruder: Int, key: String) = configure {
        setNozzleVolumeType(extruder, key)
        hotends.remember(catalog(), extruder, kind = key)
    }

    fun setNozzleCount(extruder: Int, count: Int) = configure {
        setNozzleCount(extruder, count)
        hotends.remember(catalog(), extruder, count = count)
    }

    fun setFilaments(filaments: List<FilamentChoice>) {
        if (filaments.isEmpty()) return
        configure { replaceFilaments(filaments) }
    }

    /** The engine also removes that color from the painted regions and renumbers later ones. */
    fun removeFilament(filament: Int) = configure { removeFilament(filament, 0) }

    private fun EngineSession.replaceFilaments(choices: List<FilamentChoice>) {
        val selected = choices.take(MAX_FILAMENTS)
        val current = catalog().projectFilaments.size
        if (current > selected.size && mutableState.value.scene.objects.any { it.paint.color }) {
            // A shorter list by itself would leave paint referring to the old numbers. Remove
            // from the end, without changing the indices of the filaments being kept.
            for (index in current downTo selected.size + 1) removeFilament(index, 0)
        }
        setFilaments(selected)
    }

    /** Takes over the nozzle size, the kinds of hotend and the filaments of a printer in one step. */
    fun applyPrinterSetup(printer: String?, nozzleTypes: Map<Int, String>, filaments: List<FilamentChoice>?) = configure {
        var failure: EngineException? = null
        fun attempt(block: () -> Unit) {
            try {
                block()
            } catch (e: EngineException) {
                failure = failure ?: e
            }
        }
        if (printer != null) attempt {
            selectPrinter(printer)
            if (!hotends.applyTo(this)) profileFallback()
        }
        for ((extruder, type) in nozzleTypes) attempt {
            // (a kind that the nozzle size selected now does not have is left out, as PrinterSync does it)
            if (catalog().extruders.any { it.index == extruder && type in it.nozzleTypes }) {
                setNozzleVolumeType(extruder, type)
                hotends.remember(catalog(), extruder, kind = type)
            }
        }
        if (!filaments.isNullOrEmpty()) attempt { replaceFilaments(filaments) }
        failure?.let { throw it }
    }

    // --- settings -------------------------------------------------------------------------------

    suspend fun describeSettings(scope: String, keys: List<String>): List<SettingInfo> =
        try {
            SlicerEngine.run { describeSettings(scope, keys) }
        } catch (e: EngineException) {
            emptyList()
        }

    /** Translations of the engine's own texts (titles of setting groups). */
    suspend fun localize(texts: Collection<String>): Map<String, String> =
        try {
            SlicerEngine.run { texts.associateWith { localize(it) } }
        } catch (e: Throwable) {
            texts.associateWith { it }
        }

    /** @return null if the value was accepted, otherwise the reason why not */
    suspend fun setSetting(scope: String, key: String, value: String): String? =
        if (mutableState.value.paint != null || mutableState.value.busy != null) app.getString(R.string.notice_busy) else try {
            change(persist = true) { setSetting(scope, key, value) }
            null
        } catch (e: EngineException) {
            // the engine's own text for this is English only
            if (e.code == EngineException.OUT_OF_RANGE) app.getString(R.string.settings_out_of_range) else describe(e)
        }

    fun resetSettings(scope: String) = configure { resetSettings(scope) }

    // --- slicing --------------------------------------------------------------------------------

    fun slice() = runSlice(all = false)

    fun sliceAll() = runSlice(all = true)

    private fun runSlice(all: Boolean) {
        val accepted = task(BusyKind.SLICING) {
            val token = WorkService.begin(app, app.getString(R.string.work_slicing))
            try {
                val run = Slicing(all, token, mutableState.value.scene)
                var problem: EngineException? = null
                change(slicing = run) {
                    if (isCancelling()) throw EngineException(EngineException.CANCELED, "")
                    if (all) {
                        val results = sliceAll(run.listener)
                        val scene = scene()
                        val plate = scene.plateAfterSliceAll()
                        if (plate != scene.currentPlate) selectPlate(plate)
                        // Some errors (for instance, no room for the G-code) do not stay on the plate.
                        results.plates.firstNotNullOfOrNull { it.error }?.let {
                            problem = EngineException(it.code, it.message)
                        }
                    } else {
                        // slice() always writes plate 1. Its file is only usable as-is for a single plate:
                        // with several plates the print file is written afterwards, once, for all of them.
                        slice(stagingFile.takeIf { scene().plates.size == 1 }, run.listener)
                    }
                }
                problem?.let { report(it) }
            } finally {
                WorkService.end(token)
            }
        }
        if (!accepted) notify(Notice.Message(R.string.notice_busy))
    }

    private fun isCancelling() = mutableState.value.busy?.cancelling == true

    private inner class Slicing(val all: Boolean, private val token: Int, scene: Scene) {
        private val nonempty = scene.plates.filterNot { it.isEmpty }
        private val plateCount = scene.plates.size
        private val sliceShare = if (all || plateCount > 1) 85 else 100
        private val position = Regex("""^.*? \((\d+)/\d+\)(?:: (.*))?$""")

        private fun show(percent: Int, message: String) {
            progress(percent, message)
            WorkService.update(token, message, percent)
        }

        val listener = ProgressListener { percent, message ->
            // The native progress prefix carries the ordinal among nonempty plates. Display the
            // actual plate number, even when some earlier plates were skipped.
            val match = if (all) position.matchEntire(message) else null
            val plate = match?.groupValues?.get(1)?.toIntOrNull()?.let { nonempty.getOrNull(it - 1) }
            val text = if (match == null || plate == null) message else {
                val title = app.getString(R.string.slicing_plate_progress, plate.index + 1, plateCount)
                val stage = match.groupValues[2]
                if (stage.isBlank()) title else "$title · $stage"
            }
            show(if (percent < 0) -1 else percent * sliceShare / 100, text)
        }

        val exporting = ProgressListener { percent, message ->
            show(if (percent < 0) -1 else sliceShare + percent * (100 - sliceShare) / 100, message)
        }

        fun reading(plate: Int) {
            if (plateCount > 1) show(-1, app.getString(R.string.slicing_plate_progress, plate + 1, plateCount))
        }
    }

    /** Replace the shared file only once it is complete. It also contains the unsliced model of
     * every plate, so even an edit to an unsliced plate requires a new export before the file is
     * used again (see change()). A run that was cancelled is no exception: the plates that it
     * finished, and those that were valid before, are written as after a failure. */
    private fun EngineSession.updateArchive(scene: Scene, run: Slicing?, failure: Throwable?): Long {
        val output = outputFile
        val pending = stagingFile
        val single = scene.plates.size == 1
        val ready = single && run?.all == false && failure == null
        if (!ready && scene.plates.none { it.sliced && it.summary?.printable == true }) {
            output.delete()
            return 0
        }
        if (!ready) {
            // The engine selects precisely the plates with valid, printable slices, retaining
            // their project numbers in the archive. A partial result is useful after a failure.
            pending.delete()
            exportPlates(pending, withModel = !single, progress = run?.exporting)
        }
        if (pending.length() == 0L || !pending.renameTo(output)) {
            throw EngineException(EngineException.EXPORT, app.getString(R.string.error_export))
        }
        return output.length()
    }

    private fun EngineSession.previewPaths(plate: Int, run: Slicing?): ToolpathData? = try {
        previewOrNull {
            run?.reading(plate)
            loadPlateToolpaths(plate)
            toolpaths()
        }
    } finally {
        releaseToolpaths()
    }

    /**
     * Stops slicing in the scene engine or a STEP conversion in its isolated process. A file that is
     * being opened is given up at the next block of its copy, or when the engine has read it.
     */
    fun cancel() {
        val busy = mutableState.value.busy ?: return
        if (busy.kind != BusyKind.SLICING && busy.kind != BusyKind.STEP && busy.kind != BusyKind.OPENING) return
        mutableState.update { state ->
            val active = state.busy ?: return@update state
            if (active.kind == busy.kind) state.copy(busy = active.copy(cancelling = true)) else state
        }
        when (busy.kind) {
            BusyKind.STEP -> stepClient?.cancel()
            BusyKind.SLICING -> SlicerEngine.cancel()
            else -> {} // openOne() asks for it
        }
    }

    /** Writes the print file to a place that the user picked. */
    suspend fun exportTo(uri: Uri): Boolean {
        val state = mutableState.value
        val file = state.slices.values.firstOrNull { it.result.size > 0 }?.file ?: return false
        return withContext(Dispatchers.IO) {
            try {
                ExportFiles.replace(app.contentResolver, uri, file)
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    companion object {
        const val MAX_COPIES = 500
        const val MAX_FILAMENTS = 16

        private val PROCESS_KEYS: List<String> = (SettingsLayout.essentials.flatMap { it.keys } + SettingsLayout.process.flatMap { it.keys }).distinct()
        private val FILAMENT_KEYS: List<String> = (
            SettingsLayout.filament.flatMap { it.keys } +
                listOf("Cool Plate", "Engineering Plate", "High Temp Plate", "Textured PEI Plate", "Supertack Plate")
                    .flatMap { SettingsLayout.bedTemperatureKeys(it) }
            ).distinct()
    }
}
