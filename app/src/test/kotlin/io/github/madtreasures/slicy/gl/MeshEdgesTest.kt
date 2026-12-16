package io.github.madtreasures.slicy.gl

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshEdgesTest {
    private class Line(val from: List<Float>, val to: List<Float>, val left: List<Float>, val right: List<Float>) {
        val ends: Set<List<Float>> get() = setOf(from, to)
        val length: Float get() = sqrt((0 until 3).sumOf { ((from[it] - to[it]) * (from[it] - to[it])).toDouble() }).toFloat()
    }

    private fun lines(data: FloatArray): List<Line> {
        assertEquals("12 numbers per line", 0, data.size % MeshEdges.STRIDE)
        return (0 until data.size / MeshEdges.STRIDE).map { i ->
            fun point(part: Int) = List(3) { data[i * MeshEdges.STRIDE + part * 3 + it] }
            Line(point(0), point(1), point(2), point(3))
        }
    }

    /** The same body with every corner stored once per triangle, as STL files have it. */
    private fun apart(shape: Shape): Shape {
        val positions = FloatArray(shape.indices.size * 3)
        for ((i, corner) in shape.indices.withIndex()) shape.positions.copyInto(positions, i * 3, corner * 3, corner * 3 + 3)
        return Shape(positions, IntArray(shape.indices.size) { it })
    }

    /** A cube whose faces are made of [n] x [n] squares: many triangles, few edges that matter. */
    private fun fineCube(size: Float, n: Int): Shape {
        val positions = ArrayList<Float>()
        val indices = ArrayList<Int>()
        // for every face: its corner, and the two directions along it (so that the triangles run counterclockwise seen from outside)
        val faces = listOf(
            listOf(0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 0f), listOf(0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 0f),
            listOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f), listOf(0f, 1f, 0f, 0f, 0f, 1f, 1f, 0f, 0f),
            listOf(0f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f), listOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
        )
        for (face in faces) {
            val first = positions.size / 3
            for (j in 0..n) {
                for (i in 0..n) {
                    for (axis in 0 until 3) positions.add((face[axis] + face[3 + axis] * i / n + face[6 + axis] * j / n) * size)
                }
            }
            for (j in 0 until n) {
                for (i in 0 until n) {
                    val a = first + j * (n + 1) + i
                    indices.addAll(listOf(a, a + 1, a + n + 2, a, a + n + 2, a + n + 1))
                }
            }
        }
        return Shape(positions.toFloatArray(), indices.toIntArray())
    }

    private fun assertTheTwelveEdgesOfACube(found: List<Line>, size: Float) {
        assertEquals(12, found.size)
        assertEquals("every edge once", 12, found.map { it.ends }.toSet().size)
        for (line in found) {
            // along one axis, from corner to corner
            assertEquals(1, (0 until 3).count { line.from[it] != line.to[it] })
            assertEquals(size, line.length, 0.0001f)
            for (point in line.ends) assertTrue(point.all { it == 0f || it == size })
            // beside it the two faces that meet there: a corner of each
            for (third in listOf(line.left, line.right)) {
                assertTrue(third.all { it == 0f || it == size })
                assertTrue(third !in line.ends)
            }
            assertTrue(line.left != line.right)
        }
    }

    @Test
    fun aCubeHasItsTwelveEdgesAndNoDiagonals() {
        val cube = TestModels.cube(10f)
        assertTheTwelveEdgesOfACube(lines(MeshEdges.wireframe(cube.positions, cube.indices)), 10f)
        assertTheTwelveEdgesOfACube(lines(MeshEdges.outline(cube.positions, cube.indices)), 10f)
    }

    @Test
    fun cornersStoredOncePerTriangleCountAsOne() {
        val cube = apart(TestModels.cube(10f))
        assertEquals(36, cube.positions.size / 3)
        assertTheTwelveEdgesOfACube(lines(MeshEdges.wireframe(cube.positions, cube.indices)), 10f)
    }

    @Test
    fun theThirdCornersLieOnEitherSideOfTheLine() {
        // the shader finds the outline of a body with them: seen from outside, one face looks at the viewer and the other away
        val cube = TestModels.cube(10f)
        for (line in lines(MeshEdges.wireframe(cube.positions, cube.indices))) {
            fun normal(third: List<Float>, flip: Boolean): List<Float> {
                val u = List(3) { line.to[it] - line.from[it] }
                val v = List(3) { third[it] - line.from[it] }
                val n = listOf(u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
                return if (flip) n.map { -it } else n
            }
            val middle = listOf(5f, 5f, 5f)
            // both faces look away from the middle of the cube when the second triangle is taken the other way round
            val first = normal(line.left, false)
            val second = normal(line.right, true)
            val out = List(3) { (line.from[it] + line.to[it]) / 2f - middle[it] }
            assertTrue(first.indices.sumOf { (first[it] * out[it]).toDouble() } > 0.0)
            assertTrue(second.indices.sumOf { (second[it] * out[it]).toDouble() } > 0.0)
        }
    }

    @Test
    fun anOpenSurfaceHasItsRim() {
        val square = Shape(floatArrayOf(0f, 0f, 0f, 4f, 0f, 0f, 4f, 4f, 0f, 0f, 4f, 0f), intArrayOf(0, 1, 2, 0, 2, 3))
        val found = lines(MeshEdges.wireframe(square.positions, square.indices))
        assertEquals(4, found.size)
        for (line in found) {
            assertEquals(4f, line.length, 0.0001f)
            // no second face: the place of its corner repeats the first end
            assertEquals(line.from, line.right)
            assertTrue(line.left !in line.ends)
        }
    }

    /** Two triangles that meet at an edge and are bent against each other by [degrees]. */
    private fun bent(degrees: Double): Shape {
        val a = Math.toRadians(degrees)
        return Shape(
            floatArrayOf(0f, 0f, 0f, 2f, 0f, 0f, 1f, 2f, 0f, 1f, (-2 * cos(a)).toFloat(), (2 * sin(a)).toFloat()),
            intArrayOf(0, 1, 2, 1, 0, 3),
        )
    }

    @Test
    fun aSlightBendIsNoEdge() {
        // the wireframe shows edges from one degree on
        assertEquals(4, lines(MeshEdges.wireframe(bent(0.7).positions, bent(0.7).indices)).size)
        assertEquals(5, lines(MeshEdges.wireframe(bent(1.5).positions, bent(1.5).indices)).size)
        assertEquals(5, lines(MeshEdges.wireframe(bent(90.0).positions, bent(90.0).indices)).size)
        // The outline of a round body lies on edges at which its faces hardly bend (a third of a degree at a
        // cylinder of a thousand strips): only what is flat is left out.
        assertEquals(4, lines(MeshEdges.outline(bent(0.0).positions, bent(0.0).indices)).size)
        assertEquals(4, lines(MeshEdges.outline(bent(0.02).positions, bent(0.02).indices)).size)
        assertEquals(5, lines(MeshEdges.outline(bent(0.1).positions, bent(0.1).indices)).size)
        assertEquals(5, lines(MeshEdges.outline(bent(0.3).positions, bent(0.3).indices)).size)
    }

    @Test
    fun aBodyOfFewTrianglesKeepsAllItsEdges() {
        val sphere = TestModels.sphere(3)
        // 1280 triangles, three edges each, every edge shared by two
        assertEquals(1920, lines(MeshEdges.wireframe(sphere.positions, sphere.indices)).size)
        assertEquals(1920, lines(MeshEdges.outline(sphere.positions, sphere.indices)).size)
    }

    @Test
    fun aDenseBodyIsDrawnWithFewLongLines() {
        val sphere = TestModels.sphere(6)
        assertEquals(81_920, sphere.triangleCount)
        val found = lines(MeshEdges.wireframe(sphere.positions, sphere.indices))
        assertTrue("${found.size} lines", found.size in 200..2500)
        for (line in found) {
            // the lines run between corners that the body has
            for (point in line.ends) assertEquals(1f, sqrt(point.sumOf { (it * it).toDouble() }).toFloat(), 0.0001f)
            assertTrue(line.length > 0.01f)
        }
        // about a 14th of the body long, where the edges of the triangles are a hundredth
        val mean = found.sumOf { it.length.toDouble() } / found.size
        assertTrue("mean length $mean", mean in 0.08..0.4)
        // nothing is left out: the lines reach all around the sphere
        for (axis in 0 until 3) {
            assertTrue(found.any { it.from[axis] > 0.9f })
            assertTrue(found.any { it.from[axis] < -0.9f })
        }
    }

    @Test
    fun theCornersOfADenseBodyStayWhereTheyAre() {
        val cube = fineCube(60f, 30)
        assertEquals(10_800, cube.triangleCount)
        val found = lines(MeshEdges.wireframe(cube.positions, cube.indices))
        assertTrue("${found.size} lines", found.size in 12..MeshEdges.WIRE_LINES)
        val ends = found.flatMap { it.ends }.toSet()
        for (x in listOf(0f, 60f)) for (y in listOf(0f, 60f)) for (z in listOf(0f, 60f)) {
            assertTrue("the corner $x $y $z is gone", listOf(x, y, z) in ends)
        }
        // every line is an edge of the cube or lies in one of its faces; none cuts through it
        for (line in found) {
            assertTrue((0 until 3).any { axis -> (line.from[axis] == 0f && line.to[axis] == 0f) || (line.from[axis] == 60f && line.to[axis] == 60f) })
        }
        // and the twelve edges are there, each in pieces from end to end
        for (axis in 0 until 3) {
            for (u in listOf(0f, 60f)) for (v in listOf(0f, 60f)) {
                val along = found.filter { line ->
                    line.ends.all { p -> p[(axis + 1) % 3] == u && p[(axis + 2) % 3] == v }
                }
                assertEquals("edge along axis $axis at $u, $v", 60f, along.sumOf { it.length.toDouble() }.toFloat(), 0.01f)
            }
        }
    }

    /**
     * Where the faces of a body meet at [line], and at what angle (degrees): null if the line is
     * no edge of a triangle of the body.
     */
    private fun angleAt(shape: Shape, line: Line): Double? {
        val p = shape.positions
        fun corner(i: Int) = List(3) { p[i * 3 + it] }
        val normals = ArrayList<List<Double>>()
        for (t in 0 until shape.triangleCount) {
            val corners = List(3) { corner(shape.indices[t * 3 + it]) }
            if (line.from !in corners || line.to !in corners) continue
            val u = List(3) { (corners[1][it] - corners[0][it]).toDouble() }
            val v = List(3) { (corners[2][it] - corners[0][it]).toDouble() }
            val n = listOf(u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
            val length = sqrt(n.sumOf { it * it })
            normals.add(n.map { it / length })
        }
        if (normals.isEmpty()) return null
        if (normals.size != 2) return 180.0
        val cosine = (0 until 3).sumOf { normals[0][it] * normals[1][it] }.coerceIn(-1.0, 1.0)
        return Math.toDegrees(kotlin.math.acos(cosine))
    }

    @Test
    fun aDenseMachinedPartKeepsItsCreases() {
        // The same gear with few and with many triangles: above a few thousand, a body is no longer drawn with all its edges.
        for (slices in listOf(8, 11, 30)) {
            val gear = TestModels.gear(teeth = 40, radius = 40f, depth = 4f, height = 12f, slices = slices)
            val found = lines(MeshEdges.wireframe(gear.positions, gear.indices))
            println("a gear of ${gear.triangleCount} triangles: ${found.size} lines")
            if (slices > 8) assertTrue(gear.triangleCount > 3000)
            // every tooth keeps its four upright edges, from the plate to the top: the two of its tip, the two at its foot
            for (radius in listOf(40f, 36f)) {
                val upright = found.filter { line ->
                    line.ends.all { abs(sqrt(it[0] * it[0] + it[1] * it[1]) - radius) < 0.01f } && abs(line.from[0] - line.to[0]) < 1e-4f && abs(line.from[1] - line.to[1]) < 1e-4f
                }
                val places = upright.map { listOf(it.from[0], it.from[1]) }.toSet()
                assertEquals("upright edges at the radius $radius", 2 * 40, places.size)
                for (place in places) {
                    val height = upright.filter { listOf(it.from[0], it.from[1]) == place }.sumOf { it.length.toDouble() }
                    assertEquals("upright edge at $place", 12.0, height, 0.01)
                }
            }
            // and nothing but edges of the gear at which its faces meet at an angle: no line across the flat top or a flat flank
            for (line in found) {
                val angle = angleAt(gear, line)
                assertTrue("the line ${line.from} - ${line.to} is no edge of the gear", angle != null)
                assertTrue("the line ${line.from} - ${line.to} lies where the faces meet at $angle degrees", angle!! > 20.0)
            }
            // the rims of both caps, all the way around
            for (z in listOf(0f, 12f)) {
                val rim = found.filter { line -> line.ends.all { it[2] == z } }
                assertEquals("rim at $z", 4 * 40, rim.size)
            }
        }
    }

    @Test
    fun aDenseRoundBodyIsStillDrawnCoarse() {
        // A sculpture has hardly any creases: its shape shows in the edges of a coarse copy of it, not in a handful of lines.
        val sphere = TestModels.sphere(5)
        assertTrue(sphere.triangleCount > 3000)
        val found = lines(MeshEdges.wireframe(sphere.positions, sphere.indices))
        assertTrue("${found.size} lines", found.size in 200..2500)
        val mean = found.sumOf { it.length.toDouble() } / found.size
        assertTrue("mean length $mean", mean in 0.08..0.4)
    }

    @Test
    fun theNumberOfLinesIsLimited() {
        val sphere = TestModels.sphere(3)
        val few = lines(MeshEdges.wireframe(sphere.positions, sphere.indices, maxLines = 300))
        assertTrue("${few.size} lines", few.size in 30..300)
        val cube = TestModels.cube(10f)
        assertTrue(lines(MeshEdges.wireframe(cube.positions, cube.indices, maxLines = 5)).size <= 5)
        // a dense part with more creases than allowed: the sharpest of them (the rims, at a right angle) come first
        val gear = TestModels.gear(teeth = 40, radius = 40f, depth = 4f, height = 12f, slices = 11)
        val sharpest = lines(MeshEdges.wireframe(gear.positions, gear.indices, maxLines = 400))
        assertTrue("${sharpest.size} lines", sharpest.size in 320..400)
        assertEquals(320, sharpest.count { line -> line.ends.all { it[2] == 0f } || line.ends.all { it[2] == 12f } })
        val dense = TestModels.sphere(6)
        val outline = lines(MeshEdges.outline(dense.positions, dense.indices, maxLines = 2000))
        assertTrue("${outline.size} lines", outline.size in 500..2000)
        // an outline uses as many lines as it may: it is to follow the body closely
        val whole = lines(MeshEdges.outline(dense.positions, dense.indices))
        assertEquals(122_880, whole.size)
    }

    @Test
    fun aMillionTrianglesAreWorkedThroughInSeconds() {
        val figure = TestModels.fox(8, faceted = false)
        assertEquals(1_310_720, figure.triangleCount)
        var start = System.nanoTime()
        val wire = lines(MeshEdges.wireframe(figure.positions, figure.indices))
        val wireSeconds = (System.nanoTime() - start) / 1e9
        start = System.nanoTime()
        val outline = lines(MeshEdges.outline(figure.positions, figure.indices))
        val outlineSeconds = (System.nanoTime() - start) / 1e9
        println("1.3 million triangles: wireframe of ${wire.size} lines in %.2f s, outline of ${outline.size} lines in %.2f s".format(wireSeconds, outlineSeconds))
        assertTrue("${wire.size} lines", wire.size in 200..MeshEdges.WIRE_LINES)
        assertTrue("${outline.size} lines", outline.size in 20_000..MeshEdges.OUTLINE_LINES)
        assertTrue("the wireframe took $wireSeconds s", wireSeconds < 30.0)
        assertTrue("the outline took $outlineSeconds s", outlineSeconds < 30.0)
        // the lines stay on the figure: about 70 mm wide and 117 mm tall
        for (line in wire) {
            assertTrue(abs(line.from[0]) < 40f && line.from[2] in -0.01f..118f)
        }
    }

    @Test
    fun nonsenseDoesNoHarm() {
        assertEquals(0, MeshEdges.wireframe(FloatArray(0), IntArray(0)).size)
        assertEquals(0, MeshEdges.outline(FloatArray(0), IntArray(0)).size)
        val cube = TestModels.cube(10f)
        assertEquals(0, MeshEdges.wireframe(cube.positions, IntArray(0)).size)
        // all corners in one place
        assertEquals(0, MeshEdges.wireframe(FloatArray(9) { 1f }, intArrayOf(0, 1, 2)).size)
        // a triangle without area among good ones, and one that names corners which do not exist
        val indices = cube.indices + intArrayOf(0, 0, 1, 0, 99, 2, -1, 1, 2)
        assertTheTwelveEdgesOfACube(lines(MeshEdges.wireframe(cube.positions, indices)), 10f)
        // numbers that are none
        val broken = cube.positions.copyOf().also {
            it[4] = Float.NaN
            it[8] = Float.POSITIVE_INFINITY
        }
        MeshEdges.wireframe(broken, cube.indices)
        MeshEdges.outline(broken, cube.indices)
        // an array that ends in the middle of a corner or of a triangle
        MeshEdges.wireframe(cube.positions.copyOf(23), cube.indices.copyOf(35))
    }
}
