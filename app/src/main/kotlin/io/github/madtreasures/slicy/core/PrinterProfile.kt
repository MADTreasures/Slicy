package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.EngineSession

/**
 * Keep only explicit choices. For example, shrinking a mixed rack to one hotend
 * can leave just one kind in the inventory. Setting that kind on restart would
 * permanently replace the printer's mix when the rack is filled again.
 */
internal class HotendSettings(saved: List<HotendChoice> = emptyList()) {
    var choices: List<HotendChoice> = saved
        private set

    fun remember(catalog: Catalog, extruder: Int, kind: String? = null, count: Int? = null) {
        val nozzle = catalog.extruders.first { it.index == extruder }
        val diameter = if (nozzle.nozzleSlots > 1) "" else catalog.currentPrinter?.nozzle.orEmpty()
        val id = catalog.printerModelId
        val old = choices.firstOrNull { it.modelId == id && it.extruder == extruder && it.diameter == diameter }
        val next = HotendChoice(id, extruder, diameter, kind ?: old?.kind.orEmpty(), count ?: old?.count ?: 0)
        choices = if (old == null) choices + next else choices.map { if (it == old) next else it }
    }

    /** Apply the settings belonging to this model and nozzle only. Discard stale choices. */
    fun applyTo(session: EngineSession): Boolean {
        if (choices.isEmpty()) return true
        val catalog = session.catalog()
        var complete = true
        choices = choices.mapNotNull { saved ->
            if (saved.modelId != catalog.printerModelId ||
                (saved.diameter.isNotEmpty() && saved.diameter != catalog.currentPrinter?.nozzle)
            ) return@mapNotNull saved
            val nozzle = catalog.extruders.firstOrNull { it.index == saved.extruder }
            if (nozzle == null || (nozzle.nozzleSlots > 1) != saved.diameter.isEmpty()) {
                complete = false
                return@mapNotNull null
            }
            var valid = saved
            // A rack keeps its kind for every nozzle size. One that is not made in this size (high flow in 0.2 mm)
            // is not offered here: it waits for a size that has it.
            val waits = saved.diameter.isEmpty() && saved.kind !in nozzle.nozzleTypes
            if (saved.kind.isNotEmpty() && !waits) {
                try {
                    session.setNozzleVolumeType(saved.extruder, saved.kind)
                } catch (_: EngineException) {
                    complete = false
                    valid = valid.copy(kind = "")
                }
            }
            if (saved.count != 0) {
                try {
                    session.setNozzleCount(saved.extruder, saved.count)
                } catch (_: EngineException) {
                    complete = false
                    valid = valid.copy(count = 0)
                }
            }
            valid.takeIf { it.kind.isNotEmpty() || it.count != 0 }
        }
        return complete
    }
}

/** Restore valid choices independently. Overrides are meaningful only on their original preset. */
internal fun EngineSession.restoreProfile(saved: Selections, hotends: HotendSettings): Boolean {
    var complete = true
    fun attempt(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (_: EngineException) {
        complete = false
        false
    }

    if (saved.printerModelId.isNotEmpty()) {
        val model = catalog().printerModelById(saved.printerModelId) ?: return false
        val size = saved.nozzle.takeIf { model.presetFor(it) != null } ?: model.defaultNozzle
        if (size != saved.nozzle) complete = false
        if (!attempt { selectPrinter(model, size) }) return false
        if (!hotends.applyTo(this)) complete = false
    } else {
        // Before the model picker, the preset name identified both printer and size.
        if (saved.printer.isNotEmpty() && !attempt { selectPrinter(saved.printer) }) return false
        for ((extruder, type) in saved.nozzleTypes) {
            if (attempt { setNozzleVolumeType(extruder, type) }) hotends.remember(catalog(), extruder, kind = type)
        }
    }
    if (saved.bedType.isNotEmpty()) attempt { setBedType(saved.bedType) }
    if (saved.process.isEmpty() || attempt { selectProcess(saved.process) }) {
        for ((key, value) in saved.processOverrides) attempt { setSetting(EngineSession.SCOPE_PROCESS, key, value) }
    }
    if (saved.filaments.isNotEmpty() && attempt { setFilaments(saved.filaments) }) {
        saved.filamentOverrides.take(saved.filaments.size).forEachIndexed { index, overrides ->
            for ((key, value) in overrides) attempt { setSetting(EngineSession.filamentScope(index), key, value) }
        }
    }
    return complete
}
