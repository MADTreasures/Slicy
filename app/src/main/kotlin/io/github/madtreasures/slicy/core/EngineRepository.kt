package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.ImportInfo
import io.github.madtreasures.slicy.engine.ImportOptions
import io.github.madtreasures.slicy.engine.MeshData
import io.github.madtreasures.slicy.engine.PrinterModel
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SettingInfo
import io.github.madtreasures.slicy.engine.SettingsLayout
import io.github.madtreasures.slicy.engine.SliceResult
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.engine.Vec3
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

enum class BusyKind { STARTING, OPENING, IMPORTING, ARRANGING, SLICING, WORKING }

/** A running task of the engine. [percent] is -1 while unknown. */
data class Busy(val kind: BusyKind, val percent: Int = -1, val message: String = "", val cancelling: Boolean = false)

/** The triangles of an object on the plate. [id] changes whenever the geometry or its colours change. */
class ObjectMesh(val id: Long, val data: MeshData)

/** A sliced plate: the print file and what the engine says about it. */
class SliceOutcome(
    val result: SliceResult,
    /** null if the tool paths did not fit into memory; the print file is fine nevertheless */
    val toolpaths: ToolpathData?,
    val file: File,
    val jobName: String,
    val serial: Long,
)

/** A file that was read and waits for the user's decision how to put it onto the plate. */
class PendingImport(val info: ImportInfo, val file: ImportedFile, val plateIsEmpty: Boolean)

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
)

/**
 * The slicer as the user interface sees it: one observable state, and operations that change it.
 * All work happens on the engine's own thread; the state is updated when an operation is done.
 */
