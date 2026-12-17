package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.printerlink.CalibrationChoice
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.JobFilament
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StatusFormat
import io.github.madtreasures.slicy.printerlink.StorageState
import io.github.madtreasures.slicy.printerlink.slicerExtruderToNozzle
import kotlin.math.abs

/** A file keeps its printer and nozzle requirements when it is sent again from the history. */
internal object SendRules {
    // Some firmware versions omit the rack bit even on a printer with a changer.
    fun requiresMapping(printer: PrinterCapabilities): Boolean = printer.needsNozzleMapping || printer.model.nozzleRack

    fun capabilities(state: PrintersState): PrinterCapabilities {
        val status = state.status
        if (state.isOnline && (status.model.known || status.statusFormat != StatusFormat.UNKNOWN)) return status.capabilities
        return PrinterCapabilities.of(PrinterModels.byCode(PrinterSync.modelCode(state)))
    }

    /** A missing id in an older job can sometimes be recovered from its full profile name. */
    fun modelCode(job: JobEstimate): String = job.printerModelId.ifBlank {
        PrinterModels.byProductName(job.printerModelName)?.code.orEmpty()
    }

    fun modelFits(job: JobEstimate, printerModel: String?): Boolean {
        val wanted = modelCode(job)
        return printerModel.isNullOrBlank() || wanted.isBlank() ||
            PrinterSync.canonicalCode(printerModel) == PrinterSync.canonicalCode(wanted)
    }

    /** A single extruder is numbered 1 in the slice but 0 in the printer's status. */
    fun filaments(job: JobEstimate, dual: Boolean): List<JobFilament> =
        job.filaments.filter {
            it.usedGrams > 0.0 || it.usedMeters > 0.0 || job.nozzleGrouping?.nozzlesByFilament?.containsKey(it.index) == true
        }.ifEmpty { job.filaments }.map {
            JobFilament(it.index, it.type, it.color, it.id, if (dual) slicerExtruderToNozzle(it.extruder) else NOZZLE_RIGHT)
        }

    /** Use the same inlet number for the chooser, automatic matching and the start command. */
    fun forMapping(status: PrinterStatus): PrinterStatus {
        if (status.isDualNozzle || status.capabilities.nozzleRack) return status
        val spool = status.externalSpools.singleOrNull() ?: return status
        if (spool.amsId != EXTERNAL_SPOOL_LEFT) return status
        return status.copy(externalSpools = listOf(spool.copy(amsId = EXTERNAL_SPOOL_RIGHT)))
    }

    /** Rack inlets feed the changer on the right of an H2C, or the only extruder of an H3C/P3C. */
    fun trays(status: PrinterStatus, nozzleId: Int): List<FilamentTray> {
        val trays = status.traysForNozzle(nozzleId)
        if (!requiresMapping(status.capabilities) || (status.isDualNozzle && nozzleId != NOZZLE_RIGHT)) return trays
        return trays + status.rackSpools
    }

    fun diameterMismatch(job: JobEstimate, status: PrinterStatus): Double? {
        if (job.nozzleDiameter <= 0) return null
        val diameters = if (status.isDualNozzle) {
            filaments(job, true).mapNotNull { status.nozzle(it.nozzleId)?.diameter }
        } else {
            status.nozzles.mapNotNull { it.diameter }
        }
        return diameters.firstOrNull { abs(it - job.nozzleDiameter) > 0.01 }
    }

    /** Recheck live data before upload and before start, in case the printer changed during either operation. */
    fun canStart(
        printer: PrinterCapabilities,
        status: PrinterStatus,
        job: JobEstimate?,
        sources: Map<Int, FilamentSource>,
        confirmedStatus: PrinterStatus = status,
        rack: RackConfirmation? = null,
        plate: Int = 1,
        options: PrintOptions = PrintOptions(),
        connectionId: Long = 0,
    ): Boolean {
        if (!printer.model.known || plate < 1) return false
        if (requiresMapping(printer) || requiresMapping(status.capabilities)) {
            if (job == null || rack == null || !rack.approved() || printer != status.capabilities) return false
            if (rack.request != RackRequest.of(connectionId, status, plate, job, sources, options)) return false
        } else if (rack != null) return false
        if (status.model.known && status.model != printer.model) return false
        if (!status.isReadyForJob || status.acceptsLanCommands == false) return false
        when (status.storage) {
            StorageState.NONE, StorageState.ABNORMAL, StorageState.READ_ONLY -> return false
            else -> Unit
        }
        if (job == null) return true
        if (!modelFits(job, printer.model.code) || diameterMismatch(job, status) != null) return false
        val slots = forMapping(status)
        val confirmed = forMapping(confirmedStatus)
        return filaments(job, printer.isDualNozzle).all { filament ->
            val source = sources[filament.index] ?: return@all false
            val previous = confirmed.tray(source.amsId, source.slotId) ?: return@all false
            val tray = trays(slots, filament.nozzleId).firstOrNull {
                it.amsId == source.amsId && it.slotId == source.slotId && (it.loaded || it.isExternal)
            } ?: return@all false
            // Manual choices may differ from the project. The same slot must still hold
            // the material the user chose, even if the estimated amount has changed.
            tray.type == previous.type && tray.filamentId == previous.filamentId &&
                tray.loaded == previous.loaded && tray.color == previous.color
        }
    }

    /** Same defaults as PrintJob.startCommand, including a saved Auto on an on/off-only printer. */
    fun calibrationChoices(choice: CalibrationChoice): List<String> = when (choice) {
        CalibrationChoice.NONE -> emptyList()
        CalibrationChoice.ON_OFF -> listOf("on", "off")
        CalibrationChoice.ON_OFF_AUTO -> listOf("auto", "on", "off")
    }
}
