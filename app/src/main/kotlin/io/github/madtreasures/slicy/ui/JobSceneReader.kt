package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.core.history.SnapshotBed
import io.github.madtreasures.slicy.core.history.SnapshotCopy
import io.github.madtreasures.slicy.core.history.SnapshotException
import io.github.madtreasures.slicy.core.history.SnapshotHeader
import io.github.madtreasures.slicy.core.history.SnapshotMesh
import io.github.madtreasures.slicy.core.history.SnapshotVisitor
import io.github.madtreasures.slicy.core.history.layerRuns
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import io.github.madtreasures.slicy.gl.JobMesh
import io.github.madtreasures.slicy.gl.JobScene
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * Read a plate of [entry] off the UI thread: the started one, or another plate of the same file that
 * the printer prints. The visitor can see a partial file, so only publish its scene after the reader
 * has checked the final length and checksum.
 */
internal fun readJobScene(entry: JobEntry, plate: Int = entry.record.plate): JobScene? {
    val file = entry.snapshotForPlate(plate) ?: return null
    return try {
        val length = file.length()
        if (length <= 0L || length > JobSnapshot.MAX_BYTES + 4L) return null
        val recorded = if (plate == entry.record.plate) entry.record.snapshotBytes else entry.record.otherSnapshotBytes[plate] ?: 0L
        if (recorded > 0L && length != recorded) return null
        val reader = SceneReader(plate)
        file.inputStream().use { JobSnapshot.read(it, reader, length) }
        reader.scene()
    } catch (_: IOException) {
        // History can also lose a snapshot while the screen is opening it.
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private class SceneReader(private val plate: Int) : SnapshotVisitor {
    private lateinit var header: SnapshotHeader
    private val objects = ArrayList<List<Part>>()
    private val bodies = ArrayList<JobMesh>()

    /** For a job printed object after object, where the object of each run of layers lies; else empty. */
    private var runAreas = FloatArray(0)

    override fun header(header: SnapshotHeader) {
        if (plate < 1 || header.plate != plate) throw SnapshotException("Wrong plate")
        if (!header.totalHeight.isFinite() || header.totalHeight < 0f || header.layerHeights.any { !it.isFinite() || it < 0f }) {
            throw SnapshotException("Invalid print height")
        }
        this.header = header
        // Areas that do not fit the runs of the layers cannot tell which object is printed when: the bodies of such a
        // job are shown as not begun until it is finished.
        val areas = header.runAreas
        if (areas.size >= 8 && areas.size == 4 * layerRuns(header.layerHeights).size && areas.all { it.isFinite() }) runAreas = areas
    }

    override fun mesh(index: Int, mesh: SnapshotMesh) {
        if (mesh.positions.any { !it.isFinite() } || mesh.positions.size < 9 || mesh.indices.isEmpty() || mesh.indices.size % 3 != 0) {
            throw SnapshotException("Invalid mesh")
        }
        objects.add(mesh.partsForDisplay())
    }

    override fun copy(copy: SnapshotCopy) {
        if (copy.matrix.any { !it.isFinite() }) throw SnapshotException("Invalid transformation")
        // Each copy has its own placement. JobGeometry and GL share the arrays of its parts.
        val parts = objects[copy.mesh]
        val run = if (runAreas.isEmpty()) -1 else runOf(parts, copy.matrix)
        for (part in parts) {
            val color = header.filamentColors.getOrElse(part.filament - 1) { copy.color }
            // The engine fixes winding before export. Individual colour patches can be open.
            bodies.add(JobMesh(part.positions, part.indices, copy.matrix, color, outward = parts.size > 1, run = run))
        }
    }

    /**
     * The run of layers in which a copy is printed: the one whose lines lie most nearly where the
     * copy stands on the plate (the share that the two rectangles have in common of both
     * together). Objects that are printed one after the other stand apart. -1 if none is near it.
     */
    private fun runOf(parts: List<Part>, m: FloatArray): Int {
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (part in parts) {
            val p = part.positions
            for (i in 0 until p.size / 3) {
                val x = m[0] * p[i * 3] + m[4] * p[i * 3 + 1] + m[8] * p[i * 3 + 2] + m[12]
                val y = m[1] * p[i * 3] + m[5] * p[i * 3 + 1] + m[9] * p[i * 3 + 2] + m[13]
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (!(minX <= maxX && minY <= maxY)) return -1
        var best = -1
        var bestShare = 0f
        for (run in 0 until runAreas.size / 4) {
            val share = shared(minX, minY, maxX, maxY, runAreas[run * 4], runAreas[run * 4 + 1], runAreas[run * 4 + 2], runAreas[run * 4 + 3])
            if (share > bestShare) {
                bestShare = share
                best = run
            }
        }
        return best
    }

    fun scene(): JobScene? = if (bodies.isEmpty()) null else JobScene(
        bed = header.bed.toBed(),
        meshes = bodies,
        layerHeights = header.layerHeights.takeIf { it.isNotEmpty() },
        totalHeight = header.totalHeight,
    )
}

private fun SnapshotBed.toBed(): Bed {
    fun point(x: Float, y: Float): Point2 {
        if (!x.isFinite() || !y.isFinite()) throw SnapshotException("Invalid plate coordinate")
        return Point2(x.toDouble(), y.toDouble())
    }
    fun points(xy: FloatArray) = List(xy.size / 2) { point(xy[2 * it], xy[2 * it + 1]) }
    if (minX >= maxX || minY >= maxY || !height.isFinite() || extruderHeights.any { !it.isFinite() }) {
        throw SnapshotException("Invalid plate")
    }
    return Bed(
        min = point(minX, minY),
        max = point(maxX, maxY),
        height = height.toDouble(),
        area = points(area),
        extruderAreas = extruderAreas.map(::points),
        extruderHeights = extruderHeights.map { it.toDouble() },
        exclude = points(exclude),
    )
}

private class Part(val positions: FloatArray, val indices: IntArray, val filament: Int)

/**
 * How much two rectangles have in common, of both together (0..1). Each is widened by a millimetre
 * first: the lines of a wall lie half a line inside the surface, and a thin wall is a rectangle
 * without width.
 */
private fun shared(ax0: Float, ay0: Float, ax1: Float, ay1: Float, bx0: Float, by0: Float, bx1: Float, by1: Float): Float {
    val margin = 1f
    val width = min(ax1, bx1) - max(ax0, bx0) + 2 * margin
    val depth = min(ay1, by1) - max(ay0, by0) + 2 * margin
    if (!(width > 0f && depth > 0f)) return 0f
    val common = width * depth
    val a = (ax1 - ax0 + 2 * margin) * (ay1 - ay0 + 2 * margin)
    val b = (bx1 - bx0 + 2 * margin) * (by1 - by0 + 2 * margin)
    val share = common / (a + b - common)
    return if (share.isFinite()) share else 0f
}

/**
 * JobMesh has one colour, and its footprint includes every vertex. For a multi-part or painted
 * object, give each part just its own vertices. A single part can use both arrays as read.
 */
private fun SnapshotMesh.partsForDisplay(): List<Part> {
    if (parts.isEmpty()) return listOf(Part(positions, indices, 0))
    if (parts.size == 3 && parts[0] == 0 && parts[1] == indices.size) return listOf(Part(positions, indices, parts[2]))
    val result = ArrayList<Part>(parts.size / 3)
    val remap = IntArray(positions.size / 3)
    var first = 0
    for (p in parts.indices step 3) {
        val count = parts[p + 1]
        if (parts[p] != first || count % 3 != 0) throw SnapshotException("Invalid part range")
        val end = first + count
        if (count == 0) continue
        var vertices = 0
        val triangles = IntArray(count)
        for (i in first until end) {
            val vertex = indices[i]
            if (remap[vertex] == 0) {
                vertices++
                remap[vertex] = vertices
            }
            triangles[i - first] = remap[vertex] - 1
        }
        val xyz = FloatArray(3 * vertices)
        for (i in first until end) {
            val vertex = indices[i]
            val local = remap[vertex] - 1
            if (local < 0) continue
            positions.copyInto(xyz, local * 3, vertex * 3, vertex * 3 + 3)
            remap[vertex] = 0
        }
        result.add(Part(xyz, triangles, parts[p + 2]))
        first = end
    }
    if (first != indices.size) throw SnapshotException("Incomplete parts")
    return result
}
