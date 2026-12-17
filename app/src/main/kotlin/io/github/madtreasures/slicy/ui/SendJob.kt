package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.history.JobDetails
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.engine.SliceFilament
import io.github.madtreasures.slicy.printerlink.PrintJob
import java.io.File

/** What the send screen sends: the plate that has just been sliced, or a job of the history once more. */
class SendJob(
    /** changes with the job: what was chosen for the one before is forgotten */
    val key: Any,
    val file: File,
    /** the name of the job, as the sending takes it: the name of the file on the printer is made from it */
    val jobName: String,
    val timeSeconds: Long,
    val weightGrams: Double,
    val size: Long,
    /** false if the slicer said that the result must not be printed */
    val printable: Boolean,
    /** the printer model the file was sliced for ("" if not known) */
    val printerModelId: String,
    val nozzleDiameter: Double,
    /** the filaments of the job, by their 0-based index in the project */
    val filaments: List<SliceFilament>,
    /** how many filaments the project had */
    val filamentCount: Int,
    /** the plate of the print file that is started (counted from 1) */
    val plate: Int,
    /** what the history keeps of the job once it has started */
    val details: JobDetails,
    /** the plate is the one on the screen: its settings can be compared with the printer's */
    val fromPlate: Boolean,
) {
    /**
     * The name the file gets on the printer, made from [jobName] as the sending makes it. Made once:
     * made again from itself, a name that was cut short can lose its last character.
     */
    val fileName: String = PrintJob.remoteFileName(jobName)

    companion object {
        /** Zero-based engine index. Only the currently exported printable plates can start. */
        internal fun selectable(state: EngineState, plateIndex: Int): Boolean {
            if (state.scene.plates.getOrNull(plateIndex)?.sliced != true) return false
            val slice = state.slices[plateIndex] ?: return false
            return slice.plateIndex == plateIndex && slice.result.printable && slice.result.size > 0
        }

        internal fun selectedPlate(state: EngineState, preferred: Int): Int? {
            val indices = state.scene.plates.map { it.index }.filter { selectable(state, it) }
            return preferred.takeIf { it in indices } ?: state.scene.currentPlate.takeIf { it in indices } ?: indices.firstOrNull()
        }

        /** The plate that has just been sliced; null if there is no result. */
        fun of(state: EngineState, plateIndex: Int = state.scene.currentPlate): SendJob? {
            val multiple = state.scene.plates.size > 1
            if (multiple && !selectable(state, plateIndex)) return null
            val outcome = state.slices[plateIndex] ?: state.slice?.takeIf { it.plateIndex == plateIndex } ?: return null
            val result = outcome.result
            return SendJob(
                key = if (multiple) outcome.serial to plateIndex else outcome.serial,
                file = outcome.file,
                jobName = outcome.jobName,
                timeSeconds = result.timeSeconds,
                weightGrams = result.weightGrams,
                size = result.size,
                printable = result.printable && result.size > 0,
                printerModelId = result.printerModelId,
                nozzleDiameter = result.nozzleDiameter,
                filaments = result.filaments,
                filamentCount = state.catalog.projectFilaments.size,
                plate = plateIndex + 1,
                details = JobDetails.of(state, outcome),
                fromPlate = true,
            )
        }

        /** A job of the history once more, with the print file that was kept of it; null if that is gone. */
        fun again(entry: JobEntry): SendJob? {
            val file = entry.printFile ?: return null
            val record = entry.record
            val estimate = record.estimate
            return SendJob(
                key = record.id,
                file = file,
                // the name it was sent under: it makes the same file name again
                jobName = record.name,
                timeSeconds = estimate.timeSeconds,
                weightGrams = estimate.weightGrams,
                size = file.length(),
                printable = true,
                printerModelId = estimate.printerModelId,
                nozzleDiameter = estimate.nozzleDiameter,
                filaments = estimate.filaments.map {
                    SliceFilament(
                        index = it.index,
                        preset = it.preset,
                        type = it.type,
                        id = it.id,
                        color = it.color,
                        extruder = it.extruder,
                        usedGrams = it.usedGrams,
                        usedMeters = it.usedMeters,
                        forObject = true,
                        forSupport = false,
                    )
                },
                filamentCount = estimate.filamentCount.coerceAtLeast(estimate.filaments.maxOfOrNull { it.index + 1 } ?: 0),
                plate = record.plate,
                details = JobDetails(name = record.name, plate = record.plate, estimate = estimate, earlier = entry),
                fromPlate = false,
            )
        }
    }
}
