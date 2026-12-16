package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plate as a body. Its grid is no geometry any more: the shader of the plate draws it, and
 * PlatePictureTest looks at the picture to see that the lines lie on round numbers.
 */
class BedGeometryTest {
    private fun rectangle(x0: Double, y0: Double, x1: Double, y1: Double) =
        listOf(Point2(x0, y0), Point2(x1, y0), Point2(x1, y1), Point2(x0, y1))

    /** The plate of the H2D: each nozzle misses a strip of 25 mm at the other side. */
    private val h2d = Bed(
        Point2(0.0, 0.0), Point2(350.0, 320.0), 325.0, rectangle(0.0, 0.0, 350.0, 320.0),
        listOf(rectangle(0.0, 0.0, 325.0, 320.0), rectangle(25.0, 0.0, 350.0, 320.0)), listOf(325.0, 320.0), emptyList(),
    )

    private fun square(size: Double) = Bed(Point2(0.0, 0.0), Point2(size, size), size, rectangle(0.0, 0.0, size, size), emptyList(), emptyList(), emptyList())

    private fun BedGeometry.points(range: BedGeometry.Range): List<List<Float>> =
        (range.first until range.first + range.count).map { listOf(vertices[it * 3], vertices[it * 3 + 1], vertices[it * 3 + 2]) }

    /** Both ends of every line of an array of lines. */
    private fun ends(lines: FloatArray): List<List<List<Float>>> = (0 until lines.size / MeshEdges.STRIDE).map { line ->
        val at = line * MeshEdges.STRIDE
        listOf(lines.slice(at until at + 3), lines.slice(at + 3 until at + 6))
    }

    @Test
    fun thePartsFollowEachOtherWithoutGaps() {
        val geometry = BedGeometry(h2d.copy(exclude = rectangle(0.0, 0.0, 18.0, 28.0)))
        var next = 0
        for (part in listOf(geometry.top, geometry.sides, geometry.exclude)) {
            assertEquals(next, part.first)
            next += part.count
        }
        assertEquals(geometry.vertices.size, next * 3)
    }

    @Test
    fun theSlabOfTheH2dPlate() {
        val geometry = BedGeometry(h2d)
        assertEquals(listOf(0f, 0f, 350f, 320f), listOf(geometry.minX, geometry.minY, geometry.maxX, geometry.maxY))
        // the surface: two triangles at height 0 from corner to corner
        val top = geometry.points(geometry.top)
        assertEquals(6, top.size)
        assertTrue(top.all { (_, _, z) -> z == 0f })
        assertEquals(setOf(listOf(0f, 0f), listOf(350f, 0f), listOf(350f, 320f), listOf(0f, 320f)), top.map { it.take(2) }.toSet())
        // four sides of two triangles each, from the surface down to the underside
        val sides = geometry.points(geometry.sides)
        assertEquals(24, sides.size)
        assertEquals(setOf(0f, -geometry.thickness), sides.map { it[2] }.toSet())
        assertTrue(sides.all { (x, y, _) -> x == 0f || x == 350f || y == 0f || y == 320f })
        // every side has an area: the plate is closed all around
        for (side in 0 until 4) {
            val corners = sides.subList(side * 6, side * 6 + 6)
            assertEquals(2, corners.map { it.take(2) }.toSet().size)
            assertEquals(2, corners.map { it[2] }.toSet().size)
        }
    }

    @Test
    fun theEdgeThatGlowsRunsAroundTheSurface() {
        val geometry = BedGeometry(h2d)
        val rim = ends(geometry.rim)
        assertEquals(4, rim.size)
        assertTrue(rim.flatten().all { it[2] == 0f })
        assertEquals(
            setOf(listOf(0f, 0f, 0f), listOf(350f, 0f, 0f), listOf(350f, 320f, 0f), listOf(0f, 320f, 0f)),
            rim.map { it[0] }.toSet(),
        )
        // each edge ends where the next begins
        for (i in 0 until 4) assertEquals(rim[i][1], rim[(i + 1) % 4][0])
        // the underside and the four corners
        val foot = ends(geometry.foot)
        assertEquals(8, foot.size)
        assertEquals(4, foot.count { (from, to) -> from[2] == -geometry.thickness && to[2] == -geometry.thickness })
        assertEquals(4, foot.count { (from, to) -> from.take(2) == to.take(2) && from[2] == -geometry.thickness && to[2] == 0f })
    }

