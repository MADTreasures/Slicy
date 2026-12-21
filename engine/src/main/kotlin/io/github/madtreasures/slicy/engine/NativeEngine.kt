package io.github.madtreasures.slicy.engine

/**
 * The entry points of the slicing engine (libslicy.so, see native/src/jni/slicy_jni.cpp).
 *
 * The native library registers these methods itself when it is loaded; names and signatures
 * must match its table. All calls except [nativeCancel] have to come from one thread at a time:
 * use [SlicerEngine], which takes care of that.
 */
internal object NativeEngine {
    init {
        System.loadLibrary("slicy")
    }

    @JvmStatic external fun nativeInit(resourcesDir: String, dataDir: String, language: String, logLevel: Int, threads: Int)
    @JvmStatic external fun nativeInitialized(): Boolean
    @JvmStatic external fun nativeSetLanguage(language: String)
    @JvmStatic external fun nativeLocalize(text: String): String
    @JvmStatic external fun nativeCatalog(): String
    @JvmStatic external fun nativeSelectPrinter(name: String)
    @JvmStatic external fun nativeSelectProcess(name: String)
    @JvmStatic external fun nativeSetBedType(key: String)
    @JvmStatic external fun nativeSetNozzleVolumeType(extruder: Int, key: String)
    @JvmStatic external fun nativeSetFilaments(json: String)
    @JvmStatic external fun nativeDescribeSettings(scope: String, keys: Array<String>): String
    @JvmStatic external fun nativeSetSetting(scope: String, key: String, value: String)
    @JvmStatic external fun nativeResetSettings(scope: String)
    @JvmStatic external fun nativeOpenFile(path: String, listener: ProgressListener?): String
    @JvmStatic external fun nativeImportPending(optionsJson: String): String
    @JvmStatic external fun nativeDiscardPending()
    @JvmStatic external fun nativeClearScene()
    @JvmStatic external fun nativeScene(): String
    @JvmStatic external fun nativeObjectMesh(objectIndex: Int): MeshData
    @JvmStatic external fun nativeRemoveObject(objectIndex: Int)
    @JvmStatic external fun nativeSetInstanceCount(objectIndex: Int, count: Int): Int
    @JvmStatic external fun nativeSetInstanceTransform(objectIndex: Int, instanceIndex: Int, values: DoubleArray)
    @JvmStatic external fun nativeSetObjectFilament(objectIndex: Int, partIndex: Int, filament: Int)
    @JvmStatic external fun nativeRotateObject(objectIndex: Int, axis: Int, angleRad: Double)
    @JvmStatic external fun nativeDropToBed(objectIndex: Int)
    @JvmStatic external fun nativeAutoOrient(objectIndex: Int)
    @JvmStatic external fun nativeArrange(): Boolean
    @JvmStatic external fun nativeSlice(outputPath: String, listener: ProgressListener?): String
    @JvmStatic external fun nativeCancel()
    @JvmStatic external fun nativeToolpaths(): ToolpathData
    @JvmStatic external fun nativeReleaseToolpaths()
    @JvmStatic external fun nativeEngineVersion(): String
    @JvmStatic external fun nativePrinterModels(): String
    @JvmStatic external fun nativeSetNozzleCount(extruder: Int, count: Int)

    // plates
    @JvmStatic external fun nativePlates(): String
    @JvmStatic external fun nativeAddPlate(): Int
    @JvmStatic external fun nativeRemovePlate(plate: Int)
    @JvmStatic external fun nativeRenamePlate(plate: Int, name: String)
    @JvmStatic external fun nativeSelectPlate(plate: Int)
    @JvmStatic external fun nativeMoveToPlate(objectIndex: Int, instanceIndex: Int, plate: Int): Int
    @JvmStatic external fun nativeArrangeAll(): Boolean
    @JvmStatic external fun nativeMoveOutsideToNewPlates(): Int
    @JvmStatic external fun nativePlateThumbnail(plate: Int, width: Int, height: Int, view: Int): ByteArray

    // all plates, print files of several plates, G-code files
    @JvmStatic external fun nativeSliceAll(listener: ProgressListener?): String
    @JvmStatic external fun nativeExportPlates(outputPath: String, optionsJson: String, listener: ProgressListener?): String
    @JvmStatic external fun nativeLoadPlateToolpaths(plate: Int, listener: ProgressListener?)
    /** Returns the summary (JSON) and the [ToolpathData] of the file. */
    @JvmStatic external fun nativeLoadGcode(path: String, listener: ProgressListener?): Array<Any?>
    @JvmStatic external fun nativeReadPrintFile(path: String): String

