package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.ToolpathData
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How far a body reaches at every height, in 16 directions around the vertical axis: from this
 * the view knows where the light of the layer in work begins and ends, whatever side the body
 * is seen from. Heights are gathered in [BANDS] steps from the plate to the top.
 */
internal class Widths(val top: Float) {
    private val reach = FloatArray(BANDS * DIRECTIONS) { Float.NEGATIVE_INFINITY }
    private val sumX = DoubleArray(BANDS)
    private val sumY = DoubleArray(BANDS)
    private val count = IntArray(BANDS)
    private val step = if (top > 0f) top / BANDS else 1f

    /** The bands whose middle height lies between the two heights: first and last index (first > last: none). */
    fun bands(low: Float, high: Float, into: IntArray) {
        into[0] = max(ceil(low / step - 0.5f).toInt(), 0)
        into[1] = min(floor(high / step - 0.5f).toInt(), BANDS - 1)
    }

    fun middleOf(band: Int): Float = (band + 0.5f) * step

    fun bandOf(height: Float): Int = floor(height / step).toInt().coerceIn(0, BANDS - 1)

    /** A point of the body's surface at the height of a band. */
    fun add(band: Int, x: Float, y: Float) {
        sumX[band] += x.toDouble()
        sumY[band] += y.toDouble()
        count[band]++
        val at = band * DIRECTIONS
        for (k in 0 until DIRECTIONS) {
            val along = x * COS[k] + y * SIN[k]
            if (along > reach[at + k]) reach[at + k] = along
        }
    }

    /**
     * The body at a height, seen along a horizontal direction (dx, dy) of length 1: into [into]
     * go the middle of the body there (x, y), the greatest distance from the plate's origin
     * that it reaches along the direction, and the greatest against it. False where the body
     * has nothing at this height.
     */
    fun at(height: Float, dx: Float, dy: Float, into: FloatArray): Boolean {
        if (top <= 0f) return false
        val place = (height / step - 0.5f).coerceIn(0f, BANDS - 1f)
        var first = floor(place).toInt().coerceIn(0, BANDS - 1)
        var second = min(first + 1, BANDS - 1)
        var part = place - first
        if (count[first] == 0 && count[second] == 0) return false
        if (count[first] == 0) first = second
        if (count[second] == 0) second = first
        if (first == second) part = 0f
        var turn = atan2(dy, dx) / (2f * PI.toFloat()) * DIRECTIONS
        if (turn < 0f) turn += DIRECTIONS
        val k = floor(turn).toInt() % DIRECTIONS
        val between = turn - floor(turn)
        fun reachAt(band: Int, direction: Int): Float {
            val a = reach[band * DIRECTIONS + direction % DIRECTIONS]
            val b = reach[band * DIRECTIONS + (direction + 1) % DIRECTIONS]
            return a + (b - a) * between
        }
        into[0] = ((sumX[first] / count[first]) * (1f - part) + (sumX[second] / count[second]) * part).toFloat()
        into[1] = ((sumY[first] / count[first]) * (1f - part) + (sumY[second] / count[second]) * part).toFloat()
        into[2] = reachAt(first, k) * (1f - part) + reachAt(second, k) * part
        into[3] = reachAt(first, k + DIRECTIONS / 2) * (1f - part) + reachAt(second, k + DIRECTIONS / 2) * part
        return true
    }

    companion object {
        const val BANDS = 64
        const val DIRECTIONS = 16
        private val COS = FloatArray(DIRECTIONS) { cos(it * 2.0 * PI / DIRECTIONS).toFloat() }
        private val SIN = FloatArray(DIRECTIONS) { sin(it * 2.0 * PI / DIRECTIONS).toFloat() }
    }
}

/**
 * What has to be worked out before a job can be drawn: the edges of its bodies, where they
 * stand, and how wide they are at every height. For meshes of a million triangles that takes a
 * moment, so it is done once per scene and away from the GL thread.
 */
