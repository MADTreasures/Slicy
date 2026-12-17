package io.github.madtreasures.slicy.core.foreign

import io.github.madtreasures.slicy.printerlink.PrinterStatus
import java.io.IOException

private val plateFile = Regex("""plate_(\d{1,4})\.gcode$""", RegexOption.IGNORE_CASE)

/** One-based, as in the file and the history. Some printers only name the plate in the G-code path. */
internal val PrinterStatus.jobPlate: Int?
    get() = plateIndex?.takeIf { it > 0 }
        ?: plateFile.find(gcodeFile.trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

/** The same print continues across layer updates, heating, pause and resume. Plate numbers start at one. */
internal data class ForeignJob(
    val printerId: String,
    val serial: String,
    val id: String,
    val name: String,
    val gcodeFile: String,
    val plate: Int,
) {
    fun matches(status: PrinterStatus): Boolean =
        (status.gcodeState == "RUNNING" || status.gcodeState == "PAUSE") &&
            status.jobId.trim() == id && status.jobName.trim() == name && status.gcodeFile.trim() == gcodeFile &&
            (status.jobPlate ?: 1) == plate
}

internal enum class ForeignProblem { MISSING, CONFIRM, STORAGE, TOO_LARGE, BROKEN, TRANSFER }

internal class ForeignFailure(val problem: ForeignProblem, val bytes: Long = 0L) : IOException()
