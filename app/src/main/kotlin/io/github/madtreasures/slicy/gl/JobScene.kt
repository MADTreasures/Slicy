package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.core.history.layerRuns
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.ToolpathData
import kotlin.math.max
import kotlin.math.min

/** One body of a print job. Copies of an object may share their arrays: they are worked on once then. */
class JobMesh(
    /** x, y, z of every corner */
    val positions: FloatArray,
    /** three corners per triangle */
    val indices: IntArray,
    /** 4x4 transformation from the coordinates of the corners to those of the plate (mm), column after column */
    val matrix: FloatArray = Mat4.identity(),
    /** ARGB colour of what is printed of the body; 0: the colours of the app, from cyan to purple */
    val color: Int = 0,
    /** The source guarantees outward winding, even on an open patch with no enclosed volume. */
    val outward: Boolean = false,
    /**
     * For a job printed object after object: the run of its layers in which the body is printed
     * (see [JobScene.runs]), from 0; -1 if not known.
     */
    val run: Int = -1,
)

/** What the 3D view of a print job shows, as one unchangeable value. */
class JobScene(
    val bed: Bed = Bed.DEFAULT,
    val meshes: List<JobMesh> = emptyList(),
    /** the lines the printer draws; shown for a job of which no [meshes] are known */
    val toolpaths: ToolpathData? = null,
    /**
     * for every layer the height (mm above the plate) at which it is finished, from the first layer
     * up; null if not known. Without it, the heights of the layers of [toolpaths] are taken.
     */
    val layerHeights: FloatArray? = null,
    /** height of the finished print (mm); 0: as tall as the meshes, tool paths or layers are */
    val totalHeight: Float = 0f,
    /** kinds of line of the tool paths that are not shown */
    val hiddenRoles: Set<Int> = emptySet(),
    /** ARGB colour of the screen around the view, which the picture goes over into at its borders */
    val background: Int = Palette.BACKGROUND,
) {
    /** The heights of the layers: as given, or those of the tool paths; null if neither is known. */
    private val layers: FloatArray? = layerHeights?.takeIf { it.isNotEmpty() } ?: toolpaths?.layerZ?.takeIf { it.isNotEmpty() }

    /**
     * Where each run of rising heights begins in the layers: one run for a job printed layer by
     * layer over the whole plate, one per object for a job printed object after object, none if
     * no layers are known.
     */
    internal val runs: IntArray by lazy { layers?.let(::layerRuns) ?: IntArray(0) }

    /** The height of the finished print in mm above the plate; 0 for a job of which nothing is known. */
    val height: Float by lazy {
        val known = when {
            totalHeight > 0f && totalHeight.isFinite() -> totalHeight
            layerHeights != null && layerHeights.isNotEmpty() -> highest(layerHeights)
            meshes.isNotEmpty() -> meshes.maxOf { top(it) }
            toolpaths != null && toolpaths.layerCount > 0 -> highest(toolpaths.layerZ)
            else -> 0f
        }
        // numbers that are none make no height
        if (known.isFinite()) max(known, 0f) else 0f
    }

    /** The last layer, or for a job printed object after object the highest last layer of an object. */
    private fun highest(heights: FloatArray): Float {
        var top = heights[heights.size - 1]
        val starts = layerRuns(heights)
        for (run in 1 until starts.size) {
            val end = heights[starts[run] - 1]
            if (end > top) top = end
        }
        return top
    }

    private fun top(mesh: JobMesh): Float {
        val m = mesh.matrix
        if (m.size < 16) return 0f
        val p = mesh.positions
        var top = Float.NEGATIVE_INFINITY
        for (i in 0 until p.size / 3) {
            val z = m[2] * p[i * 3] + m[6] * p[i * 3 + 1] + m[10] * p[i * 3 + 2] + m[14]
            if (z > top) top = z
        }
        return if (top.isInfinite()) 0f else top
    }

    /**
     * The height (mm above the plate) up to which the job is printed while the printer works on
     * [layer] (counted from 1, as printers report it) of [totalLayers]. With [layerHeights], or
     * else the layers of the [toolpaths], it is the height of that layer; without either, the
     * layers are taken to be equally thick.
     */
    fun heightOfLayer(layer: Int, totalLayers: Int): Float {
        if (layer <= 0) return 0f
        val heights = layers
        if (heights != null) return heights[indexOfLayer(heights, layer, totalLayers)]
        if (totalLayers <= 0) return 0f
        return height * min(layer, totalLayers) / totalLayers
    }

    /** Where in [heights] the layer the printer works on is ([layer] from 1). */
    private fun indexOfLayer(heights: FloatArray, layer: Int, totalLayers: Int): Int {
        // If the printer counts other layers than the list has (another file, a job started in the middle),
        // the layer is looked up at the same part of the way.
        val index = if (totalLayers <= 0 || totalLayers == heights.size) {
            layer - 1
        } else {
            ((min(layer, totalLayers).toLong() * heights.size + totalLayers - 1) / totalLayers).toInt() - 1
        }
        return index.coerceIn(0, heights.size - 1)
    }

    /**
     * For a job printed object after object, the run of layers ([runs]) in which the printer works
     * on [layer] of [totalLayers]: the objects of the runs before it are finished, those after it
     * not begun. -1 for a job printed layer by layer over the whole plate, or before its first layer.
     */
    internal fun runOfLayer(layer: Int, totalLayers: Int): Int {
        val heights = layers
        val starts = runs
        if (heights == null || starts.size <= 1 || layer <= 0) return -1
        val index = indexOfLayer(heights, layer, totalLayers)
        var run = 0
        while (run + 1 < starts.size && starts[run + 1] <= index) run++
        return run
    }

    /**
     * The height (mm above the plate) at which the layer that reaches up to [height] begins: where
     * the layer below it is finished, or the plate under the first layer. Without known layers it
     * is taken to be [usual] thick. With a [run] (see [runOfLayer]) only the layers of its object count.
     */
    internal fun layerStart(height: Float, usual: Float, run: Int = -1): Float {
        val heights = layers ?: return if (usual > 0f) max(height - usual, 0f) else 0f
        val starts = runs
        val first = if (run in starts.indices) starts[run] else 0
        val end = if (run in starts.indices && run + 1 < starts.size) starts[run + 1] else heights.size
        // every height is looked at rather than searched for: a list with numbers that are none or out of order in it must not mislead
        var start = 0f
        for (i in first until end) {
            val top = heights[i]
            if (top < height - LAYER_APART_MM && top > start) start = top
        }
        return start
    }

    /** The usual distance between two layers in mm, or 0 if no layers are known. */
    internal val layerStep: Float by lazy {
        val heights = layers?.takeIf { it.size >= 2 }
        if (heights == null) {
            0f
        } else {
            // the first layer is often thicker, and single layers may differ: the middle one of all steps counts
            val steps = FloatArray(heights.size - 1) { heights[it + 1] - heights[it] }
            steps.sort()
            val middle = steps[steps.size / 2]
            if (middle.isFinite()) max(middle, 0f) else 0f
        }
    }
}