    // painting (see EngineSession.beginPainting)
    @JvmStatic external fun nativePaintBegin(objectIndex: Int, kind: Int): String
    @JvmStatic external fun nativePaintEnd(apply: Boolean): Boolean
    @JvmStatic external fun nativePaintHover(instanceIndex: Int, ray: DoubleArray): DoubleArray
    @JvmStatic external fun nativePaintStroke(instanceIndex: Int, rays: DoubleArray, tool: Int, radius: Double, state: Int, start: Boolean): DoubleArray
    @JvmStatic external fun nativePaintStrokeEnd(): Boolean
    @JvmStatic external fun nativePaintUndo(): Boolean
    @JvmStatic external fun nativePaintRedo(): Boolean
    @JvmStatic external fun nativePaintClear(): Boolean
    @JvmStatic external fun nativePaintState(): String
    @JvmStatic external fun nativePaintDisplay(since: Int): PaintData
    @JvmStatic external fun nativeObjectPaint(objectIndex: Int, kind: Int): PaintData

    // fill and range tools, filament and support rules of painting
    /** [options]: fill angle, overhang angle, height (see [Brush]) */
    @JvmStatic external fun nativePaintStrokeWith(
        instanceIndex: Int,
        rays: DoubleArray,
        tool: Int,
        radius: Double,
        state: Int,
        start: Boolean,
        options: DoubleArray,
    ): DoubleArray
    @JvmStatic external fun nativePaintHeightRange(instanceIndex: Int, bottom: Double, height: Double, state: Int, overhangAngle: Double): Boolean
    @JvmStatic external fun nativePaintGaps(area: Double): PaintData
    @JvmStatic external fun nativePaintFillGaps(area: Double): Boolean
    @JvmStatic external fun nativeRemoveFilament(filament: Int, replacement: Int)
    @JvmStatic external fun nativeReorderFilaments(order: IntArray)
    @JvmStatic external fun nativeEnableSupportForEnforcers(): Boolean

    // Separate process only, without nativeInit. nativeStepCancel can run on any thread.
    @JvmStatic external fun nativeStepConvert(input: Int, output: Int, optionsJson: String, listener: ProgressListener?): String
    @JvmStatic external fun nativeStepConvertPaths(input: String, output: String, optionsJson: String, listener: ProgressListener?): String
    @JvmStatic external fun nativeStepCancel()
}

/**
 * An error reported by the engine. [code] says what kind of problem it is so that the app can show
 * its own text for the common cases; [message] is the engine's text in the selected language.
 *
 * Created by the native library: the constructor signature must not change.
 */
class EngineException(val code: String, message: String) : RuntimeException(message) {
    companion object {
        const val ERROR = "error"
        const val CANCELED = "canceled"
        const val EMPTY_PLATE = "empty_plate"
        const val OUTSIDE_PLATE = "outside_plate"
        const val VALIDATION = "validation"
        const val SLICING = "slicing"
        const val EXPORT = "export"
        const val FILE = "file"
        const val MEMORY = "memory"

        /** a plate more than a project can have (36) */
        const val TOO_MANY_PLATES = "too_many_plates"

        /** the only plate of the project cannot be removed */
        const val LAST_PLATE = "last_plate"

        /** a plate has no valid result of a slice that succeeded */
        const val NOT_SLICED = "not_sliced"

        /** a painting session refuses the call, or there is no (valid) session */
        const val PAINT_SESSION = "paint_session"

        /** a number that a setting does not take */
        const val OUT_OF_RANGE = "out_of_range"
    }
}

/** Progress of a long running engine call. May be invoked from any thread. Must not throw. */
fun interface ProgressListener {
    /** [percent] is 0..100 or -1 if unknown. */
    fun onProgress(percent: Int, message: String)
}

/** Native code calls back from its own threads, where nobody could handle an exception. */
internal fun ProgressListener.guarded() = ProgressListener { percent, message ->
    try {
        onProgress(percent, message)
    } catch (_: Throwable) {
    }
}

/**
 * Triangles of one object in object coordinates (before the transformation of a copy).
 * [parts] holds three numbers per part: first index, index count, filament (1-based).
 *
 * Created by the native library: the constructor signature must not change.
 */
class MeshData(val positions: FloatArray, val indices: IntArray, val parts: IntArray) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
    val partCount: Int get() = parts.size / 3
    fun partFirstIndex(part: Int): Int = parts[part * 3]
    fun partIndexCount(part: Int): Int = parts[part * 3 + 1]
    fun partFilament(part: Int): Int = parts[part * 3 + 2]
}

/**
 * Tool paths of the sliced plate as line strips. A vertex carries the attributes of the segment
 * that ends at it. [indices] are line strips separated by the restart index -1 (0xFFFFFFFF).
 *
 * Created by the native library: the constructor signature must not change.
 */
class ToolpathData(
    /** 3 floats per vertex, plate coordinates in mm */
    val positions: FloatArray,
    /** per vertex: id of the kind of line (see [SliceRole.id]) */
    val roles: ByteArray,
    /** per vertex: 0-based filament */
    val filaments: ByteArray,
    val indices: IntArray,
    /** per layer: one past its last entry in [indices] */
    val layerIndexEnd: IntArray,
    /** per layer: height above the plate in mm */
    val layerZ: FloatArray,
) {
    val vertexCount: Int get() = positions.size / 3
    val layerCount: Int get() = layerZ.size

    companion object {
        const val RESTART_INDEX = -1
    }
}
