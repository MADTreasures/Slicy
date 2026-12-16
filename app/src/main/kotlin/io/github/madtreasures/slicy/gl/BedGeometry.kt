package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Point2
import kotlin.math.abs
import kotlin.math.max

/**
 * The build plate as a slab of dark glass: its surface and sides as triangles, its edges and, for
 * printers with two nozzles, the limits of what each nozzle reaches as lines. The grid on the
 * surface is not geometry: the shader of the plate draws it (see Shaders.PLATE_FRAGMENT).
 *
 * Triangles are ranges of vertices ([Range.first], count) in [vertices] (x, y, z each). Lines are
 * arrays of their own in the form that [LineSet] takes.
 */
internal class BedGeometry(bed: Bed) {
    class Range(val first: Int, val count: Int)

    val minX = bed.min.x.toFloat()
    val minY = bed.min.y.toFloat()
    val maxX = bed.max.x.toFloat()
    val maxY = bed.max.y.toFloat()

    /** how far the slab reaches below the surface (mm): a little more for a large plate */
    val thickness: Float = (0.012f * max(maxX - minX, maxY - minY)).coerceIn(2.5f, 5f)

    val vertices: FloatArray
    val top: Range
    val sides: Range
    val exclude: Range

    /** the edge around the surface, which glows */
    val rim: FloatArray

    /** the edges of the underside and of the four corners */
    val foot: FloatArray

    val leftLimit: FloatArray
    val rightLimit: FloatArray

    init {
        val out = ArrayList<Float>(256)
        var start = 0
        fun vertex(x: Double, y: Double, z: Double) {
            out.add(x.toFloat())
            out.add(y.toFloat())
            out.add(z.toFloat())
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
        val low = -thickness.toDouble()

        vertex(x0, y0, 0.0); vertex(x1, y0, 0.0); vertex(x1, y1, 0.0)
        vertex(x0, y0, 0.0); vertex(x1, y1, 0.0); vertex(x0, y1, 0.0)
        top = finish()

        val corners = arrayOf(doubleArrayOf(x0, y0), doubleArrayOf(x1, y0), doubleArrayOf(x1, y1), doubleArrayOf(x0, y1))
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            vertex(a[0], a[1], low); vertex(b[0], b[1], low); vertex(b[0], b[1], 0.0)
            vertex(a[0], a[1], low); vertex(b[0], b[1], 0.0); vertex(a[0], a[1], 0.0)
        }
        sides = finish()

        var i = 0
        while (i + 3 < bed.exclude.size) {
            val p = bed.exclude
            vertex(p[i].x, p[i].y, LINE_Z); vertex(p[i + 1].x, p[i + 1].y, LINE_Z); vertex(p[i + 2].x, p[i + 2].y, LINE_Z)
            vertex(p[i].x, p[i].y, LINE_Z); vertex(p[i + 2].x, p[i + 2].y, LINE_Z); vertex(p[i + 3].x, p[i + 3].y, LINE_Z)
            i += 4
        }
        exclude = finish()
        vertices = out.toFloatArray()

        val lines = ArrayList<Float>(64)
        fun line(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double) {
            // no faces beside these lines: the places of the two corners repeat the first end
            for (k in 0 until 4) {
                val second = k == 1
                lines.add((if (second) bx else ax).toFloat())
                lines.add((if (second) by else ay).toFloat())
                lines.add((if (second) bz else az).toFloat())
            }
        }
        fun take(): FloatArray = lines.toFloatArray().also { lines.clear() }

        for (k in 0 until 4) {
            val a = corners[k]
            val b = corners[(k + 1) % 4]
            line(a[0], a[1], 0.0, b[0], b[1], 0.0)
        }
        rim = take()

        for (k in 0 until 4) {
            val a = corners[k]
            val b = corners[(k + 1) % 4]
            line(a[0], a[1], low, b[0], b[1], low)
            line(a[0], a[1], low, a[0], a[1], 0.0)
        }
        foot = take()

        // Only the edges inside the plate say something: the others are the plate's own border.
        fun innerEdges(area: List<Point2>) {
            if (area.size < 3) return
            for (k in area.indices) {
                val a = area[k]
                val b = area[(k + 1) % area.size]
                val mx = (a.x + b.x) / 2
                val my = (a.y + b.y) / 2
                val onBorder = abs(mx - x0) < 0.5 || abs(mx - x1) < 0.5 || abs(my - y0) < 0.5 || abs(my - y1) < 0.5
                if (!onBorder) line(a.x, a.y, LINE_Z, b.x, b.y, LINE_Z)
            }
        }
        if (bed.extruderAreas.size >= 2) innerEdges(bed.extruderAreas[0])
        leftLimit = take()
        if (bed.extruderAreas.size >= 2) innerEdges(bed.extruderAreas[1])
        rightLimit = take()
    }

    private companion object {
        /** what lies on the plate is drawn a hair above it */
        const val LINE_Z = 0.02
    }
}