/** two heights that are closer than this (mm) are the same layer */
private const val LAYER_APART_MM = 0.0005f

/** How far a job is printed. */
class JobProgress private constructor(private val kind: Int, private val height: Float, private val layer: Int, private val totalLayers: Int) {
    /** The height (mm) up to which [scene] is printed, and whether the place where the printer works is to glow. */
    internal fun resolve(scene: JobScene): Pair<Float, Boolean> {
        val (mm, glows) = when (kind) {
            NOTHING -> Pair(0f, false)
            FINISHED -> Pair(scene.height, false)
            LAYER -> Pair(scene.heightOfLayer(layer, totalLayers).coerceIn(0f, scene.height), layer > 0)
            else -> Pair(if (scene.height > 0f) height.coerceIn(0f, scene.height) else height, true)
        }
        // a list of layers with numbers that are none in it must not stop the view
        return Pair(if (mm.isFinite()) mm else 0f, glows)
    }

    /**
     * For a job printed object after object, the run of layers in which the printer works (see
     * [JobScene.runOfLayer]): the height of [resolve] holds for its bodies alone. -1 if it holds for
     * all of them.
     */
    internal fun run(scene: JobScene): Int = if (kind == LAYER) scene.runOfLayer(layer, totalLayers) else -1

    override fun equals(other: Any?): Boolean =
        other is JobProgress && other.kind == kind && other.height == height && other.layer == layer && other.totalLayers == totalLayers

    override fun hashCode(): Int = ((kind * 31 + height.hashCode()) * 31 + layer) * 31 + totalLayers

    override fun toString(): String = when (kind) {
        NOTHING -> "JobProgress(nothing)"
        FINISHED -> "JobProgress(finished)"
        LAYER -> "JobProgress(layer $layer of $totalLayers)"
        else -> "JobProgress($height mm)"
    }

    companion object {
        private const val NOTHING = 0
        private const val FINISHED = 1
        private const val HEIGHT = 2
        private const val LAYER = 3

        /** Nothing is printed yet: the whole job is shown as what is to come. */
        val NONE = JobProgress(NOTHING, 0f, 0, 0)

        /** The job is finished: all of it is shown as printed. */
        val DONE = JobProgress(FINISHED, 0f, 0, 0)

        /** No print is taller than this (mm); a height beyond it comes from a mistake, and the view must not chase it. */
        internal const val TALLEST = 10_000f

        /** The job is printed up to this height (mm above the plate); a height that is none counts as 0. */
        fun height(mm: Float): JobProgress = JobProgress(HEIGHT, if (mm.isNaN()) 0f else mm.coerceIn(0f, TALLEST), 0, 0)

        /** The printer works on this layer (counted from 1) of so many; see [JobScene.heightOfLayer]. */
        fun layer(layer: Int, totalLayers: Int): JobProgress = JobProgress(LAYER, 0f, layer, totalLayers)
    }
}
