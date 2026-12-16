package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterStatus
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

/** The temperature of one nozzle. [extruder] is the slicer's number: 1 is the left nozzle, 2 the right one. */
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
    /** Speed of the fan that cools the part, in percent. The status of the printer does not carry it yet. */
    val fanPercent: Int? = null,
    /** the spool that is printed from, as far as the printer tells */
    val activeTray: FilamentTray? = null,
    /** the printer does not take commands from this app */
    val developerModeOff: Boolean = false,
    val storage: StorageState = StorageState.UNKNOWN,
    /** codes of what the printer complains about */
    val messages: List<String> = emptyList(),
) {
    /** The printer is connected and says what it does. */
    val online: Boolean get() = phase.ordinal >= DashboardPhase.WAITING.ordinal

    /** A job is on the printer: being prepared, printed or paused. */
    val busy: Boolean get() = phase == DashboardPhase.PREPARING || phase == DashboardPhase.PRINTING || phase == DashboardPhase.PAUSED
}

/** "0500-4003": the way the printers and Bambu Lab's documentation write error codes. */
internal fun errorCode(value: Long): String = "%08X".format(value and 0xFFFFFFFFL).chunked(4).joinToString("-")

fun dashboardModel(state: PrintersState): DashboardModel {
    if (!state.loaded) return DashboardModel(DashboardPhase.LOADING)
    if (state.active == null) return DashboardModel(DashboardPhase.NO_PRINTER)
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
    return DashboardModel(
        phase = phase,
        jobName = if (hasJob) status.jobName.trim() else "",
        percent = when {
            printing -> status.percent
            finished -> 100
            else -> null
        },
        showProgress = busy || finished,
        progress = when {
            printing -> status.percent / 100f
            finished -> 1f
            else -> null
        },
        layer = if ((printing || finished) && status.totalLayers > 0) status.layer.coerceIn(0, status.totalLayers) else 0,
        totalLayers = if (printing || finished) status.totalLayers.coerceAtLeast(0) else 0,
        remainingMinutes = if (printing) status.remainingMinutes else 0,
        canPause = phase == DashboardPhase.PRINTING,
        canResume = phase == DashboardPhase.PAUSED,
        canStop = busy,
        nozzles = status.nozzles.map { NozzleReading(nozzleToSlicerExtruder(it.id), it.temperature) }.sortedBy { it.extruder },
        bedTemperature = status.bedTemperature,
        chamberTemperature = status.chamberTemperature,
        activeTray = if (busy) activeTray(status) else null,
        developerModeOff = status.acceptsLanCommands == false,
        storage = status.storage,
        messages = messages,
    )
}

/** The spool that feeds the nozzle that prints, if the printer tells which one that is. */
private fun activeTray(status: PrinterStatus): FilamentTray? {
    val nozzle = status.activeNozzleId?.let { status.nozzle(it) } ?: status.nozzles.singleOrNull() ?: return null
    val ams = nozzle.loadedAmsId ?: return null
    val slot = nozzle.loadedSlotId ?: return null
    return status.tray(ams, slot)?.takeIf { it.loaded }
}
