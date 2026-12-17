package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.history.HistoryState
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobTracker
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.printerlink.PrinterStatus

/** The current print, independent of whether its geometry is already available. */
internal data class JobDisplay(
    val entry: JobEntry? = null,
    val progress: JobProgress = JobProgress.NONE,
    /** A job is reported but there is no local snapshot of that job and plate. */
    val missing: Boolean = false,
    val loading: Boolean = false,
)

private val plateFile = Regex("""plate_(\d{1,4})\.gcode$""", RegexOption.IGNORE_CASE)

/** One-based, as in the file and the history. Some printers only name the plate in the g-code path. */
internal val PrinterStatus.jobPlate: Int?
    get() = plateIndex?.takeIf { it > 0 }
        ?: plateFile.find(gcodeFile.trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

/**
 * One per dashboard owner. Follow status updates even when the user switches tabs or looks
 * through the camera. The last layer survives a failure report that clears the layer number.
 * This reads no files. The same progress also applies to a foreign job loaded as tool paths.
 */
internal class JobDisplayTracker {
    private data class Print(
        val serial: String,
        val plate: Int?,
        val jobId: String,
        val name: String,
        val recordId: String?,
    ) {
        fun matches(other: Print): Boolean {
            if (serial != other.serial || plate != null && other.plate != null && plate != other.plate) return false
            if (jobId.isNotEmpty() && other.jobId.isNotEmpty() && jobId != other.jobId) return false
            if (recordId != null && other.recordId != null) return recordId == other.recordId
            // A snapshot may arrive while the printer is already reporting layers.
            if (name.isNotEmpty() && other.name.isNotEmpty()) return name.equals(other.name, ignoreCase = true)
            return jobId.isNotEmpty() && jobId == other.jobId
        }
    }

    private data class Observation(val print: Print, val progress: JobProgress, val failed: Boolean)

    private var last: Observation? = null

    fun update(state: PrintersState, history: HistoryState, now: Long): JobDisplay {
        val serial = state.active?.serial
        val status = state.status
        if (!state.loaded || serial.isNullOrEmpty()) {
            last = null
            return JobDisplay()
        }
        // A reconnect can clear the report briefly before the printer reports its last job.
        if (last?.print?.serial != serial) last = null
        if (!state.isOnline || status.gcodeState.isEmpty()) return JobDisplay()
        val failed = status.gcodeState == "FAILED" // includes a stop from the printer or the app
        val finished = status.gcodeState == "FINISH"
        if (!status.isPrinting && !failed && !finished) {
            last = null
            if (status.gcodeState != "IDLE") return JobDisplay()
            if (!history.loaded) return JobDisplay(loading = true)
            val recent = history.jobs.firstOrNull { it.record.printer.serial == serial }
            if (recent?.snapshot == null || recent.record.outcome != JobOutcome.FINISHED) return JobDisplay()
            return JobDisplay(recent, JobProgress.DONE)
        }

        val plate = status.jobPlate
        val entry = if (!history.loaded) null else JobTracker.current(history.jobs, serial, status, now)
            ?.takeIf { plate == null || it.record.plate == plate }
        val print = Print(
            serial, plate ?: entry?.record?.plate,
            status.jobId.trim().takeUnless { it == "0" }.orEmpty(),
            status.jobName.trim().ifEmpty { status.gcodeFile.trim() },
            entry?.record?.id,
        )
        val previous = last?.takeIf { (!it.failed || failed) && it.print.matches(print) }?.progress
        val progress = when (status.gcodeState) {
            "FINISH" -> JobProgress.DONE
            "FAILED" -> previous ?: status.layerProgress(entry)
            "PAUSE" -> if (status.layer <= 0) previous ?: JobProgress.NONE else status.layerProgress(entry)
            "RUNNING" -> if (status.heating) previous ?: JobProgress.NONE else status.layerProgress(entry)
            else -> JobProgress.NONE // PREPARE and SLICING can still carry the previous job's layer
        }
        last = if (finished) null else Observation(print, progress, failed)
        return JobDisplay(entry, progress, missing = history.loaded && entry?.snapshot == null, loading = !history.loaded)
    }

    private fun PrinterStatus.layerProgress(entry: JobEntry?): JobProgress {
        if (layer <= 0) return JobProgress.NONE
        val total = totalLayers.takeIf { it > 0 } ?: entry?.record?.estimate?.layers?.coerceAtLeast(0) ?: 0
        // JobScene can look up a layer directly in the snapshot even without a reported total.
        return JobProgress.layer(if (total > 0) layer.coerceAtMost(total) else layer, total)
    }

    // Bambu Studio, DeviceManager.cpp get_stage_string: bed, nozzle or chamber heating and
    // temperature waits. A nozzle can reheat in mid-print, so keep any already printed layers.
    private val PrinterStatus.heating: Boolean
        get() = when (stage) {
            2, 7, 49, 50, 54, 58, 63, 64 -> true
            else -> false
        }
}
