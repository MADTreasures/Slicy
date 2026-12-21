package io.github.madtreasures.slicy.engine

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A filament for [EngineSession.setFilaments]. */
data class FilamentChoice(val preset: String, val color: String, val extruder: Int)

/**
 * The engine's functions with typed arguments and results. Everything here blocks and must run on
 * the engine thread: get an instance through [SlicerEngine.run].
 */
class EngineSession internal constructor() {
    val isInitialized: Boolean get() = NativeEngine.nativeInitialized()

    /**
     * Loads the printer, process and filament presets. Must be called once before anything else.
     * @param resourcesDir the unpacked resources (profiles, translations)
     * @param dataDir a private directory that the engine may write to
     * @param logLevel 0 fatal .. 5 trace
     * @param threads worker threads, 0 = one per CPU core
     */
    fun initialize(resourcesDir: File, dataDir: File, language: String, logLevel: Int = 2, threads: Int = 0) {
        dataDir.mkdirs()
        NativeEngine.nativeInit(resourcesDir.absolutePath, dataDir.absolutePath, language, logLevel, threads)
    }

    fun setLanguage(language: String) = NativeEngine.nativeSetLanguage(language)

    /** Text of the engine's own catalogue (titles of setting groups and the like) in the current language. */
    fun localize(text: String): String = NativeEngine.nativeLocalize(text)

    // --- presets ---

    fun catalog(): Catalog = Catalog.parse(NativeEngine.nativeCatalog())

    /** The printer models of the profiles, in the order of the profiles. The same list is part of [catalog]. */
    fun printerModels(): List<PrinterModel> = PrinterModel.parseList(NativeEngine.nativePrinterModels())

    /**
     * Selects another printer preset and takes the project along: the process of the same name (or else of the same
     * layer height), for every filament the preset of the same material, the changed settings that still apply, the
     * colours and the objects. Filaments of the main nozzle stay on the main nozzle. With another nozzle size the
     * settings that depend on it (layer heights, line widths) are dropped from the process and from objects and parts;
     * height ranges of objects keep their own layer height, as in Bambu Studio ([Scene.rangeChanges] lists those that
     * the slice prints with another one because the nozzles cannot print theirs). Objects that are not on their plate
     * anymore, or not where their nozzles reach, are put back onto it, plate by plate (the layout of the plate is
     * centred, with a prime tower that the author of a project placed, or, if that is not enough, arranged anew); what
     * fits nowhere lies beside the plate, see [Scene.allInside] and [ScenePlate.allInside]. An object that is only too
     * tall stays where it is. The result of the last slice is dropped.
     */
    fun selectPrinter(name: String) = NativeEngine.nativeSelectPrinter(name)

    /** Selects the preset of [model] for a nozzle size ("0.4"), see [selectPrinter]. */
    fun selectPrinter(model: PrinterModel, nozzle: String = model.defaultNozzle) {
        val preset = model.presetFor(nozzle) ?: throw EngineException(EngineException.ERROR, "${model.name} has no $nozzle mm nozzle")
        NativeEngine.nativeSelectPrinter(preset)
    }

    fun selectProcess(name: String) = NativeEngine.nativeSelectProcess(name)

    fun setBedType(key: String) = NativeEngine.nativeSetBedType(key)

    /**
     * Kind of hotend on a nozzle (1 = left, 2 = right), one of [ExtruderInfo.nozzleTypes]: "Standard", "High Flow", ...
     * On a nozzle with a rack ([ExtruderInfo.nozzleSlots] > 1) all hotends of the rack become this kind; "Hybrid"
     * gives such a rack the mix of kinds that the printer comes with again. A single nozzle keeps its kind per nozzle
     * size while the engine runs.
     */
    fun setNozzleVolumeType(extruder: Int, key: String) = NativeEngine.nativeSetNozzleVolumeType(extruder, key)

    /**
     * Number of hotends that a nozzle with a rack has at hand (1 .. [ExtruderInfo.nozzleSlots]). The slicer spreads
     * the filaments of that nozzle over them. Without a call the rack counts as full. The rack keeps its mix of kinds
     * ([ExtruderInfo.nozzleKinds]): fewer hotends are taken from the kind that there are most of, more come back as
     * the full rack has them; the current number changes nothing. The engine remembers number and kinds per printer
     * model while it runs; with another nozzle size of that model the hotends are of that size. A kind that is not
     * made in that size becomes "Standard": one chosen with [setNozzleVolumeType] stays so, the printer's own mix
     * comes back at a size where it is made. Where the rack belongs to the only nozzle (H3C, P3C) the number does not
     * change the result: the slicer does not limit the hotends of such a rack.
     */
    fun setNozzleCount(extruder: Int, count: Int) = NativeEngine.nativeSetNozzleCount(extruder, count)