internal class JobGeometry private constructor(val scene: JobScene, made: Made) {
    /**
     * Works out what is drawn of [scene]. Without [wires] the edges of the bodies are left out:
     * they need the most memory, and a phone that has too little for them can still show the
     * bodies.
     */
    constructor(scene: JobScene, wires: Boolean = true) : this(scene, make(scene, wires, shapes = true))

    /** One body of the job. */
    class Part(
        val mesh: JobMesh,
        /** its edges in the form of [MeshEdges] */
        val wire: FloatArray,
        /** how long all its edges are together, on the plate (mm) */
        val wireLength: Float,
        /** its triangles run clockwise when seen from outside */
        val inverted: Boolean,
        /** where it stands on the plate: least x and y, greatest x and y (mm) */
        val footprint: FloatArray,
        /** its lowest and highest point on the plate (mm) */
        val bottom: Float,
        val summit: Float,
        val widths: Widths,
    )

    /** The bodies that can be drawn. */
    val parts: List<Part> = made.parts

    /** The tool paths, if they are what the view shows: a job without bodies. */
    val paths: ToolpathData? = made.paths
    val pathWidths: Widths? = made.pathWidths

    /** The frame around the printed objects (mm, on the plate). An empty job frames the plate. */
    val low: FloatArray = made.low
    val high: FloatArray = made.high

    /** Height of the finished print (mm). */
    val top: Float = scene.height

    /** Distance of the layer lines on the printed part (mm). */
    val layerStep: Float = if (scene.layerStep > 0.01f) scene.layerStep else DEFAULT_LAYER

    val isEmpty: Boolean get() = parts.isEmpty() && paths == null

    /**
     * The same job in another [look]: a scene with the same bodies, colours, tool paths and
     * layers, in which other kinds of line are hidden or the screen around has another colour.
     * Nothing has to be worked out for it.
     */
    fun restyled(look: JobScene): JobGeometry = JobGeometry(look, Made(parts, paths, pathWidths, low, high))

    private class Made(val parts: List<Part>, val paths: ToolpathData?, val pathWidths: Widths?, val low: FloatArray, val high: FloatArray)

    /** What is worked out of a mesh alone, whatever scene it is in. */
    private class Own(val wire: FloatArray, val volume: Double)

