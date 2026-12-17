package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.core.history.JobSnapshot
import io.github.madtreasures.slicy.core.history.SnapshotBed
import io.github.madtreasures.slicy.core.history.SnapshotCopy
import io.github.madtreasures.slicy.core.history.SnapshotHeader
import io.github.madtreasures.slicy.core.history.SnapshotMesh
import io.github.madtreasures.slicy.core.history.SnapshotSource
import io.github.madtreasures.slicy.engine.Point2
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.gl.Mat4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JobSceneReaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val record = JobRecord("1", "Part", 1L, JobPrinter("a", "First", "", "abc"), 2, JobEstimate(), "Part.gcode.3mf", "13")
    private val colors = intArrayOf(0xFF002244.toInt(), 0xFFFF6600.toInt())
    private val bed = SnapshotBed(
        -10f, 5f, 350f, 320f, 325f, floatArrayOf(-10f, 5f, 350f, 5f, 350f, 320f, -10f, 320f),
        listOf(floatArrayOf(0f, 0f, 100f, 0f, 100f, 100f)), floatArrayOf(320f),
        floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f),
    )
    private val layers = floatArrayOf(0.3f, 0.42f, 0.6f)
    private val points = floatArrayOf(0f, 0f, 0f, 10f, 0f, 0f, 0f, 10f, 0f, 0f, 0f, 0.6f)
    private val indices = intArrayOf(0, 1, 2, 0, 2, 3, 3, 1, 0)
    private val painted = SnapshotMesh(points, indices, intArrayOf(0, 6, 2, 6, 3, 1))
    private val copies = listOf(
        SnapshotCopy(0, 1, colors[0], Mat4.translation(20f, 25f, 0f)),
        SnapshotCopy(0, 1, colors[0], Mat4.translation(65f, 55f, 0f)),
    )

    private fun saved(
        mesh: SnapshotMesh = painted,
        instances: List<SnapshotCopy> = copies,
        heights: FloatArray = layers,
        plate: Int = record.plate,
    ): JobEntry {
        val header = SnapshotHeader(plate, bed, heights, 0.6f, colors, 1, instances.size)
        val file = folder.newFile()
        JobSnapshot.write(file, SnapshotSource(header, { mesh }, instances))
        return JobEntry(record.copy(snapshotBytes = file.length()), null, null, file)
    }

    @Test
    fun theSceneUsesTheSavedPlateAndVariableLayerHeights() {
        val scene = readJobScene(saved())!!
        assertEquals(Point2(-10.0, 5.0), scene.bed.min)
        assertEquals(Point2(350.0, 320.0), scene.bed.max)
        assertEquals(325.0, scene.bed.height, 0.0)
        assertEquals(Point2(-10.0, 320.0), scene.bed.area.last())
        assertEquals(Point2(100.0, 100.0), scene.bed.extruderAreas.single().last())
        assertEquals(listOf(320.0), scene.bed.extruderHeights)
        assertEquals(Point2(0.0, 10.0), scene.bed.exclude.last())
        assertArrayEquals(layers, scene.layerHeights, 0f)
        assertEquals(0.6f, scene.totalHeight, 0f)
        assertEquals(0.42f, JobProgress.layer(2, 3).resolve(scene).first, 0f)
        val uniform = readJobScene(saved(heights = floatArrayOf()))!!
        assertNull(uniform.layerHeights)
        assertEquals(0.4f, JobProgress.layer(2, 3).resolve(uniform).first, 0.0001f)
    }

    @Test
    fun aPaintedObjectHasItsPartColoursAndTheCopiesReuseBothParts() {
        val meshes = readJobScene(saved())!!.meshes
        assertEquals(listOf(colors[1], colors[0], colors[1], colors[0]), meshes.map { it.color })
        assertArrayEquals(points, meshes[0].positions, 0f)
        assertArrayEquals(intArrayOf(0, 1, 2, 0, 2, 3), meshes[0].indices)
        assertArrayEquals(floatArrayOf(0f, 0f, 0.6f, 10f, 0f, 0f, 0f, 0f, 0f), meshes[1].positions, 0f)
        assertArrayEquals(intArrayOf(0, 1, 2), meshes[1].indices)
        for (i in 0..1) {
            assertSame(meshes[i].positions, meshes[i + 2].positions)
            assertSame(meshes[i].indices, meshes[i + 2].indices)
            assertArrayEquals(copies[0].matrix, meshes[i].matrix, 0f)
            assertArrayEquals(copies[1].matrix, meshes[i + 2].matrix, 0f)
        }
    }

    @Test
    fun withoutPartColoursEachCopyProvidesItsOwnColour() {
        val copy = SnapshotCopy(0, 7, 0xFF11DD44.toInt(), Mat4.identity())
        for (parts in listOf(intArrayOf(), intArrayOf(0, indices.size, 7))) {
            val mesh = readJobScene(saved(SnapshotMesh(points, indices, parts), listOf(copy)))!!.meshes.single()
            assertEquals(copy.color, mesh.color)
            assertArrayEquals(indices, mesh.indices)
            assertArrayEquals(points, mesh.positions, 0f)
        }
    }

    @Test
    fun missingWrongAndDamagedPlatesCannotBecomePictures() {
        val good = saved()
        val other = saved(plate = 3)
        assertNull(readJobScene(other))
        assertNull(readJobScene(good.copy(snapshot = null, otherSnapshots = mapOf(3 to other.snapshot!!))))
        assertNull(readJobScene(saved(instances = emptyList())))
        assertNull(readJobScene(saved(heights = floatArrayOf(Float.NaN))))
        assertNull(readJobScene(saved(SnapshotMesh(points, indices, intArrayOf(0, 4, 1, 4, 5, 2)))))
        assertNull(readJobScene(saved(instances = listOf(SnapshotCopy(0, 1, colors[0], Mat4.translation(1f, Float.NaN, 0f))))))
        val file = good.snapshot!!
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last() + 1).toByte()
        file.writeBytes(bytes)
        assertNull(readJobScene(good))
        file.writeBytes(bytes.copyOf(8))
        assertNull(readJobScene(good))
        file.delete()
        assertNull(readJobScene(good))
    }
}