    /** Replaces the filaments of the project. The first one is filament 1. */
    fun setFilaments(filaments: List<FilamentChoice>) {
        val json = JsonArray(
            filaments.map {
                JsonObject(
                    mapOf(
                        "preset" to JsonPrimitive(it.preset),
                        "color" to JsonPrimitive(it.color),
                        "extruder" to JsonPrimitive(it.extruder),
                    )
                )
            }
        )
        NativeEngine.nativeSetFilaments(json.toString())
    }

    /**
     * Removes project filament [filament] (1-based) the way Bambu Studio's filament list deletes one. Its colour paint
     * goes to [replacement] (1-based in the current numbering; 0: the paint is removed) and the higher filaments move
     * down by one everywhere: colour paint, object and part filaments (the removed one becomes the replacement, else
     * filament 1; in height ranges the replacement, else the object's), feature filaments of objects, parts and height
     * ranges (the removed one falls back to the default) and of the process settings (the removed one becomes the
     * replacement, else the default), filament changes and colour changes of the plate (those of the removed one go to
     * the replacement, else they are dropped). Its filament settings go with it, those of the
     * others move along. Unlike [setFilaments] with a shorter list, this keeps the paint of the other filaments
     * where it belongs. Fails with EngineException.PAINT_SESSION in a colour session; at least one filament stays.
     */
    fun removeFilament(filament: Int, replacement: Int = 0) = NativeEngine.nativeRemoveFilament(filament, replacement)

    /**
     * Reorders the project filaments: [order] lists every current filament (1-based) once, in the new order (the
     * first entry becomes filament 1). Colour paint, object, part and height range filaments, feature filaments,
     * filament changes and filament settings follow their filament, as Bambu Studio's filament remapping does it
     * (colour paint above the filament count is cleared by it). Fails with EngineException.PAINT_SESSION in a colour
     * session.
     */
    fun reorderFilaments(order: List<Int>) = NativeEngine.nativeReorderFilaments(order.toIntArray())

    // --- settings ---

    /** Describes the options that exist; unknown keys are left out. The order follows [keys]. */
    fun describeSettings(scope: String, keys: List<String>): List<SettingInfo> {
        if (keys.isEmpty()) return emptyList()
        val found = SettingInfo.parseList(NativeEngine.nativeDescribeSettings(scope, keys.toTypedArray())).associateBy { it.key }
        return keys.mapNotNull { found[it] }
    }

    /**
     * Sets an option ([SCOPE_PROCESS], [SCOPE_PRINTER] or [filamentScope]). As in Bambu Studio, the clumping detection
     * (process option "enable_wrapping_detection") stays off on a printer without it, and selecting such a printer
     * switches it off.
     *
     * A number that Bambu Studio does not take either is refused with [EngineException.OUT_OF_RANGE] and changes
     * nothing: one outside [SettingInfo.min] .. [SettingInfo.max], a layer height or first layer height of zero.
     * The [SettingInfo.default] is always taken.
     */
    fun setSetting(scope: String, key: String, value: String) = NativeEngine.nativeSetSetting(scope, key, value)

    /** Back to the values of the selected preset. */
    fun resetSettings(scope: String) = NativeEngine.nativeResetSettings(scope)

    // --- scene ---

    /**
     * Reads a model file (STL, 3MF, OBJ or a converted `.slicystep`) without putting it onto the plate yet.
     * The app must first run [StepConverter] in an isolated process for STEP files. Never open raw STEP
     * data in the app process, as a damaged file can crash the CAD reader.
     */
    fun openFile(file: File, progress: ProgressListener? = null): ImportInfo =
        ImportInfo.parse(NativeEngine.nativeOpenFile(file.absolutePath, progress?.guarded()))