class EngineRepository(private val app: Application, private val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> get() = mutableState

    private val noticeChannel = Channel<Notice>(Channel.BUFFERED)
    val notices: Flow<Notice> = noticeChannel.receiveAsFlow()

    private val incoming = ArrayDeque<Uri>()
    private val meshIds = AtomicLong()
    private var sliceSerial = 0L
    private var started = false
    // Accessed only on the engine thread, like the nozzle inventory itself.
    private var hotends = HotendSettings()

    private val outputFile: File get() = File(File(app.filesDir, "output"), "plate.gcode.3mf")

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
            )
        }
        val catalog = catalog()
        return Snapshot(scene, meshes, catalog, if (persist) readSelections(catalog) else null, failure)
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

    private fun apply(snapshot: Snapshot, invalidate: Boolean = true) {
        snapshot.selections?.let {
            // Opening plain geometry does not count as editing the initial profile.
            if (!prefs.profileUntouched || mutableState.value.catalog != snapshot.catalog) prefs.selections = it
        }
        mutableState.update { old ->
            val selected = old.selectedObject.takeIf { it in snapshot.scene.objects.indices } ?: -1
            val instances = snapshot.scene.objects.getOrNull(selected)?.instances?.size ?: 0
            old.copy(
                scene = snapshot.scene,
                meshes = snapshot.meshes,
                catalog = snapshot.catalog,
                selectedObject = selected,
                selectedInstance = old.selectedInstance.takeIf { it in 0 until instances } ?: 0,
                slice = if (invalidate) null else old.slice,
                projectName = if (snapshot.scene.isEmpty) "" else old.projectName,
                settingsVersion = old.settingsVersion + 1,
            )
        }
        if (invalidate) outputFile.delete()
    }

    /**
     * Runs [block] on the engine thread and takes over the resulting plate. Also when the block
     * fails: the engine may have changed something before it gave up.
     */
    private suspend fun change(
        reload: (Int) -> Boolean = { false },
        removed: Int = -1,
        persist: Boolean = false,
        block: EngineSession.() -> Unit,
    ) {
        val old = mutableState.value.meshes.let { list -> if (removed in list.indices) list.filterIndexed { i, _ -> i != removed } else list }
        val snapshot = SlicerEngine.run {
            val failure = try {
                block()
                null
            } catch (e: Throwable) {
                e
            }
            takeSnapshot(old, reload, persist, failure)
        }
        apply(snapshot)
        snapshot.failure?.let { throw it }
    }

    /** Starts a task unless another one is running. Returns false if it was not started. */
    private fun task(kind: BusyKind, block: suspend () -> Unit): Boolean {
        val current = mutableState.value
        if (current.status != EngineStatus.READY || current.busy != null) return false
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
            notify(Notice.Failure(title, describe(e)))
        } else if (e is PrintFileException) {
            notify(Notice.Failure(R.string.error_file, app.getString(R.string.error_file_sliced), R.string.error_file_sliced_info))
        } else if (e is UnsupportedFileException) {
            notify(Notice.Failure(R.string.error_file_type, e.displayName))
        } else if (e is OutOfMemoryError) {
            notify(Notice.Failure(R.string.error_memory, ""))
        } else if (e is IOException) {
            notify(Notice.Failure(R.string.error_file, describe(e)))
        } else {
            notify(Notice.Failure(R.string.error_generic, describe(e)))
        }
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
        if (current.status != EngineStatus.READY || current.busy != null || current.pendingImport != null) return
        val uri = incoming.removeFirstOrNull() ?: return
        task(BusyKind.OPENING) { openOne(uri) }
    }

    private suspend fun openOne(uri: Uri) {
        val imported = withContext(Dispatchers.IO) { ImportFiles.copyToCache(app, uri) }
        try {
            val info = SlicerEngine.run { openFile(imported.file) { percent, message -> progress(percent, message) } }
            if (info.objects == 0) {
                SlicerEngine.run { discardPending() }
                throw EngineException(EngineException.FILE, app.getString(R.string.error_file_empty))
            }
            val plateIsEmpty = mutableState.value.scene.isEmpty
            val hasChoices = if (info.isProject) {
                info.plates.size > 1 || (plateIsEmpty && (info.filaments.isNotEmpty() || info.settings.isNotEmpty()))
            } else {
                info.unitHint.isNotEmpty()
            }
            if (hasChoices) {
                mutableState.update { it.copy(pendingImport = PendingImport(info, imported, plateIsEmpty)) }
            } else {
                import(imported, ImportOptions())
            }
        } catch (e: Throwable) {
            val printFile = e is EngineException && ImportFiles.isPrintFile(imported.file)
            imported.delete()
            // the engine only finds that there is nothing in the file; the user should learn why
            if (printFile) throw PrintFileException()
            throw e
        }
    }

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
            pending.file.delete()
            pump()
        }
    }

    private suspend fun import(file: ImportedFile, options: ImportOptions) {
        val wasEmpty = mutableState.value.scene.isEmpty
        try {
            mutableState.update { it.copy(busy = it.busy?.copy(kind = BusyKind.IMPORTING, percent = -1, message = "")) }
            change(persist = true) { importPending(options) }
        } finally {
            withContext(Dispatchers.IO) { file.delete() }
        }
        if (wasEmpty) {
            val name = file.displayName.substringBeforeLast('.').ifBlank { file.displayName }
            mutableState.update { it.copy(projectName = name) }
        }
        if (!mutableState.value.scene.allInside) notify(Notice.Message(R.string.notice_not_all_inside))
    }

    // --- plate ----------------------------------------------------------------------------------

    fun select(objectIndex: Int, instanceIndex: Int = 0) {
        mutableState.update { state ->
            val valid = objectIndex in state.scene.objects.indices
            state.copy(selectedObject = if (valid) objectIndex else -1, selectedInstance = if (valid) instanceIndex.coerceAtLeast(0) else 0)
        }
    }

    fun removeObject(index: Int) {
        task(BusyKind.WORKING) {
            mutableState.update { it.copy(selectedObject = -1) }
            change(removed = index) { removeObject(index) }
        }
    }

    fun clearPlate() {
        task(BusyKind.WORKING) {
            mutableState.update { it.copy(selectedObject = -1) }
            change(reload = { true }) { clearScene() }
        }
    }

    fun setCopies(index: Int, count: Int) {
        val wanted = count.coerceIn(1, MAX_COPIES)
        task(BusyKind.ARRANGING) {
            var made = wanted
            change { made = setInstanceCount(index, wanted) }
            if (made < wanted) notify(Notice.Message(R.string.notice_copies_limited, listOf(made)))
        }
    }

    fun rotate(index: Int, axis: Int, degrees: Double) {
        task(BusyKind.WORKING) { change { rotateObject(index, axis, Math.toRadians(degrees)) } }
    }

    fun autoOrient(index: Int) {
        task(BusyKind.ARRANGING) { change { autoOrient(index) } }
    }

    /** Sets the size of all copies of an object relative to the size in the file. */
    fun setScale(index: Int, factor: Double) {
        val obj = mutableState.value.scene.objects.getOrNull(index) ?: return
        if (!(factor > 0.0) || factor.isNaN() || factor.isInfinite()) return
        val scale = Vec3(factor, factor, factor)
        task(BusyKind.WORKING) {
            change {
                for (instance in obj.instances) setInstanceTransform(index, instance.index, instance.offset, instance.rotation, scale)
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

    // --- presets --------------------------------------------------------------------------------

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
        configure { setFilaments(filaments.take(MAX_FILAMENTS)) }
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
            setNozzleVolumeType(extruder, type)
            hotends.remember(catalog(), extruder, kind = type)
        }
        if (!filaments.isNullOrEmpty()) attempt { setFilaments(filaments.take(MAX_FILAMENTS)) }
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
        try {
            change(persist = true) { setSetting(scope, key, value) }
            null
        } catch (e: EngineException) {
            describe(e)
        }

    fun resetSettings(scope: String) = configure { resetSettings(scope) }

    // --- slicing --------------------------------------------------------------------------------

    fun slice() {
        val accepted = task(BusyKind.SLICING) {
            mutableState.update { it.copy(slice = null) }
            val output = outputFile
            output.delete()
            val token = WorkService.begin(app, app.getString(R.string.work_slicing))
            try {
                val (result, toolpaths) = SlicerEngine.run {
                    val result = slice(output) { percent, message ->
                        progress(percent, message)
                        WorkService.update(token, message, percent)
                    }
                    val paths = try {
                        toolpaths()
                    } catch (e: Throwable) {
                        null // the preview needs more memory than there is
                    }
                    releaseToolpaths()
                    Pair(result, paths)
                }
                val name = mutableState.value.projectName.ifBlank { app.getString(R.string.app_name) }
                val outcome = SliceOutcome(result, toolpaths, output, name, ++sliceSerial)
                mutableState.update { it.copy(slice = outcome) }
            } finally {
                WorkService.end(token)
            }
        }
        if (!accepted) notify(Notice.Message(R.string.notice_busy))
    }

    /** Stops the running slicing. */
    fun cancel() {
        val busy = mutableState.value.busy ?: return
        if (busy.kind != BusyKind.SLICING) return
        mutableState.update { it.copy(busy = it.busy?.copy(cancelling = true)) }
        SlicerEngine.cancel()
    }

    /** Writes the print file to a place that the user picked. */
    suspend fun exportTo(uri: Uri): Boolean {
        val file = mutableState.value.slice?.file ?: return false
        return withContext(Dispatchers.IO) {
            try {
                val output = app.contentResolver.openOutputStream(uri, "w") ?: return@withContext false
                output.use { out -> file.inputStream().use { it.copyTo(out, 256 * 1024) } }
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
