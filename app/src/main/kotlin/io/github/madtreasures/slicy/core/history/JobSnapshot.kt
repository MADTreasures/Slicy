package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.engine.ToolpathData
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** A snapshot that is broken, of another version, or larger than the limits. */
class SnapshotException(message: String) : IOException(message)

/** The build plate of a snapshot, in mm. Polygons are x, y pairs. */
class SnapshotBed(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    val height: Float,
    /** the outline of the plate; empty for a rectangle from min to max */
    val area: FloatArray,
    /** per nozzle the part of the plate that it reaches, left nozzle first */
    val extruderAreas: List<FloatArray>,
    val extruderHeights: FloatArray,
    /** corners of rectangles that the printer needs for itself, four points each */
    val exclude: FloatArray,
)

/** What a snapshot holds besides its bodies. */
class SnapshotHeader(
    val plate: Int,
    val bed: SnapshotBed,
    /** for every layer the height (mm above the plate) at which it is finished, from the first layer up */
    val layerHeights: FloatArray,
    /** height of the finished print, mm */
    val totalHeight: Float,
    /** ARGB colour of every filament of the project, by its number minus 1 */
    val filamentColors: IntArray,
    val meshCount: Int,
    val copyCount: Int,
    /**
     * for a job printed object after object: per run of [layerHeights] (see [layerRuns]) the
     * rectangle that the lines of its object take up on the plate, as least x, least y, greatest
     * x, greatest y (mm); empty for a job printed layer by layer over the whole plate, or if not known
     */
    val runAreas: FloatArray = FloatArray(0),
)

/**
 * Where the runs of rising heights in a list of layers (see [SnapshotHeader.layerHeights]) begin.
 * A job printed layer by layer over the whole plate has one run. One printed object after object
 * ("by object") has a run per copy of an object: the printer goes back to the plate for the next
 * one, and counts its layers on from those of the one before. Empty for an empty list.
 */
fun layerRuns(heights: FloatArray): IntArray {
    if (heights.isEmpty()) return IntArray(0)
    var count = 1
    for (i in 1 until heights.size) if (heights[i] < heights[i - 1] - RUN_DROP_MM) count++
    val starts = IntArray(count)
    var run = 1
    for (i in 1 until heights.size) if (heights[i] < heights[i - 1] - RUN_DROP_MM) starts[run++] = i
    return starts
}

/** a height lower than the one before by more than this (mm) is the first layer of another object */
private const val RUN_DROP_MM = 0.0005f

/**
 * For a job printed object after object, the area of every run of the layers of [paths] (see
 * [SnapshotHeader.runAreas]): where its walls and infill lie, or where all its lines lie if it has
 * none of these. Null for a job with one run of layers, or for tool paths that do not fit together.
 */