    /**
     * Puts the file read by [openFile] onto the current plate. The objects of a project keep their layout where it
     * suits the selected printer (on the plate, where their nozzles reach, clear of the places the printer needs for
     * itself), otherwise they are arranged anew. Objects of a project for another nozzle size lose their own layer
     * heights and line widths; their height ranges keep theirs (see [selectPrinter]). Filaments and settings of a
     * project are only taken over when the scene is empty.
     *
     * With [ImportOptions.keepPlates] the plates of a project become plates of the scene, with their names and the
     * objects on the plate where the author put them: they replace the plates of an empty scene and are added after
     * the last plate otherwise ([EngineException.TOO_MANY_PLATES], and nothing imported, if that would make more than
     * [MAX_PLATES]). The first of them becomes the current plate. On a plate of the same size as in the file every
     * plate keeps the place of its prime tower. A file without plates of its own (plain geometry, a 3MF of another
     * program) goes onto the current plate as without the option.
     *
     * Pauses and filament changes that the file plans at layers of a plate go along where it is clear what they belong
     * to, G-code at a layer never: [ImportInfo.lostLayerChanges] says what an import leaves out. A plate keeps them
     * while it has copies; [slice] applies them as the slicer does ([SliceResult.pauses], [SliceResult.filamentChanges]).
     */
    fun importPending(options: ImportOptions = ImportOptions()): Scene = Scene.parse(NativeEngine.nativeImportPending(options.toJson()))

    fun discardPending() = NativeEngine.nativeDiscardPending()

    /** Removes all objects of all plates and leaves one empty plate. */
    fun clearScene() = NativeEngine.nativeClearScene()

    fun scene(): Scene = Scene.parse(NativeEngine.nativeScene())

    fun objectMesh(objectIndex: Int): MeshData = NativeEngine.nativeObjectMesh(objectIndex)

    /**
     * Removes the copies of the object on the current plate; the object itself goes with its last copy (the indices
     * of the objects after it shift down then). [EngineException] if it has no copy on the current plate.
     */
    fun removeObject(objectIndex: Int) = NativeEngine.nativeRemoveObject(objectIndex)

    /**
     * Sets the number of copies on the current plate (the object may have copies on other plates as well). New copies
     * are put beside what is on the plate; if there is no room for all of them, fewer are made. Returns the resulting
     * number of copies on the current plate.
     */
    fun setInstanceCount(objectIndex: Int, count: Int): Int = NativeEngine.nativeSetInstanceCount(objectIndex, count)

    /** @param rotation radians, XYZ euler angles */
    fun setInstanceTransform(objectIndex: Int, instanceIndex: Int, offset: Vec3, rotation: Vec3, scale: Vec3) =
        NativeEngine.nativeSetInstanceTransform(
            objectIndex,
            instanceIndex,
            doubleArrayOf(offset.x, offset.y, offset.z, rotation.x, rotation.y, rotation.z, scale.x, scale.y, scale.z),
        )

    /**
     * Assigns a filament (1-based) to the whole object ([partIndex] < 0) or to one part. This belongs to the object, so
     * its copies on all plates print with it.
     */
    fun setObjectFilament(objectIndex: Int, partIndex: Int, filament: Int) =
        NativeEngine.nativeSetObjectFilament(objectIndex, partIndex, filament)

    /**
     * Turns the copies of the object on the current plate around a plate axis (0 = X, 1 = Y, 2 = Z) and puts them back
     * onto the bed; its copies on other plates stay as they are. [EngineException] if it has no copy on the current
     * plate.
     */
    fun rotateObject(objectIndex: Int, axis: Int, angleRad: Double) = NativeEngine.nativeRotateObject(objectIndex, axis, angleRad)

    /** Puts the copies of the object on the current plate back onto the bed. [EngineException] if there are none. */
    fun dropToBed(objectIndex: Int) = NativeEngine.nativeDropToBed(objectIndex)

    /**
     * Lays the object onto the face that suits printing best. This turns the object itself (as Bambu Studio turns every
     * copy of it), so its copies on all plates; they keep their places.
     */
    fun autoOrient(objectIndex: Int) = NativeEngine.nativeAutoOrient(objectIndex)

    /** Distributes the objects of the current plate over it. False if they do not all fit. */
    fun arrange(): Boolean = NativeEngine.nativeArrange()

    // --- plates ---

    /** The plates of the project and which one is the current one. Plates count from 0. */
    fun plates(): PlateList = PlateList.parse(NativeEngine.nativePlates())