    @Test
    fun linesOfThePlateHaveNoFacesBesideThem() {
        // the two last points of a line are the corners of the faces beside it; without faces they repeat its first end
        val geometry = BedGeometry(h2d)
        for (lines in listOf(geometry.rim, geometry.foot, geometry.leftLimit, geometry.rightLimit)) {
            assertEquals(0, lines.size % MeshEdges.STRIDE)
            for (at in lines.indices step MeshEdges.STRIDE) {
                val from = lines.slice(at until at + 3)
                assertEquals(from, lines.slice(at + 6 until at + 9))
                assertEquals(from, lines.slice(at + 9 until at + 12))
            }
        }
    }

    @Test
    fun aLargePlateIsThickerThanASmallOne() {
        assertEquals(2.5f, BedGeometry(square(180.0)).thickness, 0.001f)
        assertEquals(0.012f * 256f, BedGeometry(square(256.0)).thickness, 0.001f)
        assertEquals(0.012f * 350f, BedGeometry(h2d).thickness, 0.001f)
        assertEquals(5f, BedGeometry(square(1000.0)).thickness, 0.001f)
    }

    @Test
    fun onlyTheInnerEdgesOfTheNozzleAreasAreDrawn() {
        val geometry = BedGeometry(h2d)
        assertEquals(listOf(listOf(listOf(325f, 0f), listOf(325f, 320f))), ends(geometry.leftLimit).map { line -> line.map { it.take(2) } })
        assertEquals(listOf(listOf(listOf(25f, 320f), listOf(25f, 0f))), ends(geometry.rightLimit).map { line -> line.map { it.take(2) } })
        // a hair above the surface, so that the plate does not hide them
        assertTrue((ends(geometry.leftLimit) + ends(geometry.rightLimit)).flatten().all { it[2] > 0f && it[2] < 0.1f })
    }

    @Test
    fun aPrinterWithOneNozzleHasNoLimits() {
        val geometry = BedGeometry(square(256.0))
        assertEquals(0, geometry.leftLimit.size)
        assertEquals(0, geometry.rightLimit.size)
        assertEquals(0, geometry.exclude.count)
        assertEquals(6, geometry.top.count)
        assertEquals(24, geometry.sides.count)
        assertEquals(4 * MeshEdges.STRIDE, geometry.rim.size)
    }

    @Test
    fun aPlateThatDoesNotStartAtZeroIsWhereThePrinterSaysItIs() {
        val bed = Bed(Point2(-15.0, -5.0), Point2(25.0, 15.0), 100.0, emptyList(), emptyList(), emptyList(), emptyList())
        val geometry = BedGeometry(bed)
        assertEquals(listOf(-15f, -5f, 25f, 15f), listOf(geometry.minX, geometry.minY, geometry.maxX, geometry.maxY))
        val top = geometry.points(geometry.top)
        assertEquals(setOf(-15f, 25f), top.map { it[0] }.toSet())
        assertEquals(setOf(-5f, 15f), top.map { it[1] }.toSet())
        assertEquals(setOf(listOf(-15f, -5f), listOf(25f, -5f), listOf(25f, 15f), listOf(-15f, 15f)), ends(geometry.rim).map { it[0].take(2) }.toSet())
    }

    @Test
    fun areasThatThePrinterKeepsForItselfBecomeTwoTrianglesEach() {
        val bed = h2d.copy(exclude = rectangle(0.0, 0.0, 18.0, 28.0) + rectangle(300.0, 0.0, 350.0, 10.0) + listOf(Point2(1.0, 1.0)))
        val geometry = BedGeometry(bed)
        assertEquals(12, geometry.exclude.count)
        val points = geometry.points(geometry.exclude).map { it.take(2) }
        assertEquals(listOf(0f, 0f), points[0])
        assertEquals(listOf(18f, 28f), points[2])
        assertEquals(listOf(0f, 28f), points[5])
        assertEquals(listOf(300f, 0f), points[6])
        assertTrue(geometry.points(geometry.exclude).all { it[2] > 0f && it[2] < 0.1f })
    }
}