fun runAreasOf(paths: ToolpathData): FloatArray? {
    val starts = layerRuns(paths.layerZ)
    val layers = paths.layerCount
    if (starts.size <= 1 || paths.layerIndexEnd.size != layers) return null
    val indices = paths.indices
    val positions = paths.positions
    val vertices = paths.vertexCount
    val areas = FloatArray(starts.size * 4)
    for ((run, first) in starts.withIndex()) {
        val end = if (run + 1 < starts.size) starts[run + 1] else layers
        val from = if (first == 0) 0 else paths.layerIndexEnd[first - 1]
        val until = paths.layerIndexEnd[end - 1]
        if (from < 0 || until > indices.size || from > until) return null
        // the walls and infill of the object (kinds 1 to 11 of the slicer); not its brim, supports or a purge line
        for (objectsOnly in booleanArrayOf(true, false)) {
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (i in from until until) {
                val vertex = indices[i]
                if (vertex < 0 || vertex >= vertices) continue
                if (objectsOnly && paths.roles.getOrNull(vertex)?.toInt() !in 1..11) continue
                val x = positions[vertex * 3]
                val y = positions[vertex * 3 + 1]
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
            if (minX <= maxX && minY <= maxY && minX.isFinite() && minY.isFinite() && maxX.isFinite() && maxY.isFinite()) {
                floatArrayOf(minX, minY, maxX, maxY).copyInto(areas, run * 4)
                break
            }
            if (!objectsOnly) return null
        }
    }
    return areas
}

/**
 * The triangles of one object, in its own coordinates.
 * @param parts three numbers per part: its first index, its number of indices and its filament (1-based)
 */
class SnapshotMesh(val positions: FloatArray, val indices: IntArray, val parts: IntArray)

/**
 * One copy of an object on the plate.
 * @param mesh the number of its [SnapshotMesh] in the file, from 0
 * @param filament the filament of the object (1-based)
 * @param color ARGB colour of that filament
 * @param matrix 4×4 transformation from the mesh to the plate (mm), column-major
 */
class SnapshotCopy(val mesh: Int, val filament: Int, val color: Int, val matrix: FloatArray)

/** A whole snapshot, read at once. */
class Snapshot(val header: SnapshotHeader, val meshes: List<SnapshotMesh>, val copies: List<SnapshotCopy>)

/** Receives a snapshot part by part while it is read, so that a large one never has to be in memory whole. */
interface SnapshotVisitor {
    fun header(header: SnapshotHeader)

    /** [index] counts from 0, in the order of the file */
    fun mesh(index: Int, mesh: SnapshotMesh)

    fun copy(copy: SnapshotCopy)
}

/** What a snapshot is written from: the plate that was sent, with the bodies one after the other. */
class SnapshotSource(
    val header: SnapshotHeader,
    /** called once per mesh, in order, while the file is written; [SnapshotHeader.meshCount] of them */
    val mesh: (Int) -> SnapshotMesh,
    val copies: List<SnapshotCopy>,
    /** Known size for checking free space without reading the meshes a second time. */
    val byteSize: Long? = null,
)

/**
 * The plate of a job as a compact binary file, so that the job can be shown in 3D later without
 * slicing anything again.
 *
 * Layout (all numbers little-endian; i32 = 32-bit integer, f32 = 32-bit float):
 * ```
 * "SLSN"  version:u16 (1 or 2)  reserved:u16 (0)
 * plate:i32  totalHeight:f32  layerCount:i32  filamentCount:i32  meshCount:i32  copyCount:i32
 * bed:    minX minY maxX maxY height:f32
 *         areaPoints:i32 (x y:f32)*  extruderAreaCount:i32 (points:i32 (x y:f32)*)*
 *         extruderHeightCount:i32 f32*  excludePoints:i32 (x y:f32)*
 * layers: f32 * layerCount
 * colours: ARGB:i32 * filamentCount
 * runs (version 2 only): runCount:i32 (minX minY maxX maxY:f32) * runCount
 * meshes: (vertexCount:i32 indexCount:i32 partCount:i32 positions:f32*3v indices:i32*n parts:i32*3p) * meshCount
 * copies: (mesh:i32 filament:i32 colour:i32 matrix:f32*16) * copyCount
 * crc32:u32 of everything before it
 * ```
 * A reader refuses a file of another version, with counts beyond the limits below or beyond the
 * size of the file, with an index that names no vertex of its mesh or a part that reaches beyond its
 * indices, or with a checksum that does not fit; so does the writer for such a plate. What a reader
 * hands on can be drawn as it is: every index names a vertex, and every part lies within the
 * indices. The filament numbers of parts and copies are not checked against the colours: take the
 * colour of a number that has none from the copy.
 *
 * Only a plate with [SnapshotHeader.runAreas] is written as version 2: every other one is written as
 * it always was, so that an older version of the app still reads it.
 */
object JobSnapshot {
    const val VERSION = 1
    const val FILE_NAME = "scene.bin"

    /** the version of a snapshot with [SnapshotHeader.runAreas] */
    private const val VERSION_WITH_RUNS = 2

    private val MAGIC = byteArrayOf('S'.code.toByte(), 'L'.code.toByte(), 'S'.code.toByte(), 'N'.code.toByte())

    /** A snapshot is never larger than this; the history keeps less than this of all of them together. */
    const val MAX_BYTES = 300L * 1024 * 1024
    const val MAX_MESHES = 4096
    const val MAX_COPIES = 16384
    const val MAX_LAYERS = 200_000
    const val MAX_FILAMENTS = 64
    const val MAX_POINTS = 100_000
    const val MAX_AREAS = 16
    const val MAX_VERTICES = 1 shl 25
    const val MAX_INDICES = 3 * (1 shl 25)
    const val MAX_PARTS = 65_536

    /**
     * Bytes the file of a snapshot will take, without writing it: for [header], meshes of the sizes in
     * [meshSizes] (vertices, indices, parts each) and [copies] copies.
     */
    fun sizeOf(header: SnapshotHeader, meshSizes: List<Triple<Int, Int, Int>>, copies: Int): Long {
        val bed = header.bed
        var bytes = 4L + 2 + 2 + 4 * 6
        bytes += 4 * 5 + 4 + 4L * bed.area.size + 4 + bed.extruderAreas.sumOf { 4 + 4L * it.size } + 4 + 4L * bed.extruderHeights.size + 4 + 4L * bed.exclude.size
        bytes += 4L * header.layerHeights.size + 4L * header.filamentColors.size
        if (header.runAreas.isNotEmpty()) bytes += 4 + 4L * header.runAreas.size
        for ((vertices, indices, parts) in meshSizes) bytes += 12 + 12L * vertices + 4L * indices + 12L * parts
        bytes += copies * (12L + 64)
        return bytes + 4
    }

    /**
     * Writes the snapshot of [source] to [out], mesh after mesh.
     * @throws SnapshotException if it would break the limits; what was written then is of no use
     */
    fun write(out: OutputStream, source: SnapshotSource) {
        val header = source.header
        if (header.meshCount !in 0..MAX_MESHES) throw SnapshotException("${header.meshCount} meshes")
        if (header.copyCount != source.copies.size) throw SnapshotException("copies do not match the header")
        if (header.copyCount > MAX_COPIES) throw SnapshotException("too many copies")
        if (header.layerHeights.size > MAX_LAYERS) throw SnapshotException("too many layers")
        if (header.filamentColors.size > MAX_FILAMENTS) throw SnapshotException("too many filaments")
        val runs = header.runAreas
        if (runs.size % 4 != 0 || runs.size / 4 > MAX_LAYERS) throw SnapshotException("the areas of the runs are not whole")
        val writer = Writer(out)
        writer.bytes(MAGIC)
        writer.short(if (runs.isEmpty()) VERSION else VERSION_WITH_RUNS)
        writer.short(0)
        writer.int(header.plate)
        writer.float(header.totalHeight)
        writer.int(header.layerHeights.size)
        writer.int(header.filamentColors.size)
        writer.int(header.meshCount)
        writer.int(header.copyCount)
        val bed = header.bed
        for (value in floatArrayOf(bed.minX, bed.minY, bed.maxX, bed.maxY, bed.height)) writer.float(value)
        writer.points(bed.area)
        if (bed.extruderAreas.size > MAX_AREAS) throw SnapshotException("too many areas")
        writer.int(bed.extruderAreas.size)
        for (area in bed.extruderAreas) writer.points(area)
        if (bed.extruderHeights.size > MAX_AREAS) throw SnapshotException("too many areas")
        writer.int(bed.extruderHeights.size)
        writer.floats(bed.extruderHeights)
        writer.points(bed.exclude)
        writer.floats(header.layerHeights)
        writer.ints(header.filamentColors)
        if (runs.isNotEmpty()) {
            writer.int(runs.size / 4)
            writer.floats(runs)
        }
        for (i in 0 until header.meshCount) {
            val mesh = source.mesh(i)
            val vertices = mesh.positions.size / 3
            val parts = mesh.parts.size / 3
            if (mesh.positions.size % 3 != 0 || mesh.parts.size % 3 != 0) throw SnapshotException("mesh $i is not whole")
            if (vertices > MAX_VERTICES || mesh.indices.size > MAX_INDICES || parts > MAX_PARTS) throw SnapshotException("mesh $i is too large")
            checkMesh(i, vertices, mesh.indices, mesh.parts)
            writer.int(vertices)
            writer.int(mesh.indices.size)
            writer.int(parts)
            writer.floats(mesh.positions)
            writer.ints(mesh.indices)
            writer.ints(mesh.parts)
        }
        for (copy in source.copies) {
            if (copy.matrix.size != 16) throw SnapshotException("a matrix has 16 numbers")
            if (copy.mesh !in 0 until header.meshCount) throw SnapshotException("a copy of a mesh that is not there")
            writer.int(copy.mesh)
            writer.int(copy.filament)
            writer.int(copy.color)
            writer.floats(copy.matrix)
        }
        writer.finish()
    }

    /**
     * Writes the snapshot to [file] and makes sure that it is on the storage before this returns:
     * the record that names it is written after it. On failure the file is removed again.
     */
    fun write(file: File, source: SnapshotSource) {
        try {
            FileOutputStream(file).use { out ->
                write(out, source)
                out.flush()
                out.fd.sync()
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    /** Every index names one of the [vertices], and every part lies within the [indices]. */
    private fun checkMesh(mesh: Int, vertices: Int, indices: IntArray, parts: IntArray) {
        for (index in indices) if (index < 0 || index >= vertices) throw SnapshotException("mesh $mesh names vertex $index of $vertices")
        var p = 0
        while (p + 2 < parts.size) {
            val first = parts[p]
            val count = parts[p + 1]
            if (first < 0 || count < 0 || first.toLong() + count > indices.size) throw SnapshotException("a part of mesh $mesh lies beyond its indices")
            p += 3
        }
    }

    /** Bytes of a snapshot without any body: magic, version, the counts, the bed, the checksum. */
    private const val SMALLEST = 4L + 2 + 2 + 4 * 6 + 4 * 5 + 4 * 4 + 4

    /**
     * Whether [file] can be a whole snapshot without reading all of it: it starts as one of this
     * version, and has the size that was written ([bytes]; 0 if not known). A file cut short by a
     * crash, or overwritten, does not count as one.
     */
    fun looksWhole(file: File, bytes: Long = 0): Boolean {
        if (!file.isFile) return false
        val length = file.length()
        if (length < SMALLEST || length > MAX_BYTES + 4 || (bytes > 0 && length != bytes)) return false
        val head = ByteArray(6)
        return try {
            DataInputStream(file.inputStream()).use { it.readFully(head) }
            val version = (head[4].toInt() and 0xFF) or ((head[5].toInt() and 0xFF) shl 8)
            head.copyOf(4).contentEquals(MAGIC) && (version == VERSION || version == VERSION_WITH_RUNS)
        } catch (e: IOException) {
            false
        }
    }

    /**
     * Reads a snapshot part by part and hands each to [visitor].
     * @param length the size of the file if it is known: no part that the file cannot hold is made room for
     * @throws SnapshotException if the file is broken; the visitor may have had parts of it then
     * @throws IOException if it cannot be read
     */
    fun read(input: InputStream, visitor: SnapshotVisitor, length: Long = -1) {
        val reader = Reader(input, length)
        val magic = reader.bytes(4)
        if (!magic.contentEquals(MAGIC)) throw SnapshotException("not a snapshot")
        val version = reader.short()
        if (version != VERSION && version != VERSION_WITH_RUNS) throw SnapshotException("version $version")
        reader.short()
        val plate = reader.int()
        val totalHeight = reader.float()
        val layerCount = reader.count(MAX_LAYERS, "layers")
        val filamentCount = reader.count(MAX_FILAMENTS, "filaments")
        val meshCount = reader.count(MAX_MESHES, "meshes")
        val copyCount = reader.count(MAX_COPIES, "copies")
        val minX = reader.float()
        val minY = reader.float()
        val maxX = reader.float()
        val maxY = reader.float()
        val height = reader.float()
        val area = reader.points()
        val areas = List(reader.count(MAX_AREAS, "areas")) { reader.points() }
        val heights = reader.floats(reader.count(MAX_AREAS, "heights"))
        val exclude = reader.points()
        val layers = reader.floats(layerCount)
        val colors = reader.ints(filamentCount)
        val runs = if (version == VERSION_WITH_RUNS) reader.floats(reader.count(MAX_LAYERS, "runs") * 4) else FloatArray(0)
        visitor.header(
            SnapshotHeader(
                plate = plate,
                bed = SnapshotBed(minX, minY, maxX, maxY, height, area, areas, heights, exclude),
                layerHeights = layers,
                totalHeight = totalHeight,
                filamentColors = colors,
                meshCount = meshCount,
                copyCount = copyCount,
                runAreas = runs,
            ),
        )
        for (i in 0 until meshCount) {
            val vertices = reader.count(MAX_VERTICES, "vertices")
            val indices = reader.count(MAX_INDICES, "indices")
            val parts = reader.count(MAX_PARTS, "parts")
            reader.expect(12L * vertices + 4L * indices + 12L * parts)
            val mesh = SnapshotMesh(reader.floats(vertices * 3), reader.ints(indices), reader.ints(parts * 3))
            checkMesh(i, vertices, mesh.indices, mesh.parts)
            visitor.mesh(i, mesh)
        }
        for (i in 0 until copyCount) {
            val mesh = reader.int()
            if (mesh !in 0 until meshCount) throw SnapshotException("copy $i of mesh $mesh")
            visitor.copy(SnapshotCopy(mesh, reader.int(), reader.int(), reader.floats(16)))
        }
        reader.finish()
    }

    /**
     * Reads a whole snapshot; null if there is none, it is broken, or there is not enough memory
     * for it. All of it is in memory at once: up to [MAX_BYTES]. To show a large snapshot, read it
     * with a [SnapshotVisitor] and hand each mesh on as it comes.
     */
    fun read(file: File): Snapshot? {
        if (!file.isFile || file.length() > MAX_BYTES + 4) return null
        val collector = object : SnapshotVisitor {
            var header: SnapshotHeader? = null
            val meshes = ArrayList<SnapshotMesh>()
            val copies = ArrayList<SnapshotCopy>()

            override fun header(header: SnapshotHeader) {
                this.header = header
            }

            override fun mesh(index: Int, mesh: SnapshotMesh) {
                meshes.add(mesh)
            }

            override fun copy(copy: SnapshotCopy) {
                copies.add(copy)
            }
        }
        return try {
            file.inputStream().use { read(it, collector, file.length()) }
            collector.header?.let { Snapshot(it, collector.meshes, collector.copies) }
        } catch (e: IOException) {
            null
        } catch (e: OutOfMemoryError) {
            // the arrays of a large snapshot did not fit: the caller goes on without it
            null
        }
    }

    /** Writes numbers through a small buffer, counts the bytes and keeps the checksum. */
    private class Writer(out: OutputStream) {
        private val out = BufferedOutputStream(out, BUFFER)
        private val buffer: ByteBuffer = ByteBuffer.allocate(BUFFER).order(ByteOrder.LITTLE_ENDIAN)
        private val crc = CRC32()
        private var written = 0L

        private fun room(bytes: Int) {
            if (buffer.remaining() < bytes) flush()
        }

        private fun flush() {
            if (buffer.position() == 0) return
            written += buffer.position()
            if (written > MAX_BYTES) throw SnapshotException("larger than ${MAX_BYTES / (1024 * 1024)} MB")
            crc.update(buffer.array(), 0, buffer.position())
            out.write(buffer.array(), 0, buffer.position())
            buffer.clear()
        }

        fun bytes(values: ByteArray) {
            room(values.size)
            buffer.put(values)
        }

        fun short(value: Int) {
            room(2)
            buffer.putShort(value.toShort())
        }

        fun int(value: Int) {
            room(4)
            buffer.putInt(value)
        }

        fun float(value: Float) {
            room(4)
            buffer.putFloat(value)
        }

        fun floats(values: FloatArray) {
            var i = 0
            while (i < values.size) {
                room(4)
                val n = minOf(values.size - i, buffer.remaining() / 4)
                buffer.asFloatBuffer().put(values, i, n)
                buffer.position(buffer.position() + n * 4)
                i += n
            }
        }

        fun ints(values: IntArray) {
            var i = 0
            while (i < values.size) {
                room(4)
                val n = minOf(values.size - i, buffer.remaining() / 4)
                buffer.asIntBuffer().put(values, i, n)
                buffer.position(buffer.position() + n * 4)
                i += n
            }
        }

        fun points(values: FloatArray) {
            if (values.size % 2 != 0 || values.size / 2 > MAX_POINTS) throw SnapshotException("an outline is not made of points")
            int(values.size / 2)
            floats(values)
        }

        fun finish() {
            flush()
            val sum = crc.value.toInt()
            out.write(byteArrayOf(sum.toByte(), (sum shr 8).toByte(), (sum shr 16).toByte(), (sum shr 24).toByte()))
            out.flush()
        }
    }

    /** Reads numbers through a small buffer, counts the bytes and checks the checksum at the end. */
    private class Reader(input: InputStream, length: Long) {
        private val input = BufferedInputStream(input, BUFFER)

        /** How many bytes there can be before the checksum: no more than the file holds, if its size is known. */
        private val dataLimit = if (length >= 0) minOf(MAX_BYTES, length - 4) else MAX_BYTES
        private val buffer: ByteBuffer = ByteBuffer.allocate(BUFFER).order(ByteOrder.LITTLE_ENDIAN).also { it.limit(0) }
        private val crc = CRC32()
        private var read = 0L

        /** Up to where in the buffer the checksum has taken in what was read. */
        private var checked = 0

        /** The checksum takes in what has been read from the buffer so far. */
        private fun take() {
            val position = buffer.position()
            if (position > checked) crc.update(buffer.array(), checked, position - checked)
            checked = position
        }

        /** Makes sure that [bytes] (at most the buffer's size) are in the buffer. */
        private fun need(bytes: Int) {
            if (buffer.remaining() >= bytes) return
            take()
            buffer.compact()
            checked = 0
            while (buffer.position() < bytes) {
                val n = input.read(buffer.array(), buffer.position(), buffer.capacity() - buffer.position())
                if (n < 0) throw SnapshotException("the file ends too early")
                read += n
                if (read > MAX_BYTES + 4) throw SnapshotException("larger than the limit")
                buffer.position(buffer.position() + n)
            }
            buffer.flip()
        }

        /** What is about to be read has to fit into the file, and into what a snapshot may hold at all. */
        fun expect(bytes: Long) {
            if (read - buffer.remaining() + bytes > dataLimit) throw SnapshotException(if (dataLimit < MAX_BYTES) "larger than the file" else "larger than the limit")
        }

        fun bytes(n: Int): ByteArray {
            need(n)
            return ByteArray(n).also { buffer.get(it) }
        }

        fun short(): Int {
            need(2)
            return buffer.short.toInt() and 0xFFFF
        }

        fun int(): Int {
            need(4)
            return buffer.int
        }

        fun float(): Float {
            need(4)
            return buffer.float
        }

        fun count(max: Int, what: String): Int {
            val n = int()
            if (n < 0 || n > max) throw SnapshotException("$n $what")
            return n
        }

        fun floats(n: Int): FloatArray {
            expect(4L * n)
            val values = FloatArray(n)
            var i = 0
            while (i < n) {
                need(4)
                val k = minOf(n - i, buffer.remaining() / 4)
                buffer.asFloatBuffer().get(values, i, k)
                buffer.position(buffer.position() + k * 4)
                i += k
            }
            return values
        }

        fun ints(n: Int): IntArray {
            expect(4L * n)
            val values = IntArray(n)
            var i = 0
            while (i < n) {
                need(4)
                val k = minOf(n - i, buffer.remaining() / 4)
                buffer.asIntBuffer().get(values, i, k)
                buffer.position(buffer.position() + k * 4)
                i += k
            }
            return values
        }

        fun points(): FloatArray = floats(count(MAX_POINTS, "points") * 2)

        /** The checksum of everything before it comes last, and nothing follows it. */
        fun finish() {
            take()
            val expected = crc.value.toInt()
            need(4)
            val sum = buffer.int
            if (buffer.hasRemaining() || input.read() >= 0) throw SnapshotException("more than a snapshot")
            if (sum != expected) throw SnapshotException("the checksum does not fit")
        }
    }

    private const val BUFFER = 64 * 1024
}