    /** Adds an empty plate after the last one and makes it the current plate. Returns its index. */
    fun addPlate(): Int = NativeEngine.nativeAddPlate()

    /**
     * Removes a plate together with the copies on it; an object without copies left is removed. The plates after it
     * move up. The last plate cannot be removed ([EngineException.LAST_PLATE]). The current plate stays the same plate;
     * if that is the removed one, the plate before it (or the new first plate) becomes the current one. The result of
     * the plate's last slice goes with it (and its tool paths, if [toolpaths] holds them); the other plates keep theirs.
     */
    fun removePlate(plate: Int) = NativeEngine.nativeRemovePlate(plate)

    fun renamePlate(plate: Int, name: String) = NativeEngine.nativeRenamePlate(plate, name)

    /** Makes a plate the current one: the functions of the scene act on it, [slice] slices it. */
    fun selectPlate(plate: Int) = NativeEngine.nativeSelectPlate(plate)

    /**
     * Moves one copy ([instanceIndex] >= 0) or all copies ([ALL_COPIES]) of an object onto another plate ([NEW_PLATE]:
     * onto a new plate after the last one). There they get a free place like copies that are added; what fits nowhere
     * lies beside that plate. The current plate stays the same. Returns the plate.
     */
    fun moveToPlate(objectIndex: Int, instanceIndex: Int = ALL_COPIES, plate: Int = NEW_PLATE): Int =
        NativeEngine.nativeMoveToPlate(objectIndex, instanceIndex, plate)

    /**
     * Distributes the objects of all plates over the plates like Bambu Studio's "arrange all plates": the first plate
     * is filled first, what does not fit goes on to the next plates, with new plates as needed (up to [MAX_PLATES]).
     * Every plate keeps room for the prime tower that all objects together need, in the place that the plate has for
     * it. Plates that are empty afterwards are removed, except the first one (the current plate then follows the rule of
     * [removePlate]; otherwise it keeps its index). What fits on no plate lies beside its plate. False if something
     * fits on no plate.
     */
    fun arrangeAll(): Boolean = NativeEngine.nativeArrangeAll()

    /**
     * Moves the copies that lie completely beside the current plate (e.g. those that found no place there when a file
     * was added) onto new plates after the last one, arranged as by [arrangeAll] (with room for the prime tower that
     * these copies need together, if they need one). The current plate stays the same. Returns the number of new
     * plates.
     */
    fun moveOutsideToNewPlates(): Int = NativeEngine.nativeMoveOutsideToNewPlates()

    /**
     * A picture of a plate with the copies on it in the colours of their filaments.
     * @param view [VIEW_ISO]: from the front at an angle, zoomed to the objects; [VIEW_TOP]: from above, the whole plate
     */
    fun plateThumbnail(plate: Int, width: Int, height: Int, view: Int = VIEW_ISO): PlateThumbnail =
        PlateThumbnail(width, height, NativeEngine.nativePlateThumbnail(plate, width, height, view))

    // --- slicing ---

    /**
     * Slices the current plate and writes the print file. Throws [EngineException] with the code
     * [EngineException.CANCELED] if [SlicerEngine.cancel] was called meanwhile, and with
     * [EngineException.VALIDATION] for what Bambu Studio refuses as well, e.g. a filament that no hotend of its
     * nozzle can print ("The right nozzle can not print Bambu TPU 85A.").
     *
     * The plate is plate 1 of the file (Metadata/plate_1.gcode), whichever plate of the project it is. The result
     * stays with the plate ([ScenePlate.summary]) until something it depends on changes, the tool paths in memory
     * ([toolpaths]) are those of the plate; a slice that the plate refuses leaves its reason with the plate
     * ([ScenePlate.sliceError]).
     *
     * Once the slice is done, writing the file cannot be canceled (as in version 1.0.0). If the file cannot be written
     * ([EngineException.EXPORT]), the slice stays with the plate all the same ([ScenePlate.sliced], no
     * [ScenePlate.sliceError]): [exportPlates] can write it.
     *
     * Without [output] no file is written (the result then has no [SliceResult.output] and the size 0): for a project
     * with several plates, whose print file [exportPlates] writes anyway.
     */
    fun slice(output: File?, progress: ProgressListener? = null): SliceResult {
        output?.parentFile?.mkdirs()
        return SliceResult.parse(NativeEngine.nativeSlice(output?.absolutePath.orEmpty(), progress?.guarded()))
    }

