package io.github.madtreasures.slicy.core.step

/**
 * Each request has a fresh reply Messenger, also supplied on cancellation to identify the job.
 * Only descriptors, tessellation options, integer progress and a short error cross the boundary.
 * [DONE] carries what the user should know about the result: arg1 the parts that are open surfaces (sliced as
 * solids), arg2 the flat parts that were left out.
 */
internal object StepProtocol {
    const val CONVERT = 1
    const val CANCEL = 2
    const val PROGRESS = 3
    const val DONE = 4
    const val FAILED = 5
    const val CANCELED = 6

    const val INPUT = "input"
    const val OUTPUT = "output"
    const val LINEAR = "linear"
    const val ANGLE = "angle"
    const val SPLIT = "split"
    const val DETAIL = "detail"
    const val MAX_DETAIL = 512
    const val CANCEL_GRACE_MS = 2_000L
}
