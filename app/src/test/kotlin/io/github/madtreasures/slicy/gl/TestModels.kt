package io.github.madtreasures.slicy.gl

import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.MeshData
import io.github.madtreasures.slicy.engine.Point2
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.SceneInstance
import io.github.madtreasures.slicy.engine.SceneObject
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.engine.WipeTower
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** A body made for a test: corners (x, y, z each) and triangles (three corners each). */
class Shape(val positions: FloatArray, val indices: IntArray) {
    val triangleCount: Int get() = indices.size / 3

    fun mesh(filament: Int = 1): MeshData = MeshData(positions, indices, intArrayOf(0, indices.size, filament))

    /** The least and the greatest x, y, z after the matrix was applied. */
    fun bounds(matrix: FloatArray = Mat4.identity()): Pair<FloatArray, FloatArray> {
        val low = FloatArray(3) { Float.POSITIVE_INFINITY }
        val high = FloatArray(3) { Float.NEGATIVE_INFINITY }
        for (i in 0 until positions.size / 3) {
            val p = Mat4.transform(matrix, positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2])
            for (axis in 0 until 3) {
                low[axis] = min(low[axis], p[axis])
                high[axis] = max(high[axis], p[axis])
            }
        }
        return low to high
    }
}

/** Where a point of the scene (mm) appears in a picture of the given size: x and y in pixels from the top left corner. */
fun Camera.pixel(x: Float, y: Float, z: Float, width: Int, height: Int): FloatArray {
    val p = Mat4.transform(Mat4.multiply(projection(width.toFloat() / height), view()), x, y, z)
    return floatArrayOf((p[0] / p[3] * 0.5f + 0.5f) * width, (0.5f - p[1] / p[3] * 0.5f) * height)
}

/** What a picture shows along the edge of the plate: at how many places it glows, at how many it does not. */
class PlateEdge(val glowing: Int, val dark: Int, val seen: List<String>)

/**
 * Looks at a picture along the edge of the plate, away from the borders of the picture (where
 * everything fades) and not where [covered] says that something stands in front of the edge.
 * The light has to be cyan on the left of the picture and purple on its right.
 */
fun plateEdge(picture: GlPicture, camera: Camera, bed: Bed, covered: (GlPicture) -> Boolean = { false }): PlateEdge {
    val seen = ArrayList<String>()
    var glowing = 0
    var dark = 0
    val x0 = bed.min.x.toFloat()
    val y0 = bed.min.y.toFloat()
    val x1 = bed.max.x.toFloat()
    val y1 = bed.max.y.toFloat()
    for (edge in 0 until 4) {
        for (i in 0..32) {
            val t = i / 32f
            val x = when (edge) { 0 -> x0 + t * (x1 - x0); 1 -> x1; 2 -> x1 - t * (x1 - x0); else -> x0 }
            val y = when (edge) { 0 -> y0; 1 -> y0 + t * (y1 - y0); 2 -> y1; else -> y1 - t * (y1 - y0) }
            val p = camera.pixel(x, y, 0f, picture.width, picture.height)
            if (p[0] !in 0.22f * picture.width..0.78f * picture.width || p[1] !in 0.15f * picture.height..0.85f * picture.height) continue
            val spot = picture.around(p[0], p[1], 4)
            if (covered(spot)) continue
            val light = spot.pixels.filter { (it and 0xFF) > 150 && ((it shr 16) and 0xFF) + ((it shr 8) and 0xFF) + (it and 0xFF) > 330 }
            if (light.size < 4) {
                dark++
                seen.add("%.0f,%.0f at %.0f,%.0f: dark".format(x, y, p[0], p[1]))
                continue
            }
            glowing++
            val red = light.sumOf { (it shr 16) and 0xFF } / light.size
            val green = light.sumOf { (it shr 8) and 0xFF } / light.size
            seen.add("%.0f,%.0f at %.0f,%.0f: red %d green %d".format(x, y, p[0], p[1], red, green))
            if (p[0] < 0.4f * picture.width) check(green > red + 40) { "the edge is not cyan on the left: $seen" }
            if (p[0] > 0.66f * picture.width) check(red > green - 25) { "the edge is not purple on the right: $seen" }
        }
    }
    return PlateEdge(glowing, dark, seen)
}