    /**
     * Tool paths of the last successful slice, or of the plate given to [loadPlateToolpaths]: those of one plate
     * ([PlateList.toolpathsPlate]). Large: fetch once and call [releaseToolpaths] afterwards.
     */
    fun toolpaths(): ToolpathData = NativeEngine.nativeToolpaths()

    fun releaseToolpaths() = NativeEngine.nativeReleaseToolpaths()

    // --- several plates, print files, G-code files ---

    /**
     * Slices every plate with copies on it whose result is not valid anymore ([ScenePlate.sliced]), one after the
     * other. As in Bambu Studio, a plate whose slice is still valid is not sliced again. A kept reason why a plate
     * cannot be sliced ([ScenePlate.sliceError]) is given again without slicing it (Bambu Studio checks such a plate
     * again, with the same result). A failure that may pass (e.g. [EngineException.SLICING] when the G-code cannot be
     * written for lack of space) is not kept: the next call slices the plate again. A plate that cannot be sliced does
     * not stop the others: its [PlateSliceOutcome.error] says why. [progress] gets
     * the progress of all plates together and texts like "Slicing Plate 2 (1/3): Generating walls". The results stay
     * with the plates ([ScenePlate.summary], [ScenePlate.sliceError]) until something that they depend on changes; the
     * tool paths in memory ([toolpaths]) are those of the current plate if it was sliced in this call. No file is
     * written: see [exportPlates]. Throws [EngineException] with [EngineException.EMPTY_PLATE] if no plate has copies
     * and with [EngineException.CANCELED] if [SlicerEngine.cancel] was called (the plates done so far keep their results).
     */
    fun sliceAll(progress: ProgressListener? = null): SliceAllResult = SliceAllResult.parse(NativeEngine.nativeSliceAll(progress?.guarded()))

    /**
     * Writes one print file (.gcode.3mf) with the slices of several plates, the way Bambu Studio exports the sliced
     * plates of a project: plate p is plate p + 1 of the file ([PlateExport.gcodeEntry]), and a printer prints it when it
     * is asked for that entry. Every plate of the project is listed in the file; G-code, checksum, pictures and slice
     * information are there for the plates written. For the only plate of a project the file is the one [slice] writes.
     * @param plates 0-based plates; each must have a valid printable slice: [EngineException.NOT_SLICED] if it has no
     * valid result, the code of [ScenePlate.sliceError] if its last slice failed, [EngineException.VALIDATION] if the
     * result must not be printed. null: every plate that has a valid printable slice ([EngineException.NOT_SLICED] if
     * none has).
     * @param withModel also write the objects of all plates, so that the file opens as a project again ([importPending]
     * with [ImportOptions.keepPlates] restores plates and places)
     * @param progress 0..80 while the pictures are made, 85 when the G-code of the plates is compressed (one step
     * without progress) and 95 after it. [SlicerEngine.cancel] takes effect between the steps ([EngineException.CANCELED]);
     * during the compression it takes effect when that is done (about 4 s for a plate with 107 MB of G-code on a PC,
     * about 0.04 s per MB).
     */
    fun exportPlates(output: File, plates: List<Int>? = null, withModel: Boolean = false, progress: ProgressListener? = null): PlateExport {
        output.parentFile?.mkdirs()
        val options = buildMap<String, JsonElement> {
            if (plates != null) put("plates", JsonArray(plates.map { JsonPrimitive(it) }))
            put("with_model", JsonPrimitive(withModel))
        }
        return PlateExport.parse(NativeEngine.nativeExportPlates(output.absolutePath, JsonObject(options).toString(), progress?.guarded()))
    }

    /**
     * Makes [toolpaths] return the tool paths of a sliced plate. Those of only one plate are kept in memory: the G-code
     * of the plate is read again unless they are there already, and those of another plate are dropped first.
     * [EngineException.NOT_SLICED] if the plate has no valid result of a slice that succeeded.
     */
    fun loadPlateToolpaths(plate: Int, progress: ProgressListener? = null) = NativeEngine.nativeLoadPlateToolpaths(plate, progress?.guarded())

