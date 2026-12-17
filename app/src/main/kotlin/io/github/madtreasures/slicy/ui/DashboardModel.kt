package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobTracker
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageKind
import io.github.madtreasures.slicy.printerlink.StorageState
import io.github.madtreasures.slicy.printerlink.nozzleToSlicerExtruder

/** What the printer's page has to tell, in the order in which things can go on. */
enum class DashboardPhase {
    /** the list of printers is still being read */
    LOADING,

    /** no printer has been set up */
    NO_PRINTER,

    /** there is no connection, and none is being built */
    DISCONNECTED,

    CONNECTING,

    /** the connection failed or broke */
    OFFLINE,

    /** connected, but the printer has not said yet what it is doing */
    WAITING,

    IDLE,

    PREPARING,

    PRINTING,

    PAUSED,

    FINISHED,

    FAILED,

    /** a state of the printer that the app has no words for */
    OTHER,
}

/** The slicer's number: 1 for a single nozzle, otherwise 1 on the left and 2 on the right. */
data class NozzleReading(val extruder: Int, val temperature: Int?)

/** What the printer's page shows, worked out from the state of the printer. */
data class DashboardModel(
    val phase: DashboardPhase,
    val jobName: String = "",
    /** the progress in percent, or null while there is none to speak of */
    val percent: Int? = null,
    /** whether there is a progress bar */
    val showProgress: Boolean = false,
    /** how far the bar is filled (0 to 1); null while the printer prepares and cannot say */
    val progress: Float? = null,
    /** the layer that is printed and their number; both 0 if unknown */
    val layer: Int = 0,
    val totalLayers: Int = 0,
    /** 0 if unknown */
    val remainingMinutes: Int = 0,
    val canPause: Boolean = false,
    val canResume: Boolean = false,
    val canStop: Boolean = false,
    /** left nozzle first */
    val nozzles: List<NozzleReading> = emptyList(),
    val bedTemperature: Int? = null,
    val chamberTemperature: Int? = null,
    /** Speed of the fan that cools the part, in percent. Zero means off, null means unknown. */
    val fanPercent: Int? = null,
    /** the spool that is printed from, as far as the printer tells */
    val activeTray: FilamentTray? = null,
    /** the printer does not take commands from this app */
    val developerModeOff: Boolean = false,
    val storage: StorageState = StorageState.UNKNOWN,
    /** codes of what the printer complains about */
    val messages: List<String> = emptyList(),
    val auxFanPercent: Int? = null,
    val chamberFanPercent: Int? = null,
    val hasAuxFan: Boolean = false,
    val hasChamberFan: Boolean = false,
    val hasChamberSensor: Boolean = false,
    val storageKind: StorageKind = StorageKind.UNKNOWN,
    /** Same numbering as [NozzleReading.extruder]. */
    val activeExtruder: Int? = null,
    val amsUnits: List<AmsUnit> = emptyList(),
    val externalSpools: List<FilamentTray> = emptyList(),
    val rackSpools: List<FilamentTray> = emptyList(),
    val cancelled: Boolean = false,
) {
    /** The printer is connected and says what it does. */
    val online: Boolean get() = phase.ordinal >= DashboardPhase.WAITING.ordinal

    /** A job is on the printer: being prepared, printed or paused. */
    val busy: Boolean get() = phase == DashboardPhase.PREPARING || phase == DashboardPhase.PRINTING || phase == DashboardPhase.PAUSED
}

/** "0500-4003": the way the printers and Bambu Lab's documentation write error codes. */
internal fun errorCode(value: Long): String = "%08X".format(value and 0xFFFFFFFFL).chunked(4).joinToString("-")

