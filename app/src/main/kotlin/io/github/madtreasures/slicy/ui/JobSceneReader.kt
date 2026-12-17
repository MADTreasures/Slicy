package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.core.history.SnapshotBed
import io.github.madtreasures.slicy.core.history.SnapshotCopy
import io.github.madtreasures.slicy.core.history.SnapshotException
import io.github.madtreasures.slicy.core.history.SnapshotHeader
import io.github.madtreasures.slicy.core.history.SnapshotMesh
import io.github.madtreasures.slicy.core.history.SnapshotVisitor
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import io.github.madtreasures.slicy.gl.JobMesh
import io.github.madtreasures.slicy.gl.JobScene
import java.io.IOException

/**
 * Read the started plate off the UI thread. The visitor can see a partial file, so only publish
 * its scene after the reader has checked the final length and checksum.
 */
internal fun readJobScene(entry: JobEntry): JobScene? {
    val file = entry.snapshot ?: return null
    return try {
        val length = file.length()
        if (length <= 0L || length > JobSnapshot.MAX_BYTES + 4L) return null
        if (entry.record.snapshotBytes > 0L && length != entry.record.snapshotBytes) return null
        val reader = SceneReader(entry.record.plate)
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

    override fun header(header: SnapshotHeader) {
        if (plate < 1 || header.plate != plate) throw SnapshotException("Wrong plate")
        if (!header.totalHeight.isFinite() || header.totalHeight < 0f || header.layerHeights.any { !it.isFinite() || it < 0f }) {
            throw SnapshotException("Invalid print height")
        }
        this.header = header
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
        for (part in parts) {
            val color = header.filamentColors.getOrElse(part.filament - 1) { copy.color }
            // The engine fixes winding before export. Individual colour patches can be open.
            bodies.add(JobMesh(part.positions, part.indices, copy.matrix, color, outward = parts.size > 1))
        }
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