    companion object {
        /** the layer lines of a job whose layers are not known */
        private const val DEFAULT_LAYER = 0.2f

        private val EMPTY = FloatArray(0)

        /**
         * What was worked out of the meshes that are still in use, for every view that shows
         * them (a view that comes back to the screen, or a new one for the same job): by the
         * arrays themselves, and only as long as somebody holds them.
         */
        private val known = WeakHashMap<FloatArray, WeakHashMap<IntArray, Own>>()

        /**
         * A job of which only the plate is shown, with what is known of its layers: for a job
         * whose bodies cannot be shown.
         */
        fun bare(scene: JobScene): JobGeometry = JobGeometry(scene, make(scene, wires = false, shapes = false))

        private fun own(mesh: JobMesh, wires: Boolean): Own {
            synchronized(known) { known[mesh.positions]?.get(mesh.indices) }?.let { return it }
            if (!wires) return Own(EMPTY, volume(mesh))
            // worked out outside the lock: another thread that wants the same may do it a second time, which is harmless
            val own = Own(MeshEdges.wireframe(mesh.positions, mesh.indices), volume(mesh))
            synchronized(known) { known.getOrPut(mesh.positions) { WeakHashMap() }[mesh.indices] = own }
            return own
        }

        private fun make(scene: JobScene, wires: Boolean, shapes: Boolean): Made {
            val top = scene.height
            val boxLow = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
            val boxHigh = floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)

            val made = ArrayList<Part>()
            if (shapes) {
                for (mesh in scene.meshes) {
                    if (mesh.matrix.size < 16 || !usable(mesh)) continue
                    // copies of an object share their arrays: their edges are looked for once
                    val own = own(mesh, wires)
                    val world = onPlate(mesh)
                    val footprint = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
                    var bottom = Float.POSITIVE_INFINITY
                    var summit = Float.NEGATIVE_INFINITY
                    for (i in 0 until world.size / 3) {
                        for (axis in 0 until 3) {
                            val v = world[i * 3 + axis]
                            if (v < boxLow[axis]) boxLow[axis] = v
                            if (v > boxHigh[axis]) boxHigh[axis] = v
                        }
                        footprint[0] = min(footprint[0], world[i * 3])
                        footprint[1] = min(footprint[1], world[i * 3 + 1])
                        footprint[2] = max(footprint[2], world[i * 3])
                        footprint[3] = max(footprint[3], world[i * 3 + 1])
                        bottom = min(bottom, world[i * 3 + 2])
                        summit = max(summit, world[i * 3 + 2])
                    }
                    val inverted = (!mesh.outward && own.volume < 0.0) != Mat4.mirrors(mesh.matrix)
                    made.add(Part(mesh, own.wire, lengthOf(own.wire, mesh.matrix), inverted, footprint, bottom, summit, widthsOf(world, mesh.indices, top)))
                }
            }

            var paths: ToolpathData? = null
            var pathWidths: Widths? = null
            val lines = scene.toolpaths
            if (shapes && made.isEmpty() && lines != null && lines.vertexCount > 0 && lines.layerCount > 0) {
                paths = lines
                val widths = Widths(top)
                val p = lines.positions
                // A purge line on the edge of a large bed can make a small part barely visible.
                // Frame the model and its supports. Keep every line for viewing when zoomed out.
                // G-code without role annotations still uses the full extrusion bounds.
                val objectLow = boxLow.copyOf()
                val objectHigh = boxHigh.copyOf()
                for (i in 0 until lines.vertexCount) {
                    val x = p[i * 3]
                    val y = p[i * 3 + 1]
                    val z = p[i * 3 + 2]
                    if (x < boxLow[0]) boxLow[0] = x
                    if (y < boxLow[1]) boxLow[1] = y
                    if (z < boxLow[2]) boxLow[2] = z
                    if (x > boxHigh[0]) boxHigh[0] = x
                    if (y > boxHigh[1]) boxHigh[1] = y
                    if (z > boxHigh[2]) boxHigh[2] = z
                    val role = lines.roles.getOrNull(i)?.toInt() ?: 0
                    if (role in 1..11 || role in 14..17) {
                        for (axis in 0..2) {
                            val value = p[3 * i + axis]
                            objectLow[axis] = min(objectLow[axis], value)
                            objectHigh[axis] = max(objectHigh[axis], value)
                        }
                    }
                    if (top > 0f) widths.add(widths.bandOf(z), x, y)
                }
                if (objectLow[0] < objectHigh[0] && objectLow[1] < objectHigh[1]) {
                    objectLow.copyInto(boxLow)
                    objectHigh.copyInto(boxHigh)
                }
                pathWidths = widths
            }

            if (boxLow[0] > boxHigh[0] || (0 until 3).any { boxLow[it].isNaN() || boxHigh[it].isNaN() || boxLow[it].isInfinite() || boxHigh[it].isInfinite() }) {
                // nothing to show but the plate
                val bed = scene.bed
                boxLow[0] = bed.min.x.toFloat()
                boxLow[1] = bed.min.y.toFloat()
                boxLow[2] = 0f
                boxHigh[0] = bed.max.x.toFloat()
                boxHigh[1] = bed.max.y.toFloat()
                boxHigh[2] = 0.2f * max(bed.width, bed.depth).toFloat()
            }
            // what is printed stands on the plate, and the finished print may be taller than what is known of it
            boxLow[2] = min(boxLow[2], 0f)
            boxHigh[2] = max(boxHigh[2], top)
            return Made(made, paths, pathWidths, boxLow, boxHigh)
        }

