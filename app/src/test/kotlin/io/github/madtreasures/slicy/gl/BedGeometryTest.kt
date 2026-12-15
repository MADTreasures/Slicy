package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BedGeometryTest {
    private fun rectangle(x0: Double, y0: Double, x1: Double, y1: Double) =
        listOf(Point2(x0, y0), Point2(x1, y0), Point2(x1, y1), Point2(x0, y1))

    /** The plate of the H2D: each nozzle misses a strip of 25 mm at the other side. */
    private val h2d = Bed(
        Point2(0.0, 0.0), Point2(350.0, 320.0), 325.0, rectangle(0.0, 0.0, 350.0, 320.0),
        listOf(rectangle(0.0, 0.0, 325.0, 320.0), rectangle(25.0, 0.0, 350.0, 320.0)), listOf(325.0, 320.0), emptyList(),
    )

    private fun BedGeometry.points(range: BedGeometry.Range): List<List<Float>> =
        (range.first until range.first + range.count).map { listOf(vertices[it * 3], vertices[it * 3 + 1], vertices[it * 3 + 2]) }

    @Test
    fun thePartsFollowEachOtherWithoutGaps() {
        val geometry = BedGeometry(h2d)
        val parts = listOf(
            geometry.plate, geometry.minorGrid, geometry.majorGrid, geometry.border, geometry.leftLimit, geometry.rightLimit, geometry.exclude,
        )
        var next = 0
        for (part in parts) {
            assertEquals(next, part.first)
            next += part.count
        }
        assertEquals(geometry.vertices.size, next * 3)
    }

    @Test
    fun gridOfTheH2dPlate() {
        val geometry = BedGeometry(h2d)
        assertEquals(6, geometry.plate.count)
        assertEquals(8, geometry.border.count)
        // lines every 10 mm between the borders: 34 across and 31 along, 6 + 6 of them at multiples of 50 mm
        assertEquals(2 * 12, geometry.majorGrid.count)
        assertEquals(2 * (34 + 31 - 12), geometry.minorGrid.count)
        val major = geometry.points(geometry.majorGrid)
        assertTrue(major.all { (x, y, _) -> x % 50f == 0f || y % 50f == 0f })
        assertTrue(major.any { (x, _, _) -> x == 300f } && major.any { (_, y, _) -> y == 300f })
        val all = geometry.points(geometry.minorGrid) + major
        assertTrue(all.all { (x, y, z) -> x in 0f..350f && y in 0f..320f && z > 0f })
    }

    @Test
    fun onlyTheInnerEdgesOfTheNozzleAreasAreDrawn() {
        val geometry = BedGeometry(h2d)
        assertEquals(listOf(listOf(325f, 0f), listOf(325f, 320f)), geometry.points(geometry.leftLimit).map { it.take(2) })
        assertEquals(listOf(listOf(25f, 320f), listOf(25f, 0f)), geometry.points(geometry.rightLimit).map { it.take(2) })
    }

    @Test
    fun aPrinterWithOneNozzleHasNoLimits() {
        val single = Bed(Point2(0.0, 0.0), Point2(256.0, 256.0), 256.0, rectangle(0.0, 0.0, 256.0, 256.0), emptyList(), emptyList(), emptyList())
        val geometry = BedGeometry(single)
        assertEquals(0, geometry.leftLimit.count)
        assertEquals(0, geometry.rightLimit.count)
        assertEquals(0, geometry.exclude.count)
        // 25 lines in each direction, 5 of them at multiples of 50 mm
        assertEquals(2 * 10, geometry.majorGrid.count)
        assertEquals(2 * 40, geometry.minorGrid.count)
    }

    @Test
    fun aPlateThatDoesNotStartAtZeroKeepsItsGridOnRoundNumbers() {
        val bed = Bed(Point2(-15.0, -5.0), Point2(25.0, 15.0), 100.0, emptyList(), emptyList(), emptyList(), emptyList())
        val geometry = BedGeometry(bed)
        val xs = (geometry.points(geometry.minorGrid) + geometry.points(geometry.majorGrid))
            .filter { (_, y, _) -> y == -5f || y == 15f }.map { it[0] }.distinct().sorted()
        assertEquals(listOf(-10f, 0f, 10f, 20f), xs)
        // the line through zero counts as one of the strong lines
        assertTrue(geometry.points(geometry.majorGrid).any { (x, _, _) -> x == 0f })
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
    }
}