fun dashboardModel(state: PrintersState, matchedOutcome: JobOutcome? = null): DashboardModel {
    if (!state.loaded) return DashboardModel(DashboardPhase.LOADING)
    val printer = state.active ?: return DashboardModel(DashboardPhase.NO_PRINTER)
    val status = state.status
    val phase = when (state.link) {
        null, LinkState.Closed -> return DashboardModel(DashboardPhase.DISCONNECTED)
        LinkState.Connecting -> return DashboardModel(DashboardPhase.CONNECTING)
        is LinkState.Offline -> return DashboardModel(DashboardPhase.OFFLINE)
        LinkState.Online -> when (status.gcodeState) {
            "" -> DashboardPhase.WAITING
            "IDLE" -> DashboardPhase.IDLE
            "PREPARE", "SLICING" -> DashboardPhase.PREPARING
            "RUNNING" -> DashboardPhase.PRINTING
            "PAUSE" -> DashboardPhase.PAUSED
            "FINISH" -> DashboardPhase.FINISHED
            "FAILED" -> DashboardPhase.FAILED
            else -> DashboardPhase.OTHER
        }
    }
    val printing = phase == DashboardPhase.PRINTING || phase == DashboardPhase.PAUSED
    val busy = printing || phase == DashboardPhase.PREPARING
    val finished = phase == DashboardPhase.FINISHED
    val hasJob = busy || finished || phase == DashboardPhase.FAILED
    val messages = status.hms.map { it.text }.filter { it != PrinterStatus.HMS_COMMAND_NOT_SIGNED } +
        listOfNotNull(if (status.printError != 0L) errorCode(status.printError) else null)
    val total = if (printing || finished) status.totalLayers.coerceAtLeast(0) else 0
    val percent = when {
        finished -> 100
        // PrinterStatus uses zero for an omitted percentage. With no layer data either,
        // leave the bar indeterminate until there is some sign of progress.
        printing && (status.percent > 0 || total > 0 || status.layer > 0) -> status.percent.coerceIn(0, 100)
        else -> null
    }

    // Live capabilities include corrections to the model table, such as a hotend rack with
    // only one printing extruder or a different storage device. Use saved hints last.
    val model = status.model.takeIf { it.known } ?: PrinterModels.byProductName(status.productName) ?: printer.resolvedModel
    val dual = status.isDualNozzle || (!status.model.known && model.nozzleCount == 2)
    val hasChamberSensor = if (model.known) model.chamberSensor else status.chamberTemperature != null
    val hasAuxFan = if (model.known) model.auxFan else status.auxFanPercent != null
    val hasChamberFan = if (model.known) model.chamberFan else status.chamberFanPercent != null
    val hasNozzle = model.known || status.nozzles.isNotEmpty()
    val activeNozzle = status.activeNozzleId?.takeIf { it == NOZZLE_LEFT || it == NOZZLE_RIGHT }
    return DashboardModel(
        phase = phase,
        jobName = if (hasJob) status.jobName.trim() else "",
        percent = percent,
        showProgress = busy || finished,
        progress = percent?.div(100f),
        layer = if (finished) total else status.layer.coerceIn(0, total),
        totalLayers = total,
        remainingMinutes = if (printing) status.remainingMinutes.coerceAtLeast(0) else 0,
        canPause = phase == DashboardPhase.PRINTING,
        canResume = phase == DashboardPhase.PAUSED,
        canStop = busy,
        nozzles = when {
            // A partial report can contain only the nozzle whose temperature changed.
            dual -> listOf(
                NozzleReading(1, status.nozzle(NOZZLE_LEFT)?.temperature),
                NozzleReading(2, status.nozzle(NOZZLE_RIGHT)?.temperature),
            )
            hasNozzle -> listOf(NozzleReading(1, status.nozzles.singleOrNull()?.temperature))
            else -> emptyList()
        },
        bedTemperature = status.bedTemperature,
        chamberTemperature = status.chamberTemperature.takeIf { hasChamberSensor },
        fanPercent = status.partFanPercent,
        activeTray = if (busy) activeTray(status, dual, activeNozzle) else null,
        developerModeOff = status.acceptsLanCommands == false,
        storage = status.storage,
        messages = messages,
        auxFanPercent = status.auxFanPercent.takeIf { hasAuxFan },
        chamberFanPercent = status.chamberFanPercent.takeIf { hasChamberFan },
        hasAuxFan = hasAuxFan,
        hasChamberFan = hasChamberFan,
        hasChamberSensor = hasChamberSensor,
        storageKind = status.capabilities.storage.takeUnless { it == StorageKind.UNKNOWN } ?: model.storage,
        activeExtruder = when {
            !busy -> null
            dual -> activeNozzle?.let(::nozzleToSlicerExtruder)
            hasNozzle -> 1
            else -> null
        },
        amsUnits = status.amsUnits,
        externalSpools = status.externalSpools,
        rackSpools = status.rackSpools,
        // The matched record can distinguish a terminal failure from an old cancellation
        // message, even after print_error has disappeared from the current status.
        cancelled = phase == DashboardPhase.FAILED && when (matchedOutcome) {
            JobOutcome.FAILED -> false
            JobOutcome.CANCELLED -> true
            else -> JobTracker.reportsCancel(status)
        },
    )
}

/** The spool that feeds the nozzle that prints, if the printer tells which one that is. */
private fun activeTray(status: PrinterStatus, dual: Boolean, activeNozzle: Int?): FilamentTray? {
    // On a dual printer StatusParser can fall back to the first listed nozzle in an
    // incomplete report. Do not attribute that spool to a different or unknown nozzle.
    val nozzle = if (dual) {
        status.nozzle(activeNozzle ?: return null) ?: return null
    } else {
        status.nozzles.singleOrNull()
    }
    if (nozzle == null) return status.activeTray?.takeIf { status.activeSlotId != null && it.loaded }
    val ams = nozzle.loadedAmsId ?: return null
    val slot = nozzle.loadedSlotId ?: return null
    return status.tray(ams, slot)?.takeIf { it.loaded }
}
