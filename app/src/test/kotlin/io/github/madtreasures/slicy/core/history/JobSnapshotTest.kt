package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.MeshData
import io.github.madtreasures.slicy.engine.Point2
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SceneInstance
import io.github.madtreasures.slicy.engine.SceneObject
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.engine.Vec3
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The snapshot of a plate: what is written reads back the same, and a broken file is refused. */
class JobSnapshotTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val random = Random(7)

    private fun floats(n: Int) = FloatArray(n) { random.nextFloat() * 300f - 20f }

    private fun mesh(vertices: Int, triangles: Int, parts: Int = 1): SnapshotMesh {
        val per = triangles * 3 / parts
        return SnapshotMesh(
            positions = floats(vertices * 3),
            indices = IntArray(triangles * 3) { random.nextInt(vertices) },
            parts = IntArray(parts * 3) { i -> if (i % 3 == 0) i / 3 * per else if (i % 3 == 1) per else i / 3 + 1 },
        )
    }

    private fun matrix(dx: Float) = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, dx, 40f, 0f, 1f)

    private val bed = SnapshotBed(
        minX = 0f, minY = 0f, maxX = 350f, maxY = 320f, height = 325f,
        area = floatArrayOf(0f, 0f, 350f, 0f, 350f, 320f, 0f, 320f),
        extruderAreas = listOf(floatArrayOf(0f, 0f, 325f, 0f, 325f, 320f, 0f, 320f), floatArrayOf(25f, 0f, 350f, 0f, 350f, 320f, 25f, 320f)),
        extruderHeights = floatArrayOf(325f, 320f),
        exclude = floatArrayOf(10f, 300f, 40f, 300f, 40f, 320f, 10f, 320f),
    )

    private fun header(meshes: Int, copies: Int, layers: Int = 300) = SnapshotHeader(
        plate = 2,
        bed = bed,
        layerHeights = FloatArray(layers) { 0.2f + it * 0.2f },
        totalHeight = 0.2f * layers,
        filamentColors = intArrayOf(0xFF22E57A.toInt(), 0xFF8E6BFF.toInt(), 0xFFFFFFFF.toInt()),
        meshCount = meshes,
        copyCount = copies,
    )

    private fun assertSameHeader(expected: SnapshotHeader, actual: SnapshotHeader) {
        assertEquals(expected.plate, actual.plate)
        assertEquals(expected.totalHeight, actual.totalHeight, 0f)
        assertArrayEquals(expected.layerHeights, actual.layerHeights, 0f)
        assertArrayEquals(expected.filamentColors, actual.filamentColors)
        assertEquals(expected.meshCount, actual.meshCount)
        assertEquals(expected.copyCount, actual.copyCount)
        val a = expected.bed
        val b = actual.bed
        assertArrayEquals(floatArrayOf(a.minX, a.minY, a.maxX, a.maxY, a.height), floatArrayOf(b.minX, b.minY, b.maxX, b.maxY, b.height), 0f)
        assertArrayEquals(a.area, b.area, 0f)
        assertEquals(a.extruderAreas.size, b.extruderAreas.size)
        a.extruderAreas.zip(b.extruderAreas).forEach { (x, y) -> assertArrayEquals(x, y, 0f) }
        assertArrayEquals(a.extruderHeights, b.extruderHeights, 0f)
        assertArrayEquals(a.exclude, b.exclude, 0f)
    }

    @Test
    fun aWrittenSnapshotReadsBackTheSame() {
        // one large body (more than one buffer of the writer), a painted one with three parts, a small one
        val meshes = listOf(mesh(150_000, 300_000), mesh(1_000, 2_000, parts = 3), mesh(8, 12))
        val copies = listOf(
            SnapshotCopy(0, 1, 0xFF22E57A.toInt(), matrix(10f)),
            SnapshotCopy(1, 2, 0xFF8E6BFF.toInt(), matrix(120f)),
            SnapshotCopy(1, 2, 0xFF8E6BFF.toInt(), matrix(180f)),
            SnapshotCopy(2, 3, 0xFFFFFFFF.toInt(), matrix(250f)),
        )
        val header = header(meshes.size, copies.size)
        val asked = ArrayList<Int>()
        val file = folder.newFile(JobSnapshot.FILE_NAME)
        JobSnapshot.write(file, SnapshotSource(header, mesh = { asked.add(it); meshes[it] }, copies = copies))
        assertEquals("each mesh is asked for once, in order, while the file is written", listOf(0, 1, 2), asked)
        val sizes = meshes.map { Triple(it.positions.size / 3, it.indices.size, it.parts.size / 3) }
        assertEquals("the file is as large as its layout says", JobSnapshot.sizeOf(header, sizes, copies.size), file.length())

        val read = JobSnapshot.read(file)
        assertNotNull(read)
        read!!
        assertSameHeader(header, read.header)
        assertEquals(meshes.size, read.meshes.size)
        for ((expected, actual) in meshes.zip(read.meshes)) {
            assertArrayEquals(expected.positions, actual.positions, 0f)
            assertArrayEquals(expected.indices, actual.indices)
            assertArrayEquals(expected.parts, actual.parts)
        }
        assertEquals(copies.size, read.copies.size)
        for ((expected, actual) in copies.zip(read.copies)) {
            assertEquals(expected.mesh, actual.mesh)
            assertEquals(expected.filament, actual.filament)
            assertEquals(expected.color, actual.color)
            assertArrayEquals(expected.matrix, actual.matrix, 0f)
        }
    }

    @Test
    fun theAreasOfTheObjectsOfAJobPrintedObjectAfterObjectAreKept() {
        // printed layer by layer, the file is what it always was: an older version of the app still reads it
        val plain = ByteArrayOutputStream()
        val meshes = listOf(mesh(100, 150))
        val copies = listOf(SnapshotCopy(0, 1, 0, matrix(0f)), SnapshotCopy(0, 1, 0, matrix(100f)))
        JobSnapshot.write(plain, SnapshotSource(header(1, 2, layers = 10), mesh = { meshes[it] }, copies = copies))
        assertEquals(1, ByteBuffer.wrap(plain.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).getShort(4).toInt())
        assertEquals(0, JobSnapshot.read(File(folder.root, "plain.bin").also { it.writeBytes(plain.toByteArray()) })!!.header.runAreas.size)

        // printed object after object: two runs of layers, each with the area of its object
        val plain10 = header(1, 2, layers = 10)
        val areas = floatArrayOf(9f, 39f, 21f, 51f, 109f, 39f, 121f, 51f)
        val runs = SnapshotHeader(
            plain10.plate, plain10.bed, FloatArray(25) { if (it < 10) (it + 1) * 0.2f else (it - 9) * 0.2f }, 3f,
            plain10.filamentColors, 1, 2, runAreas = areas,
        )
        val file = folder.newFile("runs.bin")
        JobSnapshot.write(file, SnapshotSource(runs, mesh = { meshes[it] }, copies = copies))
        assertEquals(JobSnapshot.sizeOf(runs, meshes.map { Triple(it.positions.size / 3, it.indices.size, it.parts.size / 3) }, 2), file.length())
        assertTrue(JobSnapshot.looksWhole(file, file.length()))
        val read = JobSnapshot.read(file)!!
        assertSameHeader(runs, read.header)
        assertArrayEquals(areas, read.header.runAreas, 0f)
        assertArrayEquals(meshes[0].positions, read.meshes[0].positions, 0f)
        assertEquals(listOf(0f, 100f), read.copies.map { it.matrix[12] })
        // areas that are not whole are not written
        try {
            JobSnapshot.write(ByteArrayOutputStream(), SnapshotSource(SnapshotHeader(1, bed, FloatArray(0), 0f, IntArray(0), 0, 0, runAreas = FloatArray(5)), { error("none") }, emptyList()))
            fail("five numbers are not an area")
        } catch (e: SnapshotException) {
        }
    }

    @Test
    fun theToolPathsTellWhereEachObjectOfAJobPrintedObjectAfterObjectLies() {
        // Two boxes, one after the other: a purge line (kind 19) and a brim (13) with the first, walls (2) and
        // infill (4) of each. Three vertices per strip, one strip per kind and layer.
        val strips = ArrayList<Triple<Float, Int, FloatArray>>()
        val layerZ = ArrayList<Float>()
        val layerEnd = ArrayList<Int>()
        fun layer(z: Float, vararg lines: Pair<Int, FloatArray>) {
            layerZ.add(z)
            for ((role, xy) in lines) strips.add(Triple(z, role, xy))
            layerEnd.add(strips.size * 4)
        }
        val purge = 19 to floatArrayOf(200f, 0f, 240f, 0f, 250f, 0f)
        val brim = 13 to floatArrayOf(5f, 35f, 25f, 35f, 25f, 55f)
        fun box(x: Float) = listOf(2 to floatArrayOf(x, 40f, x + 10f, 40f, x + 10f, 50f), 4 to floatArrayOf(x + 2f, 42f, x + 8f, 48f, x + 5f, 45f))
        layer(0.2f, purge, brim, *box(10f).toTypedArray())
        for (i in 2..10) layer(i * 0.2f, *box(10f).toTypedArray())
        for (i in 1..15) layer(i * 0.2f, *box(110f).toTypedArray())
        val positions = FloatArray(strips.size * 9)
        val roles = ByteArray(strips.size * 3)
        val indices = IntArray(strips.size * 4)
        for ((n, strip) in strips.withIndex()) {
            for (v in 0..2) {
                positions[(n * 3 + v) * 3] = strip.third[v * 2]
                positions[(n * 3 + v) * 3 + 1] = strip.third[v * 2 + 1]
                positions[(n * 3 + v) * 3 + 2] = strip.first
                roles[n * 3 + v] = strip.second.toByte()
                indices[n * 4 + v] = n * 3 + v
            }
            indices[n * 4 + 3] = ToolpathData.RESTART_INDEX
        }
        val paths = ToolpathData(positions, roles, ByteArray(roles.size), indices, layerEnd.toIntArray(), layerZ.toFloatArray())
        assertEquals(listOf(0, 10), layerRuns(paths.layerZ).toList())
        // the walls and infill of each box: not its brim, not the purge line
        assertArrayEquals(floatArrayOf(10f, 40f, 20f, 50f, 110f, 40f, 120f, 50f), runAreasOf(paths)!!, 0f)
        // printed layer by layer, there is nothing to tell apart
        val oneRun = ToolpathData(positions, roles, ByteArray(roles.size), indices, layerEnd.take(10).toIntArray(), layerZ.take(10).toFloatArray())
        assertNull(runAreasOf(oneRun))
        assertEquals(1, layerRuns(oneRun.layerZ).size)
        assertEquals(0, layerRuns(FloatArray(0)).size)
    }

    @Test
    fun aLargeSnapshotIsReadPartByPart() {
        val meshes = List(5) { mesh(20_000, 40_000) }
        val out = ByteArrayOutputStream()
        JobSnapshot.write(out, SnapshotSource(header(meshes.size, 0), mesh = { meshes[it] }, copies = emptyList()))
        val seen = ArrayList<String>()
        JobSnapshot.read(
            ByteArrayInputStream(out.toByteArray()),
            object : SnapshotVisitor {
                override fun header(header: SnapshotHeader) {
                    seen.add("header ${header.meshCount}")
                }

                override fun mesh(index: Int, mesh: SnapshotMesh) {
                    assertArrayEquals(meshes[index].positions, mesh.positions, 0f)
                    seen.add("mesh $index")
                }

                override fun copy(copy: SnapshotCopy) {
                    seen.add("copy")
                }
            },
        )
        assertEquals(listOf("header 5", "mesh 0", "mesh 1", "mesh 2", "mesh 3", "mesh 4"), seen)
    }

    private fun written(): ByteArray {
        val out = ByteArrayOutputStream()
        val meshes = listOf(mesh(100, 150))
        JobSnapshot.write(out, SnapshotSource(header(1, 1, layers = 10), mesh = { meshes[it] }, copies = listOf(SnapshotCopy(0, 1, 0, matrix(0f)))))
        return out.toByteArray()
    }

    private fun readOrNull(bytes: ByteArray): Snapshot? {
        val file = File(folder.root, "probe-${random.nextInt()}.bin").also { it.writeBytes(bytes) }
        return JobSnapshot.read(file)
    }

    /** Puts a new checksum at the end, as if the change had been written so. */
    private fun withChecksum(bytes: ByteArray): ByteArray {
        val crc = CRC32().apply { update(bytes, 0, bytes.size - 4) }
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size - 4, crc.value.toInt())
        return bytes
    }

    @Test
    fun aBrokenSnapshotIsRefused() {
        val good = written()
        assertNotNull(readOrNull(good))
        // a changed byte in a mesh
        assertNull(readOrNull(good.copyOf().also { it[good.size / 2] = (it[good.size / 2] + 1).toByte() }))
        // cut short, or with something after it
        assertNull(readOrNull(good.copyOf(good.size - 9)))
        assertNull(readOrNull(good + byteArrayOf(0)))
        // not a snapshot at all
        assertNull(readOrNull("Das ist kein Schnappschuss.".toByteArray()))
        assertNull(readOrNull(ByteArray(0)))
        // a later version, even with a fitting checksum
        val later = withChecksum(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(4, 3) })
        try {
            JobSnapshot.read(ByteArrayInputStream(later), Ignore)
            fail("a snapshot of version 3 is not read")
        } catch (e: SnapshotException) {
            assertTrue(e.message, e.message!!.contains("version"))
        }
    }

    private object Ignore : SnapshotVisitor {
        override fun header(header: SnapshotHeader) {}

        override fun mesh(index: Int, mesh: SnapshotMesh) {}

        override fun copy(copy: SnapshotCopy) {}
    }

    /** Where the first mesh of [written] starts: its counts, then its positions, indices and parts. */
    private val meshStart: Int
        get() {
            val header = header(1, 1, layers = 10)
            return 32 + 4 * 5 + 4 + 4 * header.bed.area.size + 4 + header.bed.extruderAreas.sumOf { 4 + 4 * it.size } +
                4 + 4 * header.bed.extruderHeights.size + 4 + 4 * header.bed.exclude.size + 4 * 10 + 4 * 3
        }

    @Test
    fun countsBeyondTheLimitsAreRefusedBeforeAnythingIsAllocated() {
        val good = written()
        // the number of meshes in the header (at byte 24), and the number of vertices of the first mesh
        val manyMeshes = withChecksum(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(24, JobSnapshot.MAX_MESHES + 1) })
        assertNull(readOrNull(manyMeshes))
        assertEquals("the layout is as documented", 100, ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN).getInt(meshStart))
        for (vertices in listOf(JobSnapshot.MAX_VERTICES + 1, -1, 30_000_000)) {
            val bad = withChecksum(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(meshStart, vertices) })
            try {
                JobSnapshot.read(ByteArrayInputStream(bad), Ignore)
                fail("$vertices vertices are refused")
            } catch (e: SnapshotException) {
                // refused, without making room for them
            }
        }
        // within the limits of a snapshot (240 MB), but far more than the file holds: refused before room is made
        // for them where the size of the file is known, as it is when a file of the history is read
        val more = withChecksum(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(meshStart, 20_000_000) })
        try {
            JobSnapshot.read(ByteArrayInputStream(more), Ignore, length = more.size.toLong())
            fail("20 000 000 vertices are not in a file of ${more.size} bytes")
        } catch (e: SnapshotException) {
            assertEquals("larger than the file", e.message)
        }
        assertNull(readOrNull(more))
        // the size of a whole file is no reason to refuse it
        assertNotNull(JobSnapshot.read(File(folder.root, "good.bin").also { it.writeBytes(good) }))
    }

    @Test
    fun aMeshThatNamesMoreThanItHasIsNeitherWrittenNorRead() {
        // an index without its vertex, a negative one, parts beyond the indices
        val broken = listOf(
            SnapshotMesh(floats(9), intArrayOf(0, 1, 3), intArrayOf(0, 3, 1)),
            SnapshotMesh(floats(9), intArrayOf(0, -1, 2), intArrayOf(0, 3, 1)),
            SnapshotMesh(floats(9), intArrayOf(0, 1, 2), intArrayOf(0, 6, 1)),
            SnapshotMesh(floats(9), intArrayOf(0, 1, 2), intArrayOf(1, 3, 1)),
            SnapshotMesh(floats(9), intArrayOf(0, 1, 2), intArrayOf(-3, 3, 1)),
            SnapshotMesh(floats(9), intArrayOf(0, 1, 2), intArrayOf(0, -3, 1)),
        )
        for ((i, mesh) in broken.withIndex()) {
            try {
                JobSnapshot.write(ByteArrayOutputStream(), SnapshotSource(header(1, 0), mesh = { mesh }, copies = emptyList()))
                fail("broken mesh $i is not written")
            } catch (e: SnapshotException) {
            }
        }
        // a file that says so, though its checksum fits: what a reader hands on can be drawn as it is
        val good = written()
        val vertices = 100
        val indices = 450
        val firstIndex = meshStart + 12 + 12 * vertices
        val firstPart = firstIndex + 4 * indices
        val changes = mapOf(
            "an index without its vertex" to (firstIndex to vertices),
            "a negative index" to (firstIndex + 4 to -1),
            "a part beyond the indices" to (firstPart + 4 to indices + 1),
            "a part that starts beyond them" to (firstPart to 1),
        )
        assertEquals("the layout is as documented", indices, ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN).getInt(firstPart + 4))
        for ((what, change) in changes) {
            val bad = withChecksum(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(change.first, change.second) })
            assertNull(what, readOrNull(bad))
            val meshes = ArrayList<Int>()
            try {
                JobSnapshot.read(
                    ByteArrayInputStream(bad),
                    object : SnapshotVisitor {
                        override fun header(header: SnapshotHeader) {}

                        override fun mesh(index: Int, mesh: SnapshotMesh) {
                            meshes.add(index)
                        }

                        override fun copy(copy: SnapshotCopy) {}
                    },
                )
                fail("$what is refused")
            } catch (e: SnapshotException) {
                assertEquals("$what: the mesh is not handed on", emptyList<Int>(), meshes)
            }
        }
    }

    @Test
    fun whetherAFileIsAWholeSnapshotIsKnownWithoutReadingIt() {
        val good = written()
        val file = File(folder.root, JobSnapshot.FILE_NAME).also { it.writeBytes(good) }
        assertTrue(JobSnapshot.looksWhole(file))
        assertTrue(JobSnapshot.looksWhole(file, good.size.toLong()))
        // not of the size that was written
        assertFalse(JobSnapshot.looksWhole(file, good.size + 1L))
        // what a power cut can leave: a file cut short (known by the size that was written), an empty one, one of zeros
        file.writeBytes(good.copyOf(good.size / 2))
        assertFalse(JobSnapshot.looksWhole(file, good.size.toLong()))
        for (content in listOf(ByteArray(0), ByteArray(good.size))) {
            file.writeBytes(content)
            assertFalse("${content.size} bytes", JobSnapshot.looksWhole(file, good.size.toLong()))
            assertFalse("${content.size} bytes", JobSnapshot.looksWhole(file))
        }
        // another version
        file.writeBytes(good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(4, 3) })
        assertFalse(JobSnapshot.looksWhole(file))
        assertFalse(JobSnapshot.looksWhole(File(folder.root, "missing.bin")))
        assertFalse(JobSnapshot.looksWhole(folder.root))
        // the smallest snapshot there is: an empty plate on a bed without areas
        val empty = SnapshotHeader(
            plate = 1,
            bed = SnapshotBed(0f, 0f, 0f, 0f, 0f, FloatArray(0), emptyList(), FloatArray(0), FloatArray(0)),
            layerHeights = FloatArray(0),
            totalHeight = 0f,
            filamentColors = IntArray(0),
            meshCount = 0,
            copyCount = 0,
        )
        JobSnapshot.write(file, SnapshotSource(empty, mesh = { error("no mesh") }, copies = emptyList()))
        assertTrue(JobSnapshot.looksWhole(file, file.length()))
        assertNotNull(JobSnapshot.read(file))
        assertEquals(JobSnapshot.sizeOf(empty, emptyList(), 0), file.length())
    }

    @Test
    fun theWriterKeepsToTheLimits() {
        val tooMany = header(JobSnapshot.MAX_MESHES + 1, 0)
        try {
            JobSnapshot.write(ByteArrayOutputStream(), SnapshotSource(tooMany, mesh = { mesh(3, 1) }, copies = emptyList()))
            fail("too many meshes are not written")
        } catch (e: SnapshotException) {
        }
        val file = folder.newFile("broken.bin")
        try {
            JobSnapshot.write(file, SnapshotSource(header(1, 1), mesh = { mesh(3, 1) }, copies = listOf(SnapshotCopy(5, 1, 0, matrix(0f)))))
            fail("a copy of a mesh that is not there is not written")
        } catch (e: SnapshotException) {
        }
        assertTrue("what was begun is removed", !file.exists())
    }

    @Test
    fun theSnapshotOfAPlateHasEachCopyWithItsMatrixAndColour() {
        fun instance(index: Int, dx: Float) = SceneInstance(index, true, matrix(dx), Vec3(0.0, 0.0, 0.0), Vec3(1.0, 1.0, 1.0), Vec3(dx.toDouble(), 0.0, 0.0), Vec3(0.0, 0.0, 0.0), Vec3(1.0, 1.0, 1.0))
        fun body(index: Int, filament: Int, copies: Int) =
            SceneObject(index, "Teil $index", filament, listOf(filament), false, Vec3(20.0, 20.0, 20.0), 12, List(copies) { instance(it, 30f * it) }, emptyList())
        val scene = Scene(
            bed = Bed(Point2(0.0, 0.0), Point2(256.0, 256.0), 256.0, listOf(Point2(0.0, 0.0), Point2(256.0, 0.0), Point2(256.0, 256.0)), emptyList(), emptyList(), emptyList()),
            objects = listOf(body(0, 2, copies = 2), body(1, 1, copies = 1)),
            allInside = true,
            filamentsUsed = listOf(1, 2),
            triangles = 24,
            wipeTower = null,
        )
        val meshes = listOf(ObjectMesh(1, MeshData(floats(24), IntArray(36) { it % 8 }, intArrayOf(0, 36, 2))), ObjectMesh(2, MeshData(floats(24), IntArray(36) { it % 8 }, intArrayOf(0, 36, 1))))
        val colors = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt())
        val source = JobDetails.snapshotOf(scene, meshes, colors, floatArrayOf(0.2f, 0.4f), 0.4f, plate = 1)!!
        assertEquals(2, source.header.meshCount)
        assertEquals(3, source.copies.size)
        assertEquals(listOf(0, 0, 1), source.copies.map { it.mesh })
        assertEquals(listOf(0xFF00FF00.toInt(), 0xFF00FF00.toInt(), 0xFFFF0000.toInt()), source.copies.map { it.color })
        assertEquals(30f, source.copies[1].matrix[12], 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 256f, 0f, 256f, 256f), source.header.bed.area, 0f)

        val file = folder.newFile("plate.bin")
        JobSnapshot.write(file, source)
        val read = JobSnapshot.read(file)!!
        assertArrayEquals(meshes[0].data.positions, read.meshes[0].positions, 0f)
        assertArrayEquals(meshes[1].data.parts, read.meshes[1].parts)
        assertArrayEquals(floatArrayOf(0.2f, 0.4f), read.header.layerHeights, 0f)
        // nothing on the plate: no snapshot
        assertNull(JobDetails.snapshotOf(Scene.EMPTY, emptyList(), colors, null, 0f, plate = 1))
    }
}
