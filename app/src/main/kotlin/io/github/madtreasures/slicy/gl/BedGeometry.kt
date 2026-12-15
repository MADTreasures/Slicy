package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Vertices of the build plate picture: the plate itself, a grid of 10 mm, its border and, for
 * printers with two nozzles, the limits of what each nozzle reaches. Each part is a range of
 * vertices ([first], count) in [vertices] (x, y, z each).
 */
internal class BedGeometry(bed: Bed) {
    class Range(val first: Int, val count: Int)

    val vertices: FloatArray
    val plate: Range // triangles
    val minorGrid: Range // lines
    val majorGrid: Range // lines
    val border: Range // lines
    val leftLimit: Range // lines
    val rightLimit: Range // lines
    val exclude: Range // triangles

    init {
        val out = ArrayList<Float>(4096)
        var start = 0
        fun vertex(x: Double, y: Double, z: Double) {
            out.add(x.toFloat())
            out.add(y.toFloat())
            out.add(z.toFloat())
        }
        fun line(x1: Double, y1: Double, x2: Double, y2: Double, z: Double) {
            vertex(x1, y1, z)
            vertex(x2, y2, z)
        }
        fun finish(): Range {
            val first = start
            start = out.size / 3
            return Range(first, start - first)
        }

        val x0 = bed.min.x
        val y0 = bed.min.y
        val x1 = bed.max.x
        val y1 = bed.max.y

        vertex(x0, y0, 0.0); vertex(x1, y0, 0.0); vertex(x1, y1, 0.0)
        vertex(x0, y0, 0.0); vertex(x1, y1, 0.0); vertex(x0, y1, 0.0)
        plate = finish()

        val minor = ArrayList<DoubleArray>()
        val major = ArrayList<DoubleArray>()
        var gx = ceil((x0 + 0.001) / STEP) * STEP
        while (gx < x1 - 0.001) {
            (if (isMajor(gx)) major else minor).add(doubleArrayOf(gx, y0, gx, y1))
            gx += STEP
        }
        var gy = ceil((y0 + 0.001) / STEP) * STEP
        while (gy < y1 - 0.001) {
            (if (isMajor(gy)) major else minor).add(doubleArrayOf(x0, gy, x1, gy))
            gy += STEP
        }
        for (l in minor) line(l[0], l[1], l[2], l[3], LINE_Z)
        minorGrid = finish()
        for (l in major) line(l[0], l[1], l[2], l[3], LINE_Z)
        majorGrid = finish()

        line(x0, y0, x1, y0, LINE_Z); line(x1, y0, x1, y1, LINE_Z)
        line(x1, y1, x0, y1, LINE_Z); line(x0, y1, x0, y0, LINE_Z)
        border = finish()

        // Only the edges inside the plate say something: the others are the plate's own border.
        fun innerEdges(area: List<Point2>) {
            if (area.size < 3) return
            for (i in area.indices) {
                val a = area[i]
                val b = area[(i + 1) % area.size]
                val mx = (a.x + b.x) / 2
                val my = (a.y + b.y) / 2
                val onBorder = abs(mx - x0) < 0.5 || abs(mx - x1) < 0.5 || abs(my - y0) < 0.5 || abs(my - y1) < 0.5
                if (!onBorder) line(a.x, a.y, b.x, b.y, LINE_Z * 2)
            }
        }
        if (bed.extruderAreas.size >= 2) innerEdges(bed.extruderAreas[0])
        leftLimit = finish()
        if (bed.extruderAreas.size >= 2) innerEdges(bed.extruderAreas[1])
        rightLimit = finish()

        var i = 0
        while (i + 3 < bed.exclude.size) {
            val p = bed.exclude
            vertex(p[i].x, p[i].y, LINE_Z); vertex(p[i + 1].x, p[i + 1].y, LINE_Z); vertex(p[i + 2].x, p[i + 2].y, LINE_Z)
            vertex(p[i].x, p[i].y, LINE_Z); vertex(p[i + 2].x, p[i + 2].y, LINE_Z); vertex(p[i + 3].x, p[i + 3].y, LINE_Z)
            i += 4
        }
        exclude = finish()

        vertices = out.toFloatArray()
    }

    private fun isMajor(value: Double): Boolean {
        val steps = value / (STEP * 5)
        return abs(steps - floor(steps + 0.5)) < 1e-6
    }

    private companion object {
        const val STEP = 10.0
        const val LINE_Z = 0.02
    }
}