    /**
     * Reads a plain G-code file (such as Metadata/plate_N.gcode of a print file) with Bambu Studio's G-code processor
     * into tool paths of the form that a slice gives. The project is neither used nor changed (objects, plates, results
     * of slices, a pending import, [toolpaths]). Runs on the engine thread like every call here: other calls wait until
     * it is done; [SlicerEngine.cancel] stops it. Throws [EngineException] with [EngineException.FILE] (not a G-code
     * file, no extrusions in it), [EngineException.CANCELED], [EngineException.MEMORY].
     *
     * A file of another program is read twice: first in a quick pass to find out which program wrote it (to its end if
     * none that the processor knows), which reports no progress and cannot be canceled (about 0.09 s for 107 MB on a
     * PC), then for its moves (progress, cancel within a fraction of a second).
     * @param maxMemory if given: [EngineException.MEMORY] before reading if [gcodeLoadMemory] of the file is more,
     * e.g. what ActivityManager.MemoryInfo.availMem leaves after a reserve. Without a limit, a file that needs more
     * memory than the device has may end the app instead of throwing.
     */
    fun loadGcode(file: File, maxMemory: Long? = null, progress: ProgressListener? = null): LoadedGcode {
        if (maxMemory != null) {
            val needed = gcodeLoadMemory(file)
            if (needed > maxMemory)
                throw EngineException(
                    EngineException.MEMORY,
                    "Loading ${file.name} needs about ${needed shr 20} MiB of memory, more than the ${maxMemory shr 20} MiB allowed.",
                )
        }
        val result = NativeEngine.nativeLoadGcode(file.absolutePath, progress?.guarded())
        return LoadedGcode(GcodeSummary.parse(result[0] as String), result[1] as ToolpathData)
    }

    /**
     * About how much memory (bytes) [loadGcode] takes for [file] at its peak, on top of what the engine holds already:
     * [GCODE_LOAD_BYTES_PER_BYTE] per byte of the file. Measured on a PC (107 MB of G-code: 1.5 GiB more at the peak,
     * 60 MB: 0.85 GiB more); not measured on a phone, whose allocator may need more.
     */
    fun gcodeLoadMemory(file: File): Long = file.length() * GCODE_LOAD_BYTES_PER_BYTE

    /**
     * What Bambu Studio's reader of print files finds in a .gcode.3mf: its plates with their G-code entries, whether
     * those are there and match their checksums, filaments and hotends. [EngineException.FILE] if it is not a print file.
     */
    fun readPrintFile(file: File): PrintFileInfo = PrintFileInfo.parse(NativeEngine.nativeReadPrintFile(file.absolutePath))

    val engineVersion: String get() = NativeEngine.nativeEngineVersion()

    // --- painting ---
    // Colours, support and seam painting as in Bambu Studio. Rays and hits are in plate coordinates, display data
    // in object coordinates (those of objectMesh()). One session at a time; no call ends it implicitly.
    // While it is open, clearScene(), removeObject() and slice() fail with EngineException.PAINT_SESSION, and so
    // does setFilaments() in a colour session if it would remove filaments. Everything else works as usual. If the
    // object or a part of it disappears or gets another mesh, the session is closed and the next painting call
    // (paintState() included) fails with EngineException.PAINT_SESSION. In a colour session, objectMesh() of the
    // session's object returns the parts without their colours: the session's display data ([paintDisplay]) shows
    // them. Colour paint with a filament above the project's filament count is shown as the last filament, in the
    // display data as in objectMesh().

    /** Starts painting [kind] onto an object. The paint it has is loaded. */
    fun beginPainting(objectIndex: Int, kind: PaintKind): PaintSessionInfo =
        PaintSessionInfo.parse(NativeEngine.nativePaintBegin(objectIndex, kind.id))
            ?: throw EngineException(EngineException.ERROR, "No painting session")

    /**
     * Ends the session: with [apply] the paint is written into the object (the result of the last slice is dropped
     * if that changed anything); otherwise the object stays as it was. Returns true if the object changed.
     */
    fun endPainting(apply: Boolean): Boolean = NativeEngine.nativePaintEnd(apply)

    /** The point of the copy that the ray meets first, and its paint state. Cheap; changes nothing. */
    fun paintHover(instanceIndex: Int, ray: Ray): PaintHit = PaintHit.of(NativeEngine.nativePaintHover(instanceIndex, ray.toArray()))

