package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.FilamentPreset
import io.github.madtreasures.slicy.engine.PrinterModel
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.PrinterModels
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

/** A change the user can choose. The model is the engine's full name, the nozzle its preset diameter. */
data class ProfileSwitch(val model: String, val nozzle: String)

/** Takes over what the printer knows, so that the user does not have to type it again. */
object PrinterSync {
    // History and discovery also work before the engine loads its catalog. These are the
    // revision codes in Bambu Studio's printer descriptions that printerlink does not list.
    private val revisions = setOf("O1D-V2", "O1E-V2", "O1S-V2", "O1C2-V2", "N6-V2", "N7-V2", "N10-V2", "N11-V2")

    fun canonicalCode(code: String): String {
        val id = code.trim().uppercase()
        if (id in revisions) return id.removeSuffix("-V2")
        val known = PrinterModels.find(id) ?: return code.trim()
        return if (known.code == "O1C") "O1C2" else known.code
    }

    /** A model reported by the printer itself takes precedence over saved discovery data. */
    fun modelCode(printerState: PrintersState): String {
        val status = printerState.status
        val printer = printerState.active
        if (status.model.known) return canonicalCode(status.model.code)
        val code = printer?.model.orEmpty().ifBlank { status.model.code }
        val product = status.productName.ifBlank { printer?.product.orEmpty() }
        return printerModel(code, product, printer?.serial.orEmpty()).code
    }

    fun profileModel(printerState: PrintersState, catalog: Catalog): PrinterModel? {
        val printer = printerState.active ?: return null
        val code = modelCode(printerState)
        val model = catalog.printerModelById(code)
        // A reduced or older catalog must not substitute a different model for a
        // recognized live printer just because a saved code or serial still matches.
        if (model != null || PrinterModels.find(code) != null) return model
        return catalog.printerModelById(printer.model)
            ?: catalog.printerModelBySerial(printer.serial.trim().uppercase())
    }

    /** Pure suggestion. Switching can move objects or replace materials and requires a tap. */
    fun profileSwitch(printerState: PrintersState, catalog: Catalog): ProfileSwitch? {
        val model = profileModel(printerState, catalog) ?: return null
        val sameModel = model.hasId(catalog.printerModelId) || model.name == catalog.printerModel
        val nozzle = printerState.status.commonDiameter()?.let { diameter ->
            model.nozzleDiameters.firstOrNull { it.matchesDiameter(diameter) }
        }
        // One preset covers all extruders. Never assume a new size for a matching model if
        // the mounted diameters disagree or the printer has not reported one.
        if (sameModel && (nozzle == null || model.presetFor(nozzle) == catalog.printer)) return null
        val target = nozzle ?: model.defaultNozzle
        if (model.presetFor(target) == null) return null
        return ProfileSwitch(model.name, target)
    }

    private fun PrinterStatus.commonDiameter(): Double? =
        nozzles.mapNotNull { it.diameter }.distinct().singleOrNull()

    private fun String.matchesDiameter(diameter: Double): Boolean =
        toDoubleOrNull()?.let { abs(it - diameter) < 0.01 } == true

    /** The slicer's profile for the filament in a slot of the printer. */
    fun presetFor(tray: FilamentTray, catalog: Catalog): FilamentPreset? {
        if (tray.filamentId.isNotEmpty()) catalog.filaments.firstOrNull { it.id == tray.filamentId }?.let { return it }
        val sameType = catalog.filaments.filter { it.type.equals(tray.type.trim(), ignoreCase = true) }
        return sameType.firstOrNull { it.vendor.equals("Generic", ignoreCase = true) } ?: sameType.firstOrNull()
    }

    /** The filaments that are loaded in the printer, as a filament list for the slicer. */
    fun filaments(status: PrinterStatus, catalog: Catalog): List<FilamentChoice> {
        val choices = mutableListOf<FilamentChoice>()
        fun add(tray: FilamentTray, nozzle: Int?) {
            if (!tray.loaded) return
            val preset = presetFor(tray, catalog) ?: return
            // The X2D's main extruder is the left one. A rack with many inlets may
            // have just one extruder, even when it reports both 254 and 255.
            val extruder = if (catalog.extruders.size > 1 && nozzle != null && (nozzle == NOZZLE_RIGHT || nozzle == NOZZLE_LEFT)) {
                nozzleToSlicerExtruder(nozzle)
            } else catalog.mainExtruder
            choices.add(FilamentChoice(preset.name, tray.color ?: "#FFFFFF", extruder))
        }
        for (unit in status.amsUnits) for (tray in unit.trays) add(tray, unit.nozzleId)
        for (spool in status.externalSpools + status.rackSpools) {
            val nozzle = when (spool.amsId) {
                EXTERNAL_SPOOL_LEFT -> NOZZLE_LEFT
                EXTERNAL_SPOOL_RIGHT -> NOZZLE_RIGHT
                else -> null
            }
            add(spool, nozzle)
        }
        return choices
    }

    fun nozzles(status: PrinterStatus, catalog: Catalog): NozzleSetup? {
        if (status.nozzles.isEmpty()) return null
        val dual = catalog.extruders.size > 1
        val preset = status.commonDiameter()?.let { diameter ->
            catalog.printers.firstOrNull { it.nozzle.matchesDiameter(diameter) }?.name
        }
        val types = LinkedHashMap<Int, String>()
        val description = LinkedHashMap<Int, String>()
        // The catalog lists the kinds of the nozzle size that is selected now. Another size can have others (0.2 mm
        // comes as Standard only): its kinds are checked when the size has been selected, see applyPrinterSetup().
        val otherSize = preset != null && preset != catalog.printer
        var differs = otherSize
        for (nozzle in status.nozzles) {
            if (dual && nozzle.id != NOZZLE_LEFT && nozzle.id != NOZZLE_RIGHT) continue
            val extruder = if (dual) nozzleToSlicerExtruder(nozzle.id) else catalog.mainExtruder
            val known = catalog.extruders.firstOrNull { it.index == extruder } ?: continue
            description[extruder] = listOfNotNull(nozzle.diameter?.let { "$it mm" }, nozzle.flowType.takeIf { it.isNotEmpty() }).joinToString(" ")
            if (nozzle.flowType.isNotEmpty() && (otherSize || nozzle.flowType in known.nozzleTypes)) {
                types[extruder] = nozzle.flowType
                if (known.nozzleType != nozzle.flowType) differs = true
            }
        }
        return NozzleSetup(preset, types, differs, description)
    }
}
