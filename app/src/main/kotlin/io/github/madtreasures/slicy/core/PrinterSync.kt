package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.FilamentPreset
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.nozzleToSlicerExtruder
import kotlin.math.abs

/** What the connected printer reports about its nozzles, in the slicer's terms. */
class NozzleSetup(
    /** printer preset with the nozzle size of the printer, or null if there is none (or the nozzles differ) */
    val printerPreset: String?,
    /** kind of hotend per nozzle of the slicer (1 = left, 2 = right), as far as the slicer knows it */
    val nozzleTypes: Map<Int, String>,
    /** true if the slicer is set up differently */
    val differs: Boolean,
    /** e.g. "0.4 mm Standard" per nozzle of the slicer, for display */
    val description: Map<Int, String>,
)

/** Takes over what the printer knows, so that the user does not have to type it again. */
object PrinterSync {
    /** The slicer's profile for the filament in a slot of the printer. */
    fun presetFor(tray: FilamentTray, catalog: Catalog): FilamentPreset? {
        if (tray.filamentId.isNotEmpty()) catalog.filaments.firstOrNull { it.id == tray.filamentId }?.let { return it }
        val sameType = catalog.filaments.filter { it.type.equals(tray.type.trim(), ignoreCase = true) }
        return sameType.firstOrNull { it.vendor.equals("Generic", ignoreCase = true) } ?: sameType.firstOrNull()
    }

    /** The filaments that are loaded in the printer, as a filament list for the slicer. */
    fun filaments(status: PrinterStatus, catalog: Catalog): List<FilamentChoice> {
        val dual = catalog.extruders.size > 1
        val slots = ArrayList<Pair<FilamentTray, Int>>()
        for (unit in status.amsUnits) for (tray in unit.trays) slots.add(tray to (unit.nozzleId ?: NOZZLE_RIGHT))
        for (spool in status.externalSpools) slots.add(spool to if (spool.amsId == EXTERNAL_SPOOL_LEFT) NOZZLE_LEFT else NOZZLE_RIGHT)
        return slots.filter { it.first.loaded }.mapNotNull { (tray, nozzle) ->
            val preset = presetFor(tray, catalog) ?: return@mapNotNull null
            FilamentChoice(preset.name, tray.color ?: "#FFFFFF", if (dual) nozzleToSlicerExtruder(nozzle) else catalog.mainExtruder)
        }
    }

    fun nozzles(status: PrinterStatus, catalog: Catalog): NozzleSetup? {
        if (status.nozzles.isEmpty()) return null
        val dual = catalog.extruders.size > 1
        val diameters = status.nozzles.mapNotNull { it.diameter }.distinct()
        val preset = if (diameters.size == 1) {
            catalog.printers.firstOrNull { p -> p.nozzle.toDoubleOrNull()?.let { abs(it - diameters[0]) < 0.01 } == true }?.name
        } else {
            null
        }
        val types = LinkedHashMap<Int, String>()
        val description = LinkedHashMap<Int, String>()
        var differs = preset != null && preset != catalog.printer
        for (nozzle in status.nozzles) {
            val extruder = if (dual) nozzleToSlicerExtruder(nozzle.id) else catalog.extruders.firstOrNull()?.index ?: 1
            val known = catalog.extruders.firstOrNull { it.index == extruder } ?: continue
            description[extruder] = listOfNotNull(nozzle.diameter?.let { "$it mm" }, nozzle.flowType.takeIf { it.isNotEmpty() }).joinToString(" ")
            if (nozzle.flowType.isNotEmpty() && nozzle.flowType in known.nozzleTypes) {
                types[extruder] = nozzle.flowType
                if (known.nozzleType != nozzle.flowType) differs = true
            }
        }
        return NozzleSetup(preset, types, differs, description)
    }
}
