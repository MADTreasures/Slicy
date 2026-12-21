package io.github.madtreasures.slicy.engine

/**
 * STEP tessellation settings. [linearDeflection] is in millimetres and [angleDeflection] in radians.
 * Smaller values approximate curved surfaces with more triangles. [NORMAL] uses Bambu Studio's defaults.
 */
data class StepOptions(
    val linearDeflection: Double = 0.003,
    val angleDeflection: Double = 0.5,
    val splitCompound: Boolean = false,
) {
    fun toJson(): String =
        """{"linear_deflection":$linearDeflection,"angle_deflection":$angleDeflection,"split_compound":$splitCompound}"""

    companion object {
        val FINE = StepOptions(0.001, 0.25)
        val NORMAL = StepOptions()
        val COARSE = StepOptions(0.03, 0.8)
    }
}

/**
 * What the user should know about a converted file. [openShells]: parts that are a surface which is not closed; the
 * slicer fills them like solids (Bambu Studio imports them after a warning). [leftOut]: flat parts that enclose
 * nothing and were left out.
 */
data class StepReport(val openShells: Int = 0, val leftOut: Int = 0) {
    companion object {
        internal fun parse(json: String): StepReport {
            val o = parseObject(json)
            return StepReport(o.int("open_shells"), o.int("left_out"))
        }
    }
}

/**
 * Run only in an isolated process. A malformed STEP file can crash the CAD reader, including in
 * cases where it cannot report an [EngineException]. No engine session, profiles or project needed.
 *
 * Run one conversion at a time on a worker thread. Only after successful return may the main process
 * pass the resulting `.slicystep` file to [EngineSession.openFile]. Discard partial output on any
 * failure, cancellation or worker death.
 */
object StepConverter {
    /**
     * Converts between two distinct regular files, starting at the beginning and truncating [output].
     * The caller owns both descriptors and must keep them open until the call returns. On Android,
     * pass the descriptor numbers of the ParcelFileDescriptors received in the isolated service.
     */
    fun convert(input: Int, output: Int, options: StepOptions = StepOptions(), listener: ProgressListener? = null): StepReport =
        StepReport.parse(NativeEngine.nativeStepConvert(input, output, options.toJson(), listener?.guarded()))

    /** Path variant for a child process with file access. */
    fun convert(input: String, output: String, options: StepOptions = StepOptions(), listener: ProgressListener? = null): StepReport =
        StepReport.parse(NativeEngine.nativeStepConvertPaths(input, output, options.toJson(), listener?.guarded()))

    /** Requests cancellation of the current conversion. May be called from any thread in the worker process. */
    fun cancel() = NativeEngine.nativeStepCancel()
}