/** Models and scenes that the tests of the 3D views draw. Everything is computed: no files. */
object TestModels {
    fun cube(size: Float): Shape = Shape(
        floatArrayOf(0f, 0f, 0f, size, 0f, 0f, size, size, 0f, 0f, size, 0f, 0f, 0f, size, size, 0f, size, size, size, size, 0f, size, size),
        intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7),
    )

    /**
     * A flat body: an outline on the plate (x and y of every corner in turn, counterclockwise
     * seen from above, no holes) pulled up to a height.
     */
    fun extruded(outline: FloatArray, height: Float): Shape {
        val n = outline.size / 2
        val positions = FloatArray(n * 6)
        for (i in 0 until n) {
            for (level in 0..1) {
                positions[(level * n + i) * 3] = outline[i * 2]
                positions[(level * n + i) * 3 + 1] = outline[i * 2 + 1]
                positions[(level * n + i) * 3 + 2] = level * height
            }
        }
        fun turn(a: Int, b: Int, c: Int): Float =
            (outline[b * 2] - outline[a * 2]) * (outline[c * 2 + 1] - outline[a * 2 + 1]) - (outline[b * 2 + 1] - outline[a * 2 + 1]) * (outline[c * 2] - outline[a * 2])
        val indices = ArrayList<Int>()
        // the bottom looks down, the top up: corners are cut off the outline one after the other
        val left = ArrayList((0 until n).toList())
        fun cut(a: Int, b: Int, c: Int) = indices.addAll(listOf(a, c, b, n + a, n + b, n + c))
        while (left.size > 3) {
            val k = left.indices.first { k ->
                val a = left[(k + left.size - 1) % left.size]
                val b = left[k]
                val c = left[(k + 1) % left.size]
                turn(a, b, c) > 0f && left.none { it != a && it != b && it != c && turn(a, b, it) > 0f && turn(b, c, it) > 0f && turn(c, a, it) > 0f }
            }
            cut(left[(k + left.size - 1) % left.size], left[k], left[(k + 1) % left.size])
            left.removeAt(k)
        }
        cut(left[0], left[1], left[2])
        for (i in 0 until n) {
            val j = (i + 1) % n
            indices.addAll(listOf(i, j, n + j, i, n + j, n + i))
        }
        return Shape(positions, indices.toIntArray())
    }

    /** A matrix that turns around the vertical axis (degrees, counterclockwise seen from above), then moves. */
    fun placed(x: Float, y: Float, turn: Float = 0f, scale: Float = 1f): FloatArray {
        val c = cos(Math.toRadians(turn.toDouble())).toFloat() * scale
        val s = sin(Math.toRadians(turn.toDouble())).toFloat() * scale
        return floatArrayOf(c, s, 0f, 0f, -s, c, 0f, 0f, 0f, 0f, scale, 0f, x, y, 0f, 1f)
    }

    // --- the sphere of triangles that the figures are made from ----------------------------------

    /** Remembers the corner in the middle of every edge that was halved. */
    private class Middles(expected: Int) {
        private var capacity = Integer.highestOneBit(max(expected * 2, 16) - 1) shl 1
        private val keys = LongArray(capacity)
        private val values = IntArray(capacity)

        fun find(key: Long, make: () -> Int): Int {
            var slot = ((key * -0x61c8864680b583ebL) ushr 40).toInt() and (capacity - 1)
            while (true) {
                if (keys[slot] == key) return values[slot]
                if (keys[slot] == 0L) {
                    keys[slot] = key
                    values[slot] = make()
                    return values[slot]
                }
                slot = (slot + 1) and (capacity - 1)
            }
        }
    }

    /**
     * The sphere of radius 1 made of 20 * 4^[subdivisions] triangles of about the same size
     * (2: 320, 3: 1280, 6: 81 920, 8: 1 310 720).
     */
    fun sphere(subdivisions: Int): Shape {
        val t = (1.0 + sqrt(5.0)) / 2.0
        val start = doubleArrayOf(
            -1.0, t, 0.0, 1.0, t, 0.0, -1.0, -t, 0.0, 1.0, -t, 0.0,
            0.0, -1.0, t, 0.0, 1.0, t, 0.0, -1.0, -t, 0.0, 1.0, -t,
            t, 0.0, -1.0, t, 0.0, 1.0, -t, 0.0, -1.0, -t, 0.0, 1.0,
        )
        val faces = 20 * (1 shl (2 * subdivisions))
        val corners = faces / 2 + 2
        val positions = FloatArray(corners * 3)
        var count = 0
        fun add(x: Double, y: Double, z: Double): Int {
            val length = sqrt(x * x + y * y + z * z)
            positions[count * 3] = (x / length).toFloat()
            positions[count * 3 + 1] = (y / length).toFloat()
            positions[count * 3 + 2] = (z / length).toFloat()
            return count++
        }
        for (i in 0 until 12) add(start[i * 3], start[i * 3 + 1], start[i * 3 + 2])
        var indices = intArrayOf(
            0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11, 1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
            3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9, 4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1,
        )
        repeat(subdivisions) {
            val middles = Middles(indices.size / 2)
            fun middle(a: Int, b: Int): Int = middles.find((min(a, b).toLong() shl 32) or max(a, b).toLong() + 1) {
                add(
                    (positions[a * 3] + positions[b * 3]).toDouble(),
                    (positions[a * 3 + 1] + positions[b * 3 + 1]).toDouble(),
                    (positions[a * 3 + 2] + positions[b * 3 + 2]).toDouble(),
                )
            }
            val next = IntArray(indices.size * 4)
            var at = 0
            for (f in 0 until indices.size / 3) {
                val a = indices[f * 3]
                val b = indices[f * 3 + 1]
                val c = indices[f * 3 + 2]
                val ab = middle(a, b)
                val bc = middle(b, c)
                val ca = middle(c, a)
                for (corner in intArrayOf(a, ab, ca, b, bc, ab, c, ca, bc, ab, bc, ca)) next[at++] = corner
            }
            indices = next
        }
        check(count == corners) { "$count corners instead of $corners" }
        return Shape(positions, indices)
    }

    // --- a figure: the head of a fox on its neck ---------------------------------------------------

    /**
     * A spur gear standing on the plate: [teeth] teeth reaching out to [radius], [depth] deep, the
     * body [height] tall. Every tooth has four flat faces (a flank, the top, a flank, the bottom
     * between two teeth); the sides are made of [slices] bands of triangles, so that the same gear
     * can have few triangles or many. The caps are fans around their middle.
     */
    fun gear(teeth: Int, radius: Float, depth: Float, height: Float, slices: Int): Shape {
        val profile = ArrayList<Pair<Float, Float>>()
        for (tooth in 0 until teeth) {
            for ((part, r) in listOf(0.0 to radius - depth, 0.15 to radius, 0.45 to radius, 0.6 to radius - depth)) {
                val angle = (tooth + part) * 2.0 * PI / teeth
                profile.add((cos(angle) * r).toFloat() to (sin(angle) * r).toFloat())
            }
        }
        val n = profile.size
        val positions = ArrayList<Float>()
        for (slice in 0..slices) for ((x, y) in profile) positions.addAll(listOf(x, y, height * slice / slices))
        val bottom = positions.size / 3
        positions.addAll(listOf(0f, 0f, 0f))
        val top = positions.size / 3
        positions.addAll(listOf(0f, 0f, height))
        val indices = ArrayList<Int>()
        for (slice in 0 until slices) {
            for (i in 0 until n) {
                val a = slice * n + i
                val b = slice * n + (i + 1) % n
                val c = (slice + 1) * n + (i + 1) % n
                val d = (slice + 1) * n + i
                indices.addAll(listOf(a, b, c, a, c, d))
            }
        }
        for (i in 0 until n) {
            indices.addAll(listOf(bottom, (i + 1) % n, i))
            indices.addAll(listOf(top, slices * n + i, slices * n + (i + 1) % n))
        }
        return Shape(positions.toFloatArray(), indices.toIntArray())
    }

    /**
     * A cone standing on z = 0: its rim of [segments] corners at [radius], its tip [height] above
     * the middle. The side is a fan around the tip and the bottom a fan around its middle: at
     * each of the two, [segments] triangles meet.
     */
    fun cone(segments: Int, radius: Float, height: Float): Shape {
        val positions = FloatArray((segments + 2) * 3)
        for (i in 0 until segments) {
            val angle = i * 2.0 * PI / segments
            positions[i * 3] = (cos(angle) * radius).toFloat()
            positions[i * 3 + 1] = (sin(angle) * radius).toFloat()
        }
        val tip = segments
        val middle = segments + 1
        positions[tip * 3 + 2] = height
        val indices = IntArray(segments * 6)
        for (i in 0 until segments) {
            val next = (i + 1) % segments
            intArrayOf(i, next, tip, middle, next, i).copyInto(indices, i * 6)
        }
        return Shape(positions, indices)
    }

    /** A flat round disc on z = 0: a fan of [segments] triangles around its middle, with as many corners on its rim at [radius]. */
    fun disc(segments: Int, radius: Float): Shape {
        val positions = FloatArray((segments + 1) * 3)
        for (i in 0 until segments) {
            val angle = i * 2.0 * PI / segments
            positions[i * 3] = (cos(angle) * radius).toFloat()
            positions[i * 3 + 1] = (sin(angle) * radius).toFloat()
        }
        val middle = segments
        val indices = IntArray(segments * 3)
        for (i in 0 until segments) intArrayOf(middle, i, (i + 1) % segments).copyInto(indices, i * 3)
        return Shape(positions, indices)
    }

    /**
     * [n] x [n] separate boxes in one body, as a part with an array of pins has them: each [size]
     * x [size] x [height] mm, [pitch] mm from one to the next along x and y, the first at the
     * origin. Each is a [cube] of 12 triangles with 12 edges at a right angle. With [turn] the
     * array is turned by so many degrees about the vertical axis through the origin.
     */
    fun boxes(n: Int, pitch: Float, size: Float, height: Float, turn: Float = 0f): Shape {
        val unit = cube(1f)
        val c = cos(Math.toRadians(turn.toDouble()))
        val s = sin(Math.toRadians(turn.toDouble()))
        val positions = FloatArray(n * n * 8 * 3)
        val indices = IntArray(n * n * unit.indices.size)
        for (row in 0 until n) {
            for (column in 0 until n) {
                val box = row * n + column
                for (corner in 0 until 8) {
                    val x = column * pitch + unit.positions[corner * 3] * size
                    val y = row * pitch + unit.positions[corner * 3 + 1] * size
                    // (not turned, the numbers stay exactly what they are)
                    positions[(box * 8 + corner) * 3] = (x * c - y * s).toFloat()
                    positions[(box * 8 + corner) * 3 + 1] = (x * s + y * c).toFloat()
                    positions[(box * 8 + corner) * 3 + 2] = unit.positions[corner * 3 + 2] * height
                }
                for (k in unit.indices.indices) indices[box * unit.indices.size + k] = box * 8 + unit.indices[k]
            }
        }
        return Shape(positions, indices)
    }

    /**
     * A plate of [n] x [n] squares of [cell] mm, [thickness] mm thick, with a round hole of
     * [radius] mm (less than half a square) in the middle of every square, its rim made of
     * [segments] corners (a multiple of 8): a part as a CAD program writes it. Between the holes
     * the faces are fans from the corners of the squares, so that the sides of the squares, and
     * the sides of the plate, are long edges, where the rims of the holes are made of many short
     * ones. All of them meet their faces at a right angle. The plate lies on z = 0, its corner at
     * the origin.
     */
    fun perforatedPlate(n: Int, cell: Float, radius: Float, thickness: Float, segments: Int): Shape {
        require(segments % 8 == 0 && radius < cell / 2)
        val positions = ArrayList<Float>()
        val indices = ArrayList<Int>()
        fun point(x: Float, y: Float, z: Float): Int {
            positions.add(x)
            positions.add(y)
            positions.add(z)
            return positions.size / 3 - 1
        }
        fun triangle(a: Int, b: Int, c: Int) {
            indices.add(a)
            indices.add(b)
            indices.add(c)
        }
        // the corners of the squares, below and on top: [level][j][i] at x = i * cell, y = j * cell
        val corners = Array(2) { level -> Array(n + 1) { j -> IntArray(n + 1) { i -> point(i * cell, j * cell, level * thickness) } } }
        val eighth = segments / 8
        for (j in 0 until n) {
            for (i in 0 until n) {
                val x = (i + 0.5) * cell
                val y = (j + 0.5) * cell
                val rim = Array(2) { level ->
                    IntArray(segments) { k ->
                        val angle = k * 2.0 * PI / segments
                        point((x + cos(angle) * radius).toFloat(), (y + sin(angle) * radius).toFloat(), level * thickness)
                    }
                }
                // the corners of the square by the angle at which they lie: 45, 135, 225 and 315 degrees
                val around = arrayOf(intArrayOf(i + 1, j + 1), intArrayOf(i, j + 1), intArrayOf(i, j), intArrayOf(i + 1, j))
                for (level in 0..1) {
                    // counterclockwise seen from outside: from above on top, from below at the bottom
                    fun face(a: Int, b: Int, c: Int) = if (level == 1) triangle(a, b, c) else triangle(a, c, b)
                    fun rimAt(k: Int) = rim[level][(k + segments) % segments]
                    for (side in 0 until 4) {
                        // the side from the corner at (side * 90 - 45) degrees to the one at (side * 90 + 45): a fan from
                        // each of them to its half of the rim (where the rim can be seen from it), and one triangle between
                        val first = around[(side + 3) % 4].let { corners[level][it[1]][it[0]] }
                        val second = around[side].let { corners[level][it[1]][it[0]] }
                        val middle = side * 2 * eighth
                        for (k in middle - eighth until middle) face(first, rimAt(k + 1), rimAt(k))
                        face(first, second, rimAt(middle))
                        for (k in middle until middle + eighth) face(second, rimAt(k + 1), rimAt(k))
                    }
                }
                // the wall of the hole, facing the middle of the hole
                for (k in 0 until segments) {
                    val next = (k + 1) % segments
                    triangle(rim[0][k], rim[1][next], rim[0][next])
                    triangle(rim[0][k], rim[1][k], rim[1][next])
                }
            }
        }
        // the sides of the plate, facing out: the corners along its border, counterclockwise seen from above
        val border = ArrayList<IntArray>()
        for (i in 0 until n) border.add(intArrayOf(i, 0))
        for (j in 0 until n) border.add(intArrayOf(n, j))
        for (i in n downTo 1) border.add(intArrayOf(i, n))
        for (j in n downTo 1) border.add(intArrayOf(0, j))
        for (k in border.indices) {
            val from = border[k]
            val to = border[(k + 1) % border.size]
            val lowFrom = corners[0][from[1]][from[0]]
            val lowTo = corners[0][to[1]][to[0]]
            val highFrom = corners[1][from[1]][from[0]]
            val highTo = corners[1][to[1]][to[0]]
            triangle(lowFrom, lowTo, highTo)
            triangle(lowFrom, highTo, highFrom)
        }
        return Shape(positions.toFloatArray(), indices.toIntArray())
    }

    private fun blend(a: Double, b: Double, k: Double): Double {
        val h = (0.5 + 0.5 * (b - a) / k).coerceIn(0.0, 1.0)
        return b + (a - b) * h - k * h * (1 - h)
    }

    private fun ball(x: Double, y: Double, z: Double, cx: Double, cy: Double, cz: Double, rx: Double, ry: Double, rz: Double): Double {
        val px = (x - cx) / rx
        val py = (y - cy) / ry
        val pz = (z - cz) / rz
        return (sqrt(px * px + py * py + pz * pz) - 1.0) * min(rx, min(ry, rz))
    }

    /** A cone with round ends: from a (radius r1) to b (radius r2). Negative inside. */
    private fun cone(
        x: Double, y: Double, z: Double,
        ax: Double, ay: Double, az: Double, r1: Double,
        bx: Double, by: Double, bz: Double, r2: Double,
    ): Double {
        val bax = bx - ax
        val bay = by - ay
        val baz = bz - az
        val l2 = bax * bax + bay * bay + baz * baz
        val rr = r1 - r2
        val a2 = l2 - rr * rr
        val il2 = 1.0 / l2
        val pax = x - ax
        val pay = y - ay
        val paz = z - az
        val along = pax * bax + pay * bay + paz * baz
        val beyond = along - l2
        val qx = pax * l2 - bax * along
        val qy = pay * l2 - bay * along
        val qz = paz * l2 - baz * along
        val x2 = qx * qx + qy * qy + qz * qz
        val y2 = along * along * l2
        val z2 = beyond * beyond * l2
        val k = sign(rr) * rr * rr * x2
        if (sign(beyond) * a2 * z2 > k) return sqrt(x2 + z2) * il2 - r2
        if (sign(along) * a2 * y2 < k) return sqrt(x2 + y2) * il2 - r1
        return (sqrt(x2 * a2 * il2) + along * rr) * il2 - r1
    }

    /** Negative inside the figure. It looks towards -y and stands on the plane z = 0. */
    private fun fox(x: Double, y: Double, z: Double): Double {
        val ax = abs(x)
        var d = ball(x, y, z, 0.0, 2.0, 66.0, 25.0, 27.0, 23.0)
        // muzzle and nose
        d = blend(d, cone(x, y, z, 0.0, -14.0, 60.0, 14.5, 0.0, -40.0, 54.0, 9.0), 6.0)
        d = blend(d, ball(x, y, z, 0.0, -47.0, 55.5, 5.5, 5.5, 5.0), 3.0)
        // ears
        d = blend(d, cone(ax, y, z, 15.0, 8.0, 82.0, 11.5, 23.0, 10.0, 116.0, 1.2), 4.0)
        // the fur of the cheeks
        d = blend(d, cone(ax, y, z, 16.0, 2.0, 58.0, 13.0, 32.0, 7.0, 46.0, 5.0), 5.0)
        // neck and chest
        d = blend(d, cone(x, y, z, 0.0, 8.0, 50.0, 22.0, 0.0, 10.0, 6.0, 33.0), 8.0)
        d = blend(d, cone(x, y, z, 0.0, -8.0, 40.0, 14.0, 0.0, -22.0, 12.0, 10.0), 6.0)
        return d
    }

    private val foxMiddle = doubleArrayOf(0.0, 2.0, 48.0)

    private fun noise(i: Int): Double {
        var h = i * -0x61c88647
        h = h xor (h ushr 15)
        h *= 0x2c1b3c6d
        h = h xor (h ushr 12)
        return ((h ushr 8) and 0xFFFF) / 32767.5 - 1.0
    }

    /**
     * The head of a fox on its neck, about 70 mm wide and 117 mm tall, standing on z = 0 and
     * looking towards -y. With [faceted] it is cut like a gem from 20 * 4^[subdivisions]
     * triangles (3: 1280), with points at the ears and tufts of fur; without, it is the smooth
     * body with as many triangles as asked for.
     */
    fun fox(subdivisions: Int, faceted: Boolean): Shape {
        val sphere = sphere(subdivisions)
        val directions = sphere.positions
        val n = directions.size / 3
        fun nearest(x: Double, y: Double, z: Double): Int {
            val dx = x - foxMiddle[0]
            val dy = y - foxMiddle[1]
            val dz = z - foxMiddle[2]
            var best = 0
            var bestDot = -2.0
            for (i in 0 until n) {
                val dot = directions[i * 3] * dx + directions[i * 3 + 1] * dy + directions[i * 3 + 2] * dz
                if (dot > bestDot) {
                    bestDot = dot
                    best = i
                }
            }
            val length = sqrt(dx * dx + dy * dy + dz * dz)
            directions[best * 3] = (dx / length).toFloat()
            directions[best * 3 + 1] = (dy / length).toFloat()
            directions[best * 3 + 2] = (dz / length).toFloat()
            return best
        }
        val dents = HashMap<Int, Double>()
        if (faceted) {
            // a corner exactly at every tip, and one in the hollow of each eye
            for (side in doubleArrayOf(-1.0, 1.0)) {
                nearest(side * 23.0, 10.0, 116.0)
                nearest(side * 35.0, 8.0, 44.0)
                dents[nearest(side * 11.5, -19.0, 71.0)] = 3.5
            }
            nearest(0.0, -52.0, 55.5)
        }
        val positions = FloatArray(n * 3)
        for (i in 0 until n) {
            val dx = directions[i * 3].toDouble()
            val dy = directions[i * 3 + 1].toDouble()
            val dz = directions[i * 3 + 2].toDouble()
            fun inside(t: Double) = fox(foxMiddle[0] + dx * t, foxMiddle[1] + dy * t, foxMiddle[2] + dz * t) < 0.0
            // from far outside towards the middle, until the figure is met
            var outer = 90.0
            while (outer > 2.0 && !inside(outer - 1.5)) outer -= 1.5
            var inner = outer - 1.5
            repeat(24) {
                val middle = (inner + outer) / 2
                if (inside(middle)) inner = middle else outer = middle
            }
            var t = inner
            if (faceted) {
                val height = foxMiddle[2] + dz * t
                // the fur of the neck stands off more unevenly than the face
                t *= 1.0 + noise(i) * (if (height < 46.0) 0.075 else 0.018)
                dents[i]?.let { t -= it }
            }
            // the figure stands on the plate
            if (foxMiddle[2] + dz * t < 0.0) t = -foxMiddle[2] / dz
            positions[i * 3] = (foxMiddle[0] + dx * t).toFloat()
            positions[i * 3 + 1] = (foxMiddle[1] + dy * t).toFloat()
            positions[i * 3 + 2] = max(foxMiddle[2] + dz * t, 0.0).toFloat()
        }
        return Shape(positions, sphere.indices)
    }

    // --- tool paths ---------------------------------------------------------------------------------

    /** How far a line of the vase of [vasePaths] is from its axis: at an angle (radians), a part of its height (0..1), [inset] mm inside its outer wall. */
    private fun vaseOutline(angle: Double, part: Double, inset: Double, radius: Float): Double =
        (radius * (0.62 + 0.38 * sin(part * 2.6 + 0.5)) - inset) * (1.0 + 0.13 * cos(6 * angle + part * 2.4))

    /** How far the outer wall of the vase of [vasePaths] (with the same [height] and [radius]) is from its axis at an angle (radians) and a height (mm). */
    fun vaseRadius(angle: Double, z: Float, height: Float = 60f, radius: Float = 30f): Double =
        vaseOutline(angle, (z / height).toDouble(), 0.0, radius)

    /**
     * The tool paths of a twisted vase with six ribs around [x], [y]: per layer a skirt (first
     * layer only), an outer and an inner wall and a few lines of infill; the last layers are
     * closed with a top surface.
     */
    fun vasePaths(x: Float, y: Float, height: Float = 60f, layerHeight: Float = 0.2f, radius: Float = 30f): ToolpathData {
        val layers = (height / layerHeight).toInt()
        val positions = ArrayList<Float>()
        val roles = ArrayList<Byte>()
        val filaments = ArrayList<Byte>()
        val indices = ArrayList<Int>()
        val layerEnd = IntArray(layers)
        val layerZ = FloatArray(layers)
        fun point(px: Double, py: Double, z: Float, role: Int, filament: Int) {
            indices.add(positions.size / 3)
            positions.add(x + px.toFloat())
            positions.add(y + py.toFloat())
            positions.add(z)
            roles.add(role.toByte())
            filaments.add(filament.toByte())
        }
        fun end() = indices.add(ToolpathData.RESTART_INDEX)
        for (layer in 0 until layers) {
            val z = (layer + 1) * layerHeight
            val part = (z / height).toDouble()
            fun outline(angle: Double, inset: Double): Double = vaseOutline(angle, part, inset, radius)
            fun loop(inset: Double, role: Int, filament: Int) {
                for (step in 0..96) {
                    val angle = step * 2 * PI / 96
                    val r = outline(angle, inset)
                    point(r * cos(angle), r * sin(angle), z, role, filament)
                }
                end()
            }
            if (layer == 0) loop(-6.0, 12, 0)
            loop(0.0, 2, 0)
            loop(0.9, 1, 0)
            val top = layer >= layers - 4
            // lines across, turned by a right angle from layer to layer
            val spacing = if (top) 0.9 else 5.0
            val turned = layer % 2 == 1
            val role = if (top) 7 else 4
            val filament = if (top) 1 else 0
            fun line(across: Double, from: Double, to: Double) {
                if (to - from <= 2.0) return
                if (turned) {
                    point(from, across, z, role, filament)
                    point(to, across, z, role, filament)
                } else {
                    point(across, from, z, role, filament)
                    point(across, to, z, role, filament)
                }
                end()
            }
            var across = -radius * 1.2
            while (across < radius * 1.2) {
                // Where the line runs inside the inner wall, looked for in small steps. Between two ribs the
                // outline bends inwards, so a line across can leave it and come back: one line for each stretch.
                var from = Double.NaN
                var to = Double.NaN
                var along = -radius * 1.3
                while (along < radius * 1.3) {
                    val px = if (turned) along else across
                    val py = if (turned) across else along
                    if (sqrt(px * px + py * py) < outline(kotlin.math.atan2(py, px), 1.8)) {
                        if (from.isNaN()) from = along
                        to = along
                    } else if (!from.isNaN()) {
                        line(across, from, to)
                        from = Double.NaN
                    }
                    along += 0.5
                }
                if (!from.isNaN()) line(across, from, to)
                across += spacing
            }
            layerEnd[layer] = indices.size
            layerZ[layer] = z
        }
        return ToolpathData(
            positions.toFloatArray(), ByteArray(roles.size) { roles[it] }, ByteArray(filaments.size) { filaments[it] }, indices.toIntArray(), layerEnd, layerZ,
        )
    }

    // --- plates and what stands on them ------------------------------------------------------------

    private fun rectangle(x0: Double, y0: Double, x1: Double, y1: Double) =
        listOf(Point2(x0, y0), Point2(x1, y0), Point2(x1, y1), Point2(x0, y1))

    /** A plate with one nozzle from any corner to any other. */
    fun plate(x0: Double, y0: Double, x1: Double, y1: Double, height: Double = 250.0): Bed =
        Bed(Point2(x0, y0), Point2(x1, y1), height, rectangle(x0, y0, x1, y1), emptyList(), emptyList(), emptyList())

    /** A plate with one nozzle, as most printers have it (180: A1 mini, 256: X1/P1/A1). */
    fun squareBed(size: Double): Bed =
        Bed(Point2(0.0, 0.0), Point2(size, size), size, rectangle(0.0, 0.0, size, size), emptyList(), emptyList(), emptyList())

    /** The plate of the H2D: each nozzle misses a strip of 25 mm at the other side; the printer keeps a corner for itself. */
    val h2dBed = Bed(
        Point2(0.0, 0.0), Point2(350.0, 320.0), 325.0, rectangle(0.0, 0.0, 350.0, 320.0),
        listOf(rectangle(0.0, 0.0, 325.0, 320.0), rectangle(25.0, 0.0, 350.0, 320.0)), listOf(325.0, 320.0),
        rectangle(0.0, 0.0, 26.0, 18.0),
    )

    /** One copy of [shape] on the plate: where, and whether it fits. */
    class Copy(val matrix: FloatArray, val inside: Boolean = true, val plate: Int = 0)

    /** What the engine would say about these objects on this plate. */
    fun scene(bed: Bed, objects: List<Pair<Shape, List<Copy>>>, tower: WipeTower? = null): Pair<Scene, List<ObjectMesh>> {
        val meshes = ArrayList<ObjectMesh>()
        val sceneObjects = ArrayList<SceneObject>()
        for ((index, entry) in objects.withIndex()) {
            val (shape, copies) = entry
            meshes.add(ObjectMesh(100L + index, shape.mesh(index + 1)))
            val (ownLow, ownHigh) = shape.bounds()
            val instances = copies.mapIndexed { i, copy ->
                val (low, high) = shape.bounds(copy.matrix)
                SceneInstance(
                    i, copy.inside, copy.matrix,
                    Vec3(low[0].toDouble(), low[1].toDouble(), low[2].toDouble()), Vec3(high[0].toDouble(), high[1].toDouble(), high[2].toDouble()),
                    Vec3(copy.matrix[12].toDouble(), copy.matrix[13].toDouble(), copy.matrix[14].toDouble()), Vec3.ZERO, Vec3.ONE,
                    plate = copy.plate,
                )
            }
            sceneObjects.add(
                SceneObject(
                    index, "object $index", index + 1, listOf(index + 1), false,
                    Vec3((ownHigh[0] - ownLow[0]).toDouble(), (ownHigh[1] - ownLow[1]).toDouble(), (ownHigh[2] - ownLow[2]).toDouble()),
                    shape.triangleCount.toLong(), instances, emptyList(),
                ),
            )
        }
        val scene = Scene(
            bed, sceneObjects, sceneObjects.all { o -> o.instances.all { it.inside } }, sceneObjects.map { it.filament },
            sceneObjects.sumOf { it.triangles }, tower,
        )
        return scene to meshes
    }
}