    /**
     * Paints the samples of a stroke (finger down until [endStroke]). Samples are connected with those of the
     * previous calls of the same stroke, so fast moves leave no gaps. Returns the hit of the last sample.
     *
     * Pass [start] = true with the samples of ACTION_DOWN: it ends a stroke that is still open, so that a lost
     * [endStroke] cannot join two gestures with a line across the model. Call [endStroke] on ACTION_UP and on
     * ACTION_CANCEL. The cost grows with the brush area: with a large brush on a big mesh, send all samples of a
     * frame in one call.
     *
     * The fill tools ([PaintTool.SMART_FILL], [PaintTool.BUCKET_FILL]) paint the region under every sample, the
     * height range ([PaintTool.HEIGHT_RANGE]) the band from the lowest to the highest touched point plus
     * [Brush.height]; [Brush.overhangAngle] limits every tool to overhangs. The whole stroke is one undo step.
     *
     * Cost: a brush sample costs what its area covers. A fill sample that fills something walks the whole mesh a few
     * times (as the desktop's fill does); samples on what the line filled last cost nothing. A height range call
     * paints only what its band grew by since the previous call. Measured on a PC with a sphere of 1.3 million
     * triangles: a fill call 20 - 50 ms for a small region and 150 - 320 ms for the whole object, a height range call
     * of a drag 10 - 50 ms, [paintGaps] and [fillGaps] about 100 ms, undo and redo of a fill of the whole object 50 -
     * 100 ms; that fill takes 21 MB of the 64 MB history. A phone is several times slower: call the fill and range
     * tools, gap fill, undo and redo off the main thread and show that they are busy when a call takes longer than a
     * frame.
     */
    fun paintStroke(instanceIndex: Int, rays: List<Ray>, brush: Brush, start: Boolean = false): PaintHit {
        val values = DoubleArray(rays.size * 6)
        rays.forEachIndexed { i, ray -> ray.toArray().copyInto(values, i * 6) }
        val options = doubleArrayOf(brush.fillAngle, brush.overhangAngle, brush.height)
        return PaintHit.of(
            NativeEngine.nativePaintStrokeWith(instanceIndex, values, brush.tool.id, brush.radius, brush.state, start, options),
        )
    }

    fun paintStroke(instanceIndex: Int, ray: Ray, brush: Brush, start: Boolean = false): PaintHit =
        paintStroke(instanceIndex, listOf(ray), brush, start)

    /** Finger up (ACTION_UP, ACTION_CANCEL): the stroke becomes one undo step. Returns true if it changed anything. */
    fun endStroke(): Boolean = NativeEngine.nativePaintStrokeEnd()

    /**
     * Undoes the last stroke or clear; false if there is none. A session keeps at most 100 steps and 64 MB of them:
     * older steps are dropped (their changes stay, [PaintSessionInfo.modified] stays true), and a single step that
     * is larger than that replaces all older ones.
     */
    fun paintUndo(): Boolean = NativeEngine.nativePaintUndo()

    fun paintRedo(): Boolean = NativeEngine.nativePaintRedo()

    /** Removes all paint of the session's kind from the object (one undo step). */
    fun paintClear(): Boolean = NativeEngine.nativePaintClear()

    /**
     * State of the open session, null if there is none. Fails with EngineException.PAINT_SESSION if the session's
     * object changed under it (the session is closed then), like the other painting calls.
     */
    fun paintState(): PaintSessionInfo? = PaintSessionInfo.parse(NativeEngine.nativePaintState())

    /**
     * Painted triangles of the session. [since] is the [PaintData.revision] of the display data that the caller shows:
     * 0 (or a revision of an earlier session) gives everything (the first call after [beginPainting] must do this),
     * otherwise only the chunks that changed after it. Everything comes anew ([PaintData.full]) after the parts were
     * turned within the object (autoOrient) or the number of filaments changed. The result depends only on [since]:
     * a [PaintHit.revision] or [PaintSessionInfo.revision] above the shown revision always means that there is
     * something new, and nothing else does.
     */
    fun paintDisplay(since: Int = 0): PaintData = NativeEngine.nativePaintDisplay(since)

    /** Painted triangles stored in an object (not those of an open session); [kind] null: all kinds. */
    fun objectPaint(objectIndex: Int, kind: PaintKind? = null): PaintData = NativeEngine.nativeObjectPaint(objectIndex, kind?.id ?: -1)

