package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.core.history.runAreasOf
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.ToolpathData
import java.io.File

/** Both indices refer to the whole project, including copies on other plates. */
internal fun EngineState.selectCopy(objectIndex: Int, instanceIndex: Int): EngineState {
    val copies = scene.objects.getOrNull(objectIndex)?.instances.orEmpty()
    val selected = copies.firstOrNull { it.plate == scene.currentPlate && it.index == instanceIndex }
        ?: copies.firstOrNull { it.plate == scene.currentPlate }
        ?: return copy(selectedObject = -1, selectedInstance = 0)
    return copy(selectedObject = objectIndex, selectedInstance = selected.index)
}

/** A failed, nonempty plate stays selected so that its problem remains visible. */
internal fun Scene.plateAfterSliceAll(): Int {
    if (plates.getOrNull(currentPlate)?.isEmpty != true) return currentPlate
    return plates.firstOrNull { it.sliced }?.index ?: currentPlate
}

/**
 * Whether the file of [bytes] bytes holds the G-code of exactly the plates that are valid now. It
 * says nothing about the model stored in the file: selection and cancellation never edit that, and
 * after an edit the caller has to note that the model in the file is the older one.
 * @param sized false while the results of [previous] do not carry the size of the file, because the
 * model in it is the older one
 */
internal fun Scene.matchesArchive(previous: Map<Int, SliceOutcome>, bytes: Long, sized: Boolean = true): Boolean {
    if (bytes <= 0) return false
    val printable = previous.filterValues { it.result.printable }
    val valid = plates.filter { it.sliced && it.summary?.printable == true }
    if (valid.isEmpty() || valid.size != printable.size) return false
    return valid.all { plate ->
        val archived = printable[plate.index]?.result
        archived != null && (!sized || archived.size == bytes) && archived.copy(output = "", size = 0) == plate.summary
    }
}

/** Whether the plate on the screen has a result. Only from such a plate the print file is saved or sent. */
internal fun Scene.showsResult(): Boolean = plates.getOrNull(currentPlate)?.let { it.sliced && it.summary != null } == true

/**
 * A cancel stopped the writing of the file, so that it is still the one of [previous]: whether all
 * that it holds is still valid. Plates that have been sliced since are not in it; they do not
 * count. Only for a slicing run, which never edits the model stored in the file.
 */
internal fun Scene.keepsArchive(previous: Map<Int, SliceOutcome>, bytes: Long): Boolean {
    if (bytes <= 0) return false
    val archived = previous.filterValues { it.result.printable && it.result.size == bytes }
    if (archived.isEmpty()) return false
    return archived.all { (index, outcome) ->
        val plate = plates.getOrNull(index)
        plate != null && plate.sliced && outcome.result.copy(output = "", size = 0) == plate.summary
    }
}

/**
 * The fingerprints live in the engine. Only a plate with a valid summary there can contribute
 * to a preview or a print. Cache the small height arrays for history, never a list of tool paths.
 * @param behind the file is not the one of these plates, but at best the one of [previous] (see
 * [keepsArchive]): a plate that is not in it has no result to show, since that could be neither
 * saved nor sent. Slicing it again brings it back.
 */
internal fun Scene.sliceOutcomes(
    previous: Map<Int, SliceOutcome>,
    removedPlate: Int,
    file: File,
    bytes: Long,
    name: String,
    serial: Long,
    behind: Boolean = false,
    load: (Int) -> ToolpathData?,
): Map<Int, SliceOutcome> = buildMap {
    for (plate in plates) {
        val result = plate.summary ?: continue
        if (!plate.sliced) continue
        val index = plate.index
        val oldIndex = if (removedPlate in 0..index) index + 1 else index
        val old = previous[oldIndex]?.takeIf { it.result.copy(output = "", size = 0) == result }
        // (a result that cannot be printed is in no file anyway)
        if (behind && (old == null || (result.printable && (bytes <= 0 || old.result.size != bytes)))) continue
        val current = index == currentPlate
        val paths = when {
            current -> old?.toolpaths ?: load(index)
            old?.layerHeights == null && result.layers <= JobSnapshot.MAX_LAYERS -> load(index)
            else -> null
        }
        val heights = (paths?.layerZ ?: old?.layerHeights)?.takeIf { it.size <= JobSnapshot.MAX_LAYERS }
        // where the objects of a plate printed object after object lie: found with the heights, kept with them
        val areas = (if (paths != null) runAreasOf(paths) else old?.runAreas)?.takeIf { heights != null }
        val exported = if (bytes > 0) result.copy(output = file.absolutePath, size = bytes) else result
        put(index, SliceOutcome(exported, paths.takeIf { current }, file, name, serial, index, heights, areas))
    }
}

/**
 * The tool paths of a plate for its preview, null if they cannot be had: they are large. A cancel
 * stops reading them as it stops the slicing, but the plate has its result and that is shown. What
 * a cancel stopped is therefore read once more: a preview is missing for lack of memory only.
 */
internal fun previewOrNull(read: () -> ToolpathData): ToolpathData? = try {
    try {
        read()
    } catch (e: EngineException) {
        if (e.code != EngineException.CANCELED) throw e
        read()
    }
} catch (e: Throwable) {
    null // A missing preview must not prevent printing the valid G-code.
}
