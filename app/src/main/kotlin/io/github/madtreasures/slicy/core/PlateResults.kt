package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.core.history.JobSnapshot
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

/** Only for selection and cancellation, which never edit the model stored in the file. */
internal fun Scene.matchesArchive(previous: Map<Int, SliceOutcome>, bytes: Long): Boolean {
    if (bytes <= 0) return false
    val printable = previous.filterValues { it.result.printable }
    val valid = plates.filter { it.sliced && it.summary?.printable == true }
    if (valid.isEmpty() || valid.size != printable.size) return false
    return valid.all { plate ->
        val archived = printable[plate.index]?.result
        archived != null && archived.size == bytes && archived.copy(output = "", size = 0) == plate.summary
    }
}

/**
 * The fingerprints live in the engine. Only a plate with a valid summary there can contribute
 * to a preview or a print. Cache the small height arrays for history, never a list of tool paths.
 */
internal fun Scene.sliceOutcomes(
    previous: Map<Int, SliceOutcome>,
    removedPlate: Int,
    file: File,
    bytes: Long,
    name: String,
    serial: Long,
    load: (Int) -> ToolpathData?,
): Map<Int, SliceOutcome> = buildMap {
    for (plate in plates) {
        val result = plate.summary ?: continue
        if (!plate.sliced) continue
        val index = plate.index
        val oldIndex = if (removedPlate in 0..index) index + 1 else index
        val old = previous[oldIndex]?.takeIf { it.result.copy(output = "", size = 0) == result }
        val current = index == currentPlate
        val paths = when {
            current -> old?.toolpaths ?: load(index)
            old?.layerHeights == null && result.layers <= JobSnapshot.MAX_LAYERS -> load(index)
            else -> null
        }
        val heights = (paths?.layerZ ?: old?.layerHeights)?.takeIf { it.size <= JobSnapshot.MAX_LAYERS }
        val exported = if (bytes > 0) result.copy(output = file.absolutePath, size = bytes) else result
        put(index, SliceOutcome(exported, paths.takeIf { current }, file, name, serial, index, heights))
    }
}