    /**
     * The height range with a typed bottom (Bambu Studio's "Bottom" field): paints the plate heights [bottom] ..
     * [bottom] + [height] mm ([Brush.HEIGHT_MIN] .. [Brush.HEIGHT_MAX]) on all parts, seen with the copy's matrix;
     * [overhangAngle] as [Brush.overhangAngle]. One undo step; an open stroke ends first. Returns true if the paint
     * changed.
     */
    fun paintHeightRange(instanceIndex: Int, bottom: Double, height: Double, state: Int, overhangAngle: Double = 0.0): Boolean =
        NativeEngine.nativePaintHeightRange(instanceIndex, bottom, height, state, overhangAngle)

    /**
     * What [fillGaps] would do, for its preview: the triangles of every connected area of one state (painted or not)
     * that is smaller than [area] (mm² in the coordinates of the part's mesh, as Bambu Studio measures it; 0 ..
     * [Brush.GAP_AREA_MAX]) and touches other states. One chunk per part (id: [ScenePart.index]), one range per state
     * that the area gets: the lowest of the states around it (0: its paint is removed). Changes nothing.
     */
    fun paintGaps(area: Double): PaintData = NativeEngine.nativePaintGaps(area)

    /** Gap fill (Bambu Studio's "Perform"), see [paintGaps]: one undo step; an open stroke ends first. True if the paint changed. */
    fun fillGaps(area: Double): Boolean = NativeEngine.nativePaintFillGaps(area)

    /**
     * The fix for [SupportEnforcers.SUPPORTS_OFF] (the app's "turn supports on"): turns supports on with the manual
     * type of the current support style (normal(manual) or tree(manual)), so that the enforcers get support and nothing
     * else does. Objects whose supports were on keep their settings; objects whose supports were off get none where
     * they have no enforcers. Enforcers painted in an open support session count (see [SupportEnforcers.NONE]).
     * Returns false if no object needed it.
     */
    fun enableSupportForEnforcers(): Boolean = NativeEngine.nativeEnableSupportForEnforcers()

    private fun Ray.toArray() = doubleArrayOf(origin.x, origin.y, origin.z, direction.x, direction.y, direction.z)

    companion object {
        const val SCOPE_PROCESS = "process"
        const val SCOPE_PRINTER = "printer"

        /** Bambu Studio's limit of plates in a project. */
        const val MAX_PLATES = 36

        /** For [moveToPlate]: a new plate after the last one. */
        const val NEW_PLATE = -1

        /** For [moveToPlate]: all copies of the object. */
        const val ALL_COPIES = -1

        const val VIEW_ISO = 0
        const val VIEW_TOP = 1

        /** Scope of the settings of a project filament (0-based). */
        fun filamentScope(index: Int) = "filament:$index"

        /**
         * Memory that [loadGcode] takes per byte of G-code at its peak: 15.3 measured on a PC (Bambu Studio's G-code
         * processor keeps every move until the tool paths are made), rounded up.
         */
        const val GCODE_LOAD_BYTES_PER_BYTE = 16L
    }
}

/**
 * Access to the slicing engine. There is one engine per process, and it must be used from one
 * thread at a time: all calls run on a dedicated thread with a large stack.
 */
object SlicerEngine {
    // Some of the engine's algorithms recurse deeply; the default stack of a Java thread is too small for them.
    private const val STACK_SIZE = 64L * 1024 * 1024

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(null, runnable, "slicy-engine", STACK_SIZE).apply { isDaemon = true }
    }

    /** The thread that all engine calls run on. */
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    private val session by lazy { EngineSession() }
    private val loaded = AtomicBoolean(false)

    /** Runs [block] on the engine thread. Calls from several coroutines queue up. */
    suspend fun <T> run(block: EngineSession.() -> T): T = withContext(dispatcher) {
        loaded.set(true)
        session.block()
    }

    /**
     * Stops a running [EngineSession.slice], [EngineSession.sliceAll], [EngineSession.exportPlates],
     * [EngineSession.loadPlateToolpaths] or [EngineSession.loadGcode] as soon as possible. May be called from any thread.
     */
    fun cancel() {
        // without the library there is nothing that could be running
        if (loaded.get()) NativeEngine.nativeCancel()
    }
}
