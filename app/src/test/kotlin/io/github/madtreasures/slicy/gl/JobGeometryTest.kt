package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.ToolpathData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JobGeometryTest {
    private val cube = TestModels.cube(20f)

    @Test
    fun frameThePartAndSupportWithoutDroppingThePurgeLineOrGuessingAtUnlabelledPaths() {
        fun paths(roles: ByteArray) = ToolpathData(
            floatArrayOf(0f, 1f, 0.2f, 320f, 1f, 0.2f, 120f, 80f, 1f, 140f, 100f, 1f, 116f, 86f, 1f, 121f, 86f, 1f),
            roles, ByteArray(6), intArrayOf(0, 1, -1, 2, 3, -1, 4, 5), intArrayOf(3, 8), floatArrayOf(0.2f, 1f),
        )
        val labelled = paths(byteArrayOf(19, 19, 2, 2, 14, 14))
        val framed = JobGeometry(JobScene(toolpaths = labelled))
        assertSame(labelled, framed.paths)
        assertArrayEquals(floatArrayOf(116f, 80f, 0f), framed.low, 0f)
        assertArrayEquals(floatArrayOf(140f, 100f, 1f), framed.high, 0f)
        val plain = JobGeometry(JobScene(toolpaths = paths(ByteArray(6))))
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), plain.low, 0f)
        assertArrayEquals(floatArrayOf(320f, 100f, 1f), plain.high, 0f)
    }

    private fun flipped(shape: Shape): Shape =
        Shape(shape.positions, IntArray(shape.indices.size) { shape.indices[it - it % 3 + (2 - it % 3)] })

    @Test
    fun theBoxHoldsEverythingFromThePlateUp() {
        val geometry = JobGeometry(JobScene(meshes = listOf(JobMesh(cube.positions, cube.indices, TestModels.placed(100f, 50f)))))
        assertArrayEquals(floatArrayOf(100f, 50f, 0f), geometry.low, 0.0001f)
        assertArrayEquals(floatArrayOf(120f, 70f, 20f), geometry.high, 0.0001f)
        assertEquals(20f, geometry.top, 0.0001f)
        assertFalse(geometry.isEmpty)
        assertArrayEquals(floatArrayOf(100f, 50f, 120f, 70f), geometry.parts.single().footprint, 0.0001f)

        // a body that floats still belongs to a job that starts on the plate
        val lifted = JobGeometry(JobScene(meshes = listOf(JobMesh(cube.positions, cube.indices, Mat4.translation(10f, 10f, 5f)))))
        assertEquals(0f, lifted.low[2], 0f)
        assertEquals(25f, lifted.high[2], 0.0001f)

        // the finished print is taller than the bodies that are known
        val tall = JobGeometry(JobScene(meshes = listOf(JobMesh(cube.positions, cube.indices)), totalHeight = 80f))
        assertEquals(80f, tall.high[2], 0f)
        assertEquals(80f, tall.top, 0f)
    }

    @Test
    fun anEmptyJobIsThePlate() {
        val geometry = JobGeometry(JobScene(bed = TestModels.h2dBed))
        assertTrue(geometry.isEmpty)
        assertTrue(geometry.parts.isEmpty())
        assertNull(geometry.paths)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), geometry.low, 0f)
        assertArrayEquals(floatArrayOf(350f, 320f, 70f), geometry.high, 0.001f)
        assertEquals(0f, geometry.top, 0f)
        assertEquals(0.2f, geometry.layerStep, 0f)
    }

    @Test
    fun bodiesThatCannotBeDrawnAreLeftOut() {
        val good = JobMesh(cube.positions, cube.indices, TestModels.placed(100f, 50f))
        val scene = JobScene(
            meshes = listOf(
                JobMesh(cube.positions, cube.indices + intArrayOf(0, 1, 8)),
                JobMesh(cube.positions, intArrayOf(0, 1, -1)),
                JobMesh(FloatArray(0), IntArray(0)),
                JobMesh(cube.positions, cube.indices, FloatArray(12)),
                good,
                JobMesh(floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f), intArrayOf(0, 1, 0)),
            ),
        )
        val geometry = JobGeometry(scene)
        assertSame(good, geometry.parts.single().mesh)
        assertArrayEquals(floatArrayOf(100f, 50f, 0f), geometry.low, 0.0001f)
    }

    @Test
    fun bodiesTurnedInsideOutAreNoticed() {
        val mirror = floatArrayOf(-1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 100f, 0f, 0f, 1f)
        val inside = flipped(cube)
        val geometry = JobGeometry(
            JobScene(
                meshes = listOf(
                    JobMesh(cube.positions, cube.indices),
                    JobMesh(inside.positions, inside.indices),
                    JobMesh(cube.positions, cube.indices, mirror),
                    JobMesh(inside.positions, inside.indices, mirror),
                ),
            ),
        )
        assertEquals(listOf(false, true, true, false), geometry.parts.map { it.inverted })
    }

    @Test
    fun copiesOfAnObjectAreWorkedOnOnce() {
        val other = TestModels.cube(20f)
        val geometry = JobGeometry(
            JobScene(
                meshes = listOf(
                    JobMesh(cube.positions, cube.indices, TestModels.placed(10f, 10f)),
                    JobMesh(cube.positions, cube.indices, TestModels.placed(60f, 10f)),
                    JobMesh(other.positions, other.indices, TestModels.placed(110f, 10f)),
                ),
            ),
        )
        assertEquals(3, geometry.parts.size)
        assertSame(geometry.parts[0].wire, geometry.parts[1].wire)
        assertTrue(geometry.parts[0].wire !== geometry.parts[2].wire)
        assertEquals(12 * MeshEdges.STRIDE, geometry.parts[2].wire.size)
        assertArrayEquals(floatArrayOf(60f, 10f, 80f, 30f), geometry.parts[1].footprint, 0.0001f)
        assertArrayEquals(floatArrayOf(10f, 10f, 0f), geometry.low, 0.0001f)
        assertArrayEquals(floatArrayOf(130f, 30f, 20f), geometry.high, 0.0001f)
    }

    @Test
    fun theWidthOfABodyIsKnownAtEveryHeight() {
        val geometry = JobGeometry(JobScene(meshes = listOf(JobMesh(cube.positions, cube.indices, TestModels.placed(100f, 50f)))))
        val widths = geometry.parts.single().widths
        val place = FloatArray(4)
        for (height in floatArrayOf(0.5f, 10f, 19.5f)) {
            // along x: the middle of the cube, and how far it reaches to the right and to the left
            assertTrue(widths.at(height, 1f, 0f, place))
            assertEquals(110f, place[0], 0.01f)
            assertEquals(60f, place[1], 0.01f)
            assertEquals(120f, place[2], 0.01f)
            assertEquals(-100f, place[3], 0.01f)
            // along y
            assertTrue(widths.at(height, 0f, 1f, place))
            assertEquals(70f, place[2], 0.01f)
            assertEquals(-50f, place[3], 0.01f)
            // against x
            assertTrue(widths.at(height, -1f, 0f, place))
            assertEquals(-100f, place[2], 0.01f)
            assertEquals(120f, place[3], 0.01f)
        }
        // a job of no height has no widths
        assertFalse(Widths(0f).at(1f, 1f, 0f, place))
        // and where a body has nothing, nothing is told
        assertFalse(Widths(20f).at(5f, 1f, 0f, place))
    }

    @Test
    fun aBodyThatNarrowsIsNarrowerFurtherUp() {
        // the figure: wide at the head, pointed at the ears
        val fox = TestModels.fox(4, faceted = false)
        val geometry = JobGeometry(JobScene(meshes = listOf(JobMesh(fox.positions, fox.indices))))
        val widths = geometry.parts.single().widths
        val place = FloatArray(4)
        fun width(height: Float): Float {
            assertTrue(widths.at(height, 1f, 0f, place))
            return place[2] + place[3]
        }
        assertTrue("head ${width(60f)}", width(60f) in 45f..75f)
        assertTrue("ears ${width(108f)}", width(108f) in 20f..60f)
        assertTrue(width(60f) > width(108f))
    }

    @Test
    fun aJobOfToolPathsAloneShowsThem() {
        val paths = TestModels.vasePaths(128f, 128f, height = 30f, radius = 20f)
        val geometry = JobGeometry(JobScene(toolpaths = paths))
        assertSame(paths, geometry.paths)
        assertNotNull(geometry.pathWidths)
        assertTrue(geometry.parts.isEmpty())
        assertFalse(geometry.isEmpty)
        assertEquals(30f, geometry.top, 0.001f)
        assertEquals(0.2f, geometry.layerStep, 0.0001f)
        assertEquals(0f, geometry.low[2], 0f)
        assertEquals(30f, geometry.high[2], 0.001f)
        assertTrue(geometry.low[0] in 90f..110f && geometry.high[0] in 146f..166f)
        val place = FloatArray(4)
        assertTrue(geometry.pathWidths!!.at(15f, 1f, 0f, place))
        assertEquals(128f, place[0], 2f)
        assertTrue(place[2] in 138f..160f)

        // with bodies the bodies are shown, and the paths are left out
        val both = JobGeometry(JobScene(meshes = listOf(JobMesh(cube.positions, cube.indices)), toolpaths = paths))
        assertNull(both.paths)
        assertNull(both.pathWidths)
        assertEquals(1, both.parts.size)
    }

    @Test
    fun aMillionTrianglesAreWorkedThroughInSeconds() {
        val figure = TestModels.fox(8, faceted = false)
        val start = System.nanoTime()
        val geometry = JobGeometry(JobScene(meshes = listOf(JobMesh(figure.positions, figure.indices, TestModels.placed(128f, 128f)))))
        val seconds = (System.nanoTime() - start) / 1e9
        println("1.3 million triangles: geometry of a job in %.2f s".format(seconds))
        assertTrue("it took $seconds s", seconds < 40.0)
        val part = geometry.parts.single()
        assertTrue(part.wire.size / MeshEdges.STRIDE in 200..MeshEdges.WIRE_LINES)
        assertFalse(part.inverted)
        assertEquals(117f, geometry.top, 3f)
    }
}