        /** A mesh whose triangles name corners that do not exist cannot be handed to OpenGL. */
        private fun usable(mesh: JobMesh): Boolean {
            val corners = mesh.positions.size / 3
            if (corners < 3 || mesh.indices.size < 3) return false
            for (index in mesh.indices) if (index < 0 || index >= corners) return false
            return true
        }

        /** Six times the volume that the triangles enclose; negative if they are turned inside out. */
        private fun volume(mesh: JobMesh): Double {
            val p = mesh.positions
            val t = mesh.indices
            // measured from a corner of the body, so that a body far from its origin loses no precision
            val ox = p[0].toDouble()
            val oy = p[1].toDouble()
            val oz = p[2].toDouble()
            var sum = 0.0
            var i = 0
            while (i + 2 < t.size) {
                val a = t[i] * 3
                val b = t[i + 1] * 3
                val c = t[i + 2] * 3
                val ax = p[a] - ox
                val ay = p[a + 1] - oy
                val az = p[a + 2] - oz
                val bx = p[b] - ox
                val by = p[b + 1] - oy
                val bz = p[b + 2] - oz
                val cx = p[c] - ox
                val cy = p[c + 1] - oy
                val cz = p[c + 2] - oz
                sum += ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz) + az * (bx * cy - by * cx)
                i += 3
            }
            return sum
        }

        /** The length of all edges together once the matrix has placed them on the plate (mm). */
        private fun lengthOf(wire: FloatArray, m: FloatArray): Float {
            var sum = 0.0
            var i = 0
            while (i + 5 < wire.size) {
                val dx = wire[i + 3] - wire[i]
                val dy = wire[i + 4] - wire[i + 1]
                val dz = wire[i + 5] - wire[i + 2]
                val x = m[0] * dx + m[4] * dy + m[8] * dz
                val y = m[1] * dx + m[5] * dy + m[9] * dz
                val z = m[2] * dx + m[6] * dy + m[10] * dz
                sum += sqrt((x * x + y * y + z * z).toDouble())
                i += MeshEdges.STRIDE
            }
            return if (sum.isFinite()) sum.toFloat() else 0f
        }

        private fun onPlate(mesh: JobMesh): FloatArray {
            val m = mesh.matrix
            val p = mesh.positions
            val out = FloatArray(p.size / 3 * 3)
            for (i in 0 until p.size / 3) {
                val x = p[i * 3]
                val y = p[i * 3 + 1]
                val z = p[i * 3 + 2]
                out[i * 3] = m[0] * x + m[4] * y + m[8] * z + m[12]
                out[i * 3 + 1] = m[1] * x + m[5] * y + m[9] * z + m[13]
                out[i * 3 + 2] = m[2] * x + m[6] * y + m[10] * z + m[14]
            }
            return out
        }

        /** Cuts the body at the height of every band and notes where its surface is met. */
        private fun widthsOf(world: FloatArray, indices: IntArray, top: Float): Widths {
            val widths = Widths(top)
            if (top <= 0f) return widths
            val bands = IntArray(2)
            var i = 0
            while (i + 2 < indices.size) {
                val a = indices[i] * 3
                val b = indices[i + 1] * 3
                val c = indices[i + 2] * 3
                i += 3
                val za = world[a + 2]
                val zb = world[b + 2]
                val zc = world[c + 2]
                widths.bands(min(za, min(zb, zc)), max(za, max(zb, zc)), bands)
                for (band in bands[0]..bands[1]) {
                    val height = widths.middleOf(band)
                    cut(world, a, b, height, widths, band)
                    cut(world, b, c, height, widths, band)
                    cut(world, c, a, height, widths, band)
                }
            }
            return widths
        }

        private fun cut(world: FloatArray, p: Int, q: Int, height: Float, widths: Widths, band: Int) {
            val zp = world[p + 2]
            val zq = world[q + 2]
            if (zp == zq || (zp - height) * (zq - height) > 0f) return
            val t = (height - zp) / (zq - zp)
            widths.add(band, world[p] + (world[q] - world[p]) * t, world[p + 1] + (world[q + 1] - world[p + 1]) * t)
        }
    }
}
