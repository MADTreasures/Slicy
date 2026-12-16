package io.github.madtreasures.slicy.gl

import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Finds the lines that show the shape of a body: the edges between its faces. A body of a few
 * thousand triangles keeps all its edges. Of a denser one with flat faces - a machined part, a
 * case, a gear - the creases are kept: the edges at which its faces meet at a clear angle, and
 * its rims. A body that is mostly round - a scan or a sculpture has millions of triangles smaller
 * than a pixel, and few creases - is reduced instead: its corners are gathered in the cells of a
 * grid, and one corner speaks for each cell. What comes out looks like a model made of few faces.
 *
 * A line is 12 numbers: both ends, and the third corner of the triangle on either side of it. The
 * corners let the shader tell on which side of the body a line lies; the last one is equal to the
 * first end where the body has no second triangle there (the rim of an open surface).
 *
 * Everything here is plain arithmetic on arrays, to be run away from the drawing thread.
 */
internal object MeshEdges {
    const val STRIDE = 12

    /** lines of the wireframe of one body */
    const val WIRE_LINES = 6000

    /** lines among which the outline of a selected object is looked for */
    const val OUTLINE_LINES = 160_000

    /** a body of at most this many triangles is drawn with all its edges */
    private const val FEW_TRIANGLES = 3000

    /** cells along the longest side of a dense round body in the wireframe */
    private const val WIRE_CELLS = 14

    /** faces of a dense body that meet at this angle (degrees) or more form a crease that the wireframe shows */
    private const val CREASE = 25f

    /** a dense body counts as round if more than this share of its surface (by area) is curved rather than flat */
    private const val ROUND = 0.5f

    private const val FINEST = (1 shl 21) - 1

    /**
     * Faces that meet at less than this angle (degrees) count as one flat face. Small enough for
     * the finest round bodies: the side of a cylinder made of a thousand strips keeps its edges.
     */
    private const val FLAT = 0.05f

    /**
     * The wireframe of a body: every edge at which two faces meet at an angle, and the rim of
     * open surfaces; of a dense body its creases, or the edges of a coarse copy if it is round.
     * At most [maxLines] lines.
     */
    fun wireframe(positions: FloatArray, indices: IntArray, maxLines: Int = WIRE_LINES): FloatArray {
        val body = weld(positions, indices) ?: return FloatArray(0)
        if (body.triangleCount <= min(FEW_TRIANGLES, maxLines * 2 / 3)) {
            val lines = lines(body.positions, body.triangles, body.triangleCount, 1f, maxLines)
            if (lines != null) return lines
        }
        // (a body whose creases are too few to show its shape is shown coarse as well)
        val creases = creases(body, maxLines)
        if (creases != null && creases.size >= MIN_CREASES * STRIDE) return creases
        return reduced(body, WIRE_CELLS.toFloat(), 1f, maxLines)
    }

    /** fewer creases than this do not show a body */
    private const val MIN_CREASES = 3

    /**
     * The edges among which the outline of a body is found, whatever side it is seen from: all
     * of them except those inside a flat face. A body with more edges than [maxLines] is reduced
     * as little as that limit asks for.
     */
    fun outline(positions: FloatArray, indices: IntArray, maxLines: Int = OUTLINE_LINES): FloatArray {
        val body = weld(positions, indices) ?: return FloatArray(0)
        if (body.triangleCount <= maxLines * 2 / 3) {
            val lines = lines(body.positions, body.triangles, body.triangleCount, FLAT, maxLines)
            if (lines != null) return lines
        }
        return reduced(body, 512f, FLAT, maxLines)
    }

    // --- the body with every corner stored once -------------------------------------------------

    private class Body(
        val positions: FloatArray,
        /** three corners per triangle; triangles without area are left out, and one stored twice is there once */
        val triangles: IntArray,
        val triangleCount: Int,
        val low: FloatArray,
        val extent: Float,
    ) {
        val vertexCount: Int get() = positions.size / 3
    }

    /**
     * Model files often store a corner once per triangle. Here corners at the same place become
     * one, and a triangle stored twice (the same corners in any order, facing either way) is kept
     * once: a surface stored twice would have four faces at every edge, and no angle there.
     */
    private fun weld(positions: FloatArray, indices: IntArray): Body? {
        val vertexCount = positions.size / 3
        if (vertexCount < 3 || indices.size < 3) return null
        val low = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
        val high = floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (i in 0 until vertexCount) {
            for (axis in 0 until 3) {
                val v = positions[i * 3 + axis]
                if (v < low[axis]) low[axis] = v
                if (v > high[axis]) high[axis] = v
            }
        }
        val extent = max(high[0] - low[0], max(high[1] - low[1], high[2] - low[2]))
        if (!(extent > 0f) || extent.isInfinite()) return null
        val groups = Groups(positions, low, FINEST / extent, FINEST)
        val welded = FloatArray(groups.count * 3)
        val seen = BooleanArray(groups.count)
        for (i in 0 until vertexCount) {
            val g = groups.of[i]
            if (seen[g]) continue
            seen[g] = true
            welded[g * 3] = positions[i * 3]
            welded[g * 3 + 1] = positions[i * 3 + 1]
            welded[g * 3 + 2] = positions[i * 3 + 2]
        }
        val triangles = IntArray(indices.size / 3 * 3)
        var count = 0
        var t = 0
        while (t + 2 < indices.size) {
            val ia = indices[t]
            val ib = indices[t + 1]
            val ic = indices[t + 2]
            t += 3
            if (ia !in 0 until vertexCount || ib !in 0 until vertexCount || ic !in 0 until vertexCount) continue
            val a = groups.of[ia]
            val b = groups.of[ib]
            val c = groups.of[ic]
            if (a == b || b == c || a == c) continue
            triangles[count * 3] = a
            triangles[count * 3 + 1] = b
            triangles[count * 3 + 2] = c
            count++
        }
        count = withoutTwins(triangles, count, groups.count)
        if (count == 0) return null
        return Body(welded, triangles, count, low, extent)
    }

    /** triangles that share their lowest corner are compared pair by pair up to so many, beyond that through a table */
    private const val FEW_TWINS = 16

    /**
     * Leaves out of the first [count] triangles of [triangles] each one that has the same corners
     * as one before it (in any order, facing either way), keeps the others in their order, and
     * says how many are left. Triangles with the same corners have the same lowest corner: the
     * other two corners of every triangle are put in a row by the lowest one, where they are
     * compared without going back to the triangles, which would be reading the memory at random.
     */
    private fun withoutTwins(triangles: IntArray, count: Int, corners: Int): Int {
        val start = IntArray(corners + 1)
        for (t in 0 until count) start[min(triangles[t * 3], min(triangles[t * 3 + 1], triangles[t * 3 + 2])) + 1]++
        var most = 0
        for (i in 0 until corners) {
            most = max(most, start[i + 1])
            start[i + 1] += start[i]
        }
        // the middle and the highest corner in one number (never 0: the middle one is above the lowest), by the lowest
        // corner, those of a corner in the order of their triangles
        val others = LongArray(count)
        for (t in 0 until count) {
            val a = triangles[t * 3]
            val b = triangles[t * 3 + 1]
            val c = triangles[t * 3 + 2]
            val lowest = min(a, min(b, c))
            val highest = max(a, max(b, c))
            others[start[lowest]++] = ((a + b + c - lowest - highest).toLong() shl 32) or highest.toLong()
        }
        // (start[i] is now where the triangles of corner i end) Which places of the row hold a triangle that came before.
        val table = if (most > FEW_TWINS) LongArray(capacityFor(most)) else null
        var twins: BooleanArray? = null
        var from = 0
        for (corner in 0 until corners) {
            val to = start[corner]
            if (to - from <= FEW_TWINS) {
                // as at almost every corner: each against those before it
                for (i in from + 1 until to) {
                    val key = others[i]
                    for (j in from until i) {
                        if (others[j] != key) continue
                        if (twins == null) twins = BooleanArray(count)
                        twins[i] = true
                        break
                    }
                }
            } else {
                // the middle of a fan, where thousands of triangles may meet: through a table
                val capacity = capacityFor(to - from)
                val keys = table!!
                keys.fill(0L, 0, capacity)
                val mask = capacity - 1
                for (i in from until to) {
                    val key = others[i]
                    var slot = (mix(key) and mask.toLong()).toInt()
                    while (true) {
                        val found = keys[slot]
                        if (found == 0L) {
                            keys[slot] = key
                            break
                        }
                        if (found == key) {
                            if (twins == null) twins = BooleanArray(count)
                            twins[i] = true
                            break
                        }
                        slot = (slot + 1) and mask
                    }
                }
            }
            from = to
        }
        if (twins == null) return count
        // The triangles in their order once more, each at its place in the row: those that came before stay.
        for (i in corners downTo 1) start[i] = start[i - 1]
        start[0] = 0
        var kept = 0
        for (t in 0 until count) {
            if (twins[start[min(triangles[t * 3], min(triangles[t * 3 + 1], triangles[t * 3 + 2]))]++]) continue
            if (kept != t) triangles.copyInto(triangles, kept * 3, t * 3, t * 3 + 3)
            kept++
        }
        return kept
    }

    /** a size of table (a power of two) that [n] keys fill at most half */
    private fun capacityFor(n: Int): Int {
        var capacity = 16
        while (capacity < n * 2) capacity = capacity shl 1
        return capacity
    }

    /** Sorts points into the cells of a grid: [of] says for every point which group it belongs to. */
    private class Groups(positions: FloatArray, low: FloatArray, cellsPerUnit: Float, last: Int) {
        val of: IntArray
        val count: Int

        init {
            val n = positions.size / 3
            of = IntArray(n)
            var capacity = 16
            while (capacity < n * 2) capacity = capacity shl 1
            val keys = LongArray(capacity)
            val values = IntArray(capacity)
            val mask = capacity - 1
            var groups = 0
            for (i in 0 until n) {
                val x = ((positions[i * 3] - low[0]) * cellsPerUnit).toInt().coerceIn(0, last).toLong()
                val y = ((positions[i * 3 + 1] - low[1]) * cellsPerUnit).toInt().coerceIn(0, last).toLong()
                val z = ((positions[i * 3 + 2] - low[2]) * cellsPerUnit).toInt().coerceIn(0, last).toLong()
                val key = ((x shl 42) or (y shl 21) or z) + 1
                var slot = (mix(key) and mask.toLong()).toInt()
                while (true) {
                    val found = keys[slot]
                    if (found == key) {
                        of[i] = values[slot]
                        break
                    }
                    if (found == 0L) {
                        keys[slot] = key
                        values[slot] = groups
                        of[i] = groups++
                        break
                    }
                    slot = (slot + 1) and mask
                }
            }
            count = groups
        }
    }

    private fun mix(key: Long): Long {
        var h = key * -0x61c8864680b583ebL
        h = h xor (h ushr 29)
        return h
    }

    // --- a dense body made coarse ---------------------------------------------------------------

    /**
     * Gathers the corners of the body in the cells of a grid and connects the cells as the
     * triangles connect the corners. The corner that stands for a cell is its sharpest one, so
     * that the corners and creases of the body stay where they are.
     */
    private fun reduced(body: Body, wantedCells: Float, minAngle: Float, maxLines: Int): FloatArray {
        // how flat the body is around each corner (1 = flat), and its surface
        val normals = FloatArray(body.vertexCount * 3)
        val weights = FloatArray(body.vertexCount)
        var surface = 0.0
        val p = body.positions
        for (t in 0 until body.triangleCount) {
            val a = body.triangles[t * 3]
            val b = body.triangles[t * 3 + 1]
            val c = body.triangles[t * 3 + 2]
            val ux = p[b * 3] - p[a * 3]
            val uy = p[b * 3 + 1] - p[a * 3 + 1]
            val uz = p[b * 3 + 2] - p[a * 3 + 2]
            val vx = p[c * 3] - p[a * 3]
            val vy = p[c * 3 + 1] - p[a * 3 + 1]
            val vz = p[c * 3 + 2] - p[a * 3 + 2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val length = sqrt(nx * nx + ny * ny + nz * nz)
            surface += length / 2.0
            normals[a * 3] += nx
            normals[a * 3 + 1] += ny
            normals[a * 3 + 2] += nz
            weights[a] += length
            normals[b * 3] += nx
            normals[b * 3 + 1] += ny
            normals[b * 3 + 2] += nz
            weights[b] += length
            normals[c * 3] += nx
            normals[c * 3 + 1] += ny
            normals[c * 3 + 2] += nz
            weights[c] += length
        }
        val flat = FloatArray(body.vertexCount)
        for (i in flat.indices) {
            val nx = normals[i * 3]
            val ny = normals[i * 3 + 1]
            val nz = normals[i * 3 + 2]
            flat[i] = if (weights[i] > 0f) sqrt(nx * nx + ny * ny + nz * nz) / weights[i] else 1f
        }

        // A surface cuts about one cell per square of the grid's spacing, and a cell brings about
        // two triangles with three edges, each shared by two: so many cells give the wanted number of lines.
        val cellsForLimit = body.extent / sqrt(surface / (maxLines / 4.0)).toFloat()
        var cells = min(wantedCells, cellsForLimit).coerceIn(2f, 1024f)
        var best: FloatArray? = null
        for (attempt in 0 until 12) {
            val groups = Groups(p, body.low, cells / body.extent, cells.toInt() + 1)
            if (groups.count > FINEST && cells > 2f) {
                // more cells than the table of triangles below can tell apart
                cells = max(2f, cells * 0.75f)
                continue
            }
            // the corner that speaks for a cell: the sharpest; among equally flat ones the one nearest to the middle of the cell's corners
            val sums = FloatArray(groups.count * 3)
            val members = IntArray(groups.count)
            for (i in 0 until body.vertexCount) {
                val g = groups.of[i]
                sums[g * 3] += p[i * 3]
                sums[g * 3 + 1] += p[i * 3 + 1]
                sums[g * 3 + 2] += p[i * 3 + 2]
                members[g]++
            }
            val speaker = IntArray(groups.count) { -1 }
            val score = FloatArray(groups.count) { Float.POSITIVE_INFINITY }
            val cell = body.extent / cells
            for (i in 0 until body.vertexCount) {
                val g = groups.of[i]
                val dx = p[i * 3] - sums[g * 3] / members[g]
                val dy = p[i * 3 + 1] - sums[g * 3 + 1] / members[g]
                val dz = p[i * 3 + 2] - sums[g * 3 + 2] / members[g]
                val s = flat[i] + 0.08f * sqrt(dx * dx + dy * dy + dz * dz) / cell
                if (s < score[g]) {
                    score[g] = s
                    speaker[g] = i
                }
            }
            val coarse = FloatArray(groups.count * 3)
            for (g in 0 until groups.count) {
                val i = speaker[g]
                coarse[g * 3] = p[i * 3]
                coarse[g * 3 + 1] = p[i * 3 + 1]
                coarse[g * 3 + 2] = p[i * 3 + 2]
            }
            // the triangles that still have three different corners, each once
            var capacity = 1 shl 12
            var keys = LongArray(capacity)
            var mask = capacity - 1
            var triangles = IntArray(1024 * 3)
            var count = 0
            for (t in 0 until body.triangleCount) {
                val a = groups.of[body.triangles[t * 3]]
                val b = groups.of[body.triangles[t * 3 + 1]]
                val c = groups.of[body.triangles[t * 3 + 2]]
                if (a == b || b == c || a == c) continue
                val lowest = min(a, min(b, c))
                val highest = max(a, max(b, c))
                val middle = a + b + c - lowest - highest
                val key = ((lowest.toLong() shl 42) or (middle.toLong() shl 21) or highest.toLong()) + 1
                var slot = (mix(key) and mask.toLong()).toInt()
                var known = false
                while (true) {
                    val found = keys[slot]
                    if (found == key) {
                        known = true
                        break
                    }
                    if (found == 0L) break
                    slot = (slot + 1) and mask
                }
                if (known) continue
                keys[slot] = key
                if (count * 3 + 3 > triangles.size) triangles = triangles.copyOf(triangles.size * 2)
                triangles[count * 3] = a
                triangles[count * 3 + 1] = b
                triangles[count * 3 + 2] = c
                count++
                if (count * 2 > capacity) {
                    // the table is half full: move to one of twice the size
                    capacity = capacity shl 1
                    mask = capacity - 1
                    val larger = LongArray(capacity)
                    for (old in keys) {
                        if (old == 0L) continue
                        var s = (mix(old) and mask.toLong()).toInt()
                        while (larger[s] != 0L) s = (s + 1) and mask
                        larger[s] = old
                    }
                    keys = larger
                }
            }
            val last = attempt == 11 || cells <= 2f
            val lines = lines(coarse, triangles, count, minAngle, maxLines, cut = last)
            if (lines != null) {
                best = lines
                break
            }
            cells = max(2f, cells * 0.75f)
        }
        return best ?: FloatArray(0)
    }

    // --- the creases of a dense body ------------------------------------------------------------

    /**
     * The sides of all triangles, sorted by the corner they start from: a side is a number
     * (triangle * 3 + side), and runs from corner `side` to the next one of its triangle. This
     * finds the triangles on both sides of every edge with four bytes per side, where a table of
     * all edges would need several times as much for a body of millions of triangles.
     *
     * Where many triangles meet (the tip of a cone, the middle of a fan: tens of thousands), the
     * sides that leave the corner are sorted by the corner they end at, and those that end at the
     * same corner by their number: the sides along an edge are found there by halving. The few
     * sides that leave any other corner stay in the order of their numbers and are looked through.
     */
    private class Sides(val body: Body) {
        val start = IntArray(body.vertexCount + 1)
        val leaving = IntArray(body.triangleCount * 3)

        init {
            val t = body.triangles
            val n = body.triangleCount * 3
            for (h in 0 until n) start[t[h] + 1]++
            for (i in 0 until body.vertexCount) start[i + 1] += start[i]
            val next = start.copyOf(body.vertexCount)
            // (by number: the sides are put in in the order of their numbers)
            for (h in 0 until n) leaving[next[t[h]]++] = h
            var most = 0
            for (i in 0 until body.vertexCount) most = max(most, start[i + 1] - start[i])
            if (most > FEW_SIDES) {
                val keys = LongArray(most)
                for (i in 0 until body.vertexCount) {
                    val from = start[i]
                    val to = start[i + 1]
                    if (to - from <= FEW_SIDES) continue
                    // the end corner, then the number of the side
                    for (k in from until to) keys[k - from] = (end(leaving[k]).toLong() shl 32) or leaving[k].toLong()
                    keys.sort(0, to - from)
                    for (k in from until to) leaving[k] = keys[k - from].toInt()
                }
            }
        }

        /** Whether the sides that leave [corner] are sorted by the corner they end at. */
        fun sorted(corner: Int): Boolean = start[corner + 1] - start[corner] > FEW_SIDES

        /**
         * Where in [leaving] to look for the sides from [corner] to [target]: at a corner with
         * sorted sides the first that ends at [target] or at a later corner, else the first side.
         */
        fun firstTowards(corner: Int, target: Int): Int {
            var low = start[corner]
            var high = start[corner + 1]
            if (high - low <= FEW_SIDES) return low
            while (low < high) {
                val middle = (low + high) ushr 1
                if (end(leaving[middle]) < target) low = middle + 1 else high = middle
            }
            return low
        }

        /** the corner at which a side ends */
        fun end(h: Int): Int {
            val side = h % 3
            return body.triangles[if (side == 2) h - 2 else h + 1]
        }

        /** the corner of a side's triangle that is not on it */
        fun third(h: Int): Int {
            val side = h % 3
            return body.triangles[if (side == 0) h + 2 else h - 1]
        }

        /**
         * Every edge once, until [each] answers false: its first side [h], the side of a second
         * triangle at it ([OPEN] if it has none, [MANY] if more than two triangles meet there),
         * and the angle (degrees) at which the faces meet (180 for those without exactly two).
         */
        inline fun forEachEdge(each: (h: Int, g: Int, angle: Float) -> Boolean) {
            val t = body.triangles
            sides@ for (h in 0 until body.triangleCount * 3) {
                val a = t[h]
                val b = end(h)
                // All sides along this edge, either way; the edge is taken up at the first of them. At a corner with
                // sorted sides they lie side by side, by number, and end where a side ends elsewhere.
                var count = 1
                var second = OPEN
                var k = firstTowards(a, b)
                var inOrder = sorted(a)
                while (k < start[a + 1]) {
                    val g = leaving[k++]
                    if (end(g) != b) {
                        if (inOrder) break
                        continue
                    }
                    if (g == h) continue
                    if (g < h) continue@sides
                    count++
                    second = g
                }
                k = firstTowards(b, a)
                inOrder = sorted(b)
                while (k < start[b + 1]) {
                    val g = leaving[k++]
                    if (end(g) != a) {
                        if (inOrder) break
                        continue
                    }
                    if (g < h) continue@sides
                    count++
                    second = g
                }
                val going = when (count) {
                    1 -> each(h, OPEN, 180f)
                    2 -> each(h, second, angle(body.positions, a, b, third(h), third(second)))
                    else -> each(h, MANY, 180f)
                }
                if (!going) return
            }
        }

        companion object {
            const val OPEN = -1
            const val MANY = -2

            /** the sides that leave a corner are looked through one by one up to so many, beyond that they are sorted */
            private const val FEW_SIDES = 16
        }
    }

    /**
     * The angle (degrees) at which the triangle a, b, c and the triangle on the other side of the
     * edge a-b with its third corner d meet: 0 where they lie in one plane.
     */
    private fun angle(p: FloatArray, a: Int, b: Int, c: Int, d: Int): Float {
        // with twice the digits: the angles that matter here are fractions of a degree
        val ux = p[b * 3].toDouble() - p[a * 3]
        val uy = p[b * 3 + 1].toDouble() - p[a * 3 + 1]
        val uz = p[b * 3 + 2].toDouble() - p[a * 3 + 2]
        var vx = p[c * 3].toDouble() - p[a * 3]
        var vy = p[c * 3 + 1].toDouble() - p[a * 3 + 1]
        var vz = p[c * 3 + 2].toDouble() - p[a * 3 + 2]
        val n1x = uy * vz - uz * vy
        val n1y = uz * vx - ux * vz
        val n1z = ux * vy - uy * vx
        vx = p[d * 3].toDouble() - p[a * 3]
        vy = p[d * 3 + 1].toDouble() - p[a * 3 + 1]
        vz = p[d * 3 + 2].toDouble() - p[a * 3 + 2]
        // the second triangle runs along the edge the other way
        val n2x = vy * uz - vz * uy
        val n2y = vz * ux - vx * uz
        val n2z = vx * uy - vy * ux
        val cx = n1y * n2z - n1z * n2y
        val cy = n1z * n2x - n1x * n2z
        val cz = n1x * n2y - n1y * n2x
        val sine = sqrt(cx * cx + cy * cy + cz * cz)
        val cosine = n1x * n2x + n1y * n2y + n1z * n2z
        return if (sine > 0.0 || cosine != 0.0) Math.toDegrees(atan2(sine, cosine)).toFloat() else 180f
    }

    /**
     * The creases of a dense body and its rims, the sharpest first if there are more than
     * [maxLines]; null if the body is round (see [ROUND]): its creases would not show it.
     */
    private fun creases(body: Body, maxLines: Int): FloatArray? {
        val sides = Sides(body)
        val t = body.triangles
        val p = body.positions
        fun area(triangle: Int): Double {
            val a = t[triangle * 3] * 3
            val b = t[triangle * 3 + 1] * 3
            val c = t[triangle * 3 + 2] * 3
            val ux = p[b] - p[a]
            val uy = p[b + 1] - p[a + 1]
            val uz = p[b + 2] - p[a + 2]
            val vx = p[c] - p[a]
            val vy = p[c + 1] - p[a + 1]
            val vz = p[c + 2] - p[a + 2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            return sqrt((nx * nx + ny * ny + nz * nz).toDouble())
        }
        var all = 0.0
        for (i in 0 until body.triangleCount) all += area(i)
        if (!(all > 0.0) || all.isInfinite()) return null
        // How much of the surface is curved: the triangles at an edge that bends a little, not as much as a crease.
        // A round body is known as soon as more than so much of it is found.
        val curved = BooleanArray(body.triangleCount)
        var round = 0.0
        val enough = ROUND * all
        // how many creases there are at every whole degree
        val sharper = IntArray(181)
        sides.forEachEdge { h, g, angle ->
            if (angle >= CREASE) {
                sharper[degree(angle)]++
            } else if (angle >= FLAT && g >= 0) {
                if (!curved[h / 3]) {
                    curved[h / 3] = true
                    round += area(h / 3)
                }
                if (!curved[g / 3]) {
                    curved[g / 3] = true
                    round += area(g / 3)
                }
            }
            round <= enough
        }
        if (round > enough) return null
        // The sharpest edges say most about the shape: all those down to a whole degree, and as many of that degree as fit.
        var least = 180
        var above = 0
        var count = sharper[180]
        while (least > CREASE.toInt() && count < maxLines) {
            least--
            above = count
            count += sharper[least]
        }
        val out = FloatArray(min(count, maxLines) * STRIDE)
        val room = out.size / STRIDE
        // more edges of that degree than fit: some of each part of the body, not all of the first parts
        val chosen = if (count > room) spread(body, sides, least, count - above, room - above) else null
        var sharp = 0
        var rest = above
        var next = 0
        sides.forEachEdge { h, g, angle ->
            // (by the same degree as above: the sharper ones are exactly those counted there)
            val whole = if (angle >= CREASE) degree(angle) else -1
            if (whole >= least) {
                val slot = when {
                    whole > least -> sharp++
                    chosen == null -> rest++
                    // (never more than fit, whatever the choice says)
                    next < chosen.size && chosen[next++] && rest < room -> rest++
                    else -> -1
                }
                if (slot >= 0) {
                    val at = slot * STRIDE
                    val a = t[h]
                    val d = if (g >= 0) sides.third(g) else a
                    p.copyInto(out, at, a * 3, a * 3 + 3)
                    p.copyInto(out, at + 3, sides.end(h) * 3, sides.end(h) * 3 + 3)
                    p.copyInto(out, at + 6, sides.third(h) * 3, sides.third(h) * 3 + 3)
                    p.copyInto(out, at + 9, d * 3, d * 3 + 3)
                }
            }
            sharp < above || rest < room
        }
        // (all of the sharper ones fit, ahead of the others: the lines lie one after the other)
        val written = (sharp + rest - above) * STRIDE
        return if (written == out.size) out else out.copyOf(written)
    }

    /**
     * The whole degree nearest to an angle: creases are counted by it. An angle meant to be whole
     * (a right angle, 45 degrees ...) lies in the middle of its degree, so that what turning a body
     * does to the last digits of its angles cannot put some of its edges into the degree below.
     */
    private fun degree(angle: Float): Int = (angle + 0.5f).toInt().coerceIn(0, 180)

    /**
     * Which of the [total] edges at [whole] degrees are kept, [wanted] of them, in the order in
     * which [Sides.forEachEdge] comes to them. Every kept line stands for about the same length of
     * edges: an edge at least that long is kept for sure (the long edges are what the shape is
     * made of), and of the shorter ones a line is kept for every so many millimetres of their
     * length along a row that runs through the body cell by cell (the middles of the edges in the
     * order of a Z curve, which takes up neighbouring places one after the other). So each part of
     * the body keeps lines for the same share of the length of its edges, a rim of tiny pieces as
     * well as a row of pins, and none of its long sides is lost.
     */
    private fun spread(body: Body, sides: Sides, whole: Int, total: Int, wanted: Int): BooleanArray {
        val p = body.positions
        // the place in the row and the number of the edge, in one number to sort
        val numberBits = max(1, 32 - Integer.numberOfLeadingZeros(total - 1))
        val cellBits = min(21, (63 - numberBits) / 3)
        val cells = (1 shl cellBits) - 1
        val scale = cells / body.extent
        val order = LongArray(total)
        val lengths = FloatArray(total)
        var all = 0.0
        var n = 0
        sides.forEachEdge { h, _, angle ->
            if (angle >= CREASE && degree(angle) == whole) {
                val a = body.triangles[h] * 3
                val b = sides.end(h) * 3
                var place = 0L
                var square = 0f
                for (axis in 0 until 3) {
                    val cell = (((p[a + axis] + p[b + axis]) / 2f - body.low[axis]) * scale).toInt().coerceIn(0, cells)
                    place = place or (spreadBits(cell.toLong()) shl axis)
                    val d = p[b + axis] - p[a + axis]
                    square += d * d
                }
                order[n] = (place shl numberBits) or n.toLong()
                lengths[n] = sqrt(square)
                all += lengths[n]
                n++
            }
            n < total
        }
        val kept = BooleanArray(total)
        // From the longest edge down: one as long as what each line stands for of the length that is left is kept.
        // (Lengths are not negative: their bits sort as they do.)
        val byLength = LongArray(n) { (lengths[it].toRawBits().toLong() shl 32) or it.toLong() }
        byLength.sort()
        var budget = wanted
        var left = all
        for (i in n - 1 downTo 0) {
            if (budget == 0) break
            val e = byLength[i].toInt()
            if (lengths[e] * budget.toDouble() < left) break
            kept[e] = true
            budget--
            left -= lengths[e]
        }
        if (budget == 0 || !(left > 0.0)) return kept
        // The others along the row: a line where the length walked passes the next multiple of what a line stands for.
        // (Each of them is shorter than that: it passes one at most.)
        order.sort(0, n)
        val mask = (1L shl numberBits) - 1
        var walked = 0.0
        var taken = 0
        for (k in 0 until n) {
            val e = (order[k] and mask).toInt()
            if (kept[e]) continue
            val before = floor(walked * budget / left + 0.5)
            walked += lengths[e]
            if (floor(walked * budget / left + 0.5) > before && taken < budget) {
                kept[e] = true
                taken++
            }
        }
        return kept
    }

    /** The 21 lowest bits of [v], each moved to every third place: put together with those of two more numbers, a place on the Z curve. */
    private fun spreadBits(v: Long): Long {
        var x = v and 0x1FFFFF
        x = (x or (x shl 32)) and 0x1F00000000FFFFL
        x = (x or (x shl 16)) and 0x1F0000FF0000FFL
        x = (x or (x shl 8)) and 0x100F00F00F00F00FL
        x = (x or (x shl 4)) and 0x10C30C30C30C30C3L
        x = (x or (x shl 2)) and 0x1249249249249249L
        return x
    }

    // --- from triangles to lines ----------------------------------------------------------------

    /**
     * The edges of the triangles at which the faces meet at [minAngle] degrees or more, and those
     * with a face on one side only. Null if there are more than [maxLines]; with [cut] the
     * sharpest are returned instead.
     */
    private fun lines(positions: FloatArray, triangles: IntArray, triangleCount: Int, minAngle: Float, maxLines: Int, cut: Boolean = false): FloatArray? {
        if (triangleCount == 0) return FloatArray(0)
        var capacity = 16
        while (capacity < triangleCount * 4) capacity = capacity shl 1
        val mask = capacity - 1
        val keys = LongArray(capacity)
        // for the first triangle at an edge: its third corner, and whether it runs along the edge from the lower to the higher corner
        val third = IntArray(capacity)
        val ascending = BooleanArray(capacity)
        // third corner of the second triangle, -1 while there is none, -2 if more than two triangles meet
        val other = IntArray(capacity)
        var edges = 0
        for (t in 0 until triangleCount) {
            for (side in 0 until 3) {
                val a = triangles[t * 3 + side]
                val b = triangles[t * 3 + (side + 1) % 3]
                val c = triangles[t * 3 + (side + 2) % 3]
                val key = (min(a, b).toLong() shl 32) or max(a, b).toLong()
                var slot = (mix(key) and mask.toLong()).toInt()
                while (true) {
                    val found = keys[slot]
                    if (found == key) {
                        other[slot] = if (other[slot] == -1) c else -2
                        break
                    }
                    if (found == 0L) {
                        keys[slot] = key
                        third[slot] = c
                        ascending[slot] = a < b
                        other[slot] = -1
                        edges++
                        break
                    }
                    slot = (slot + 1) and mask
                }
            }
        }

        val chosen = IntArray(edges)
        val angles = FloatArray(edges)
        var count = 0
        val p = positions
        for (slot in 0 until capacity) {
            if (keys[slot] == 0L) continue
            var angle = 180f
            val d = other[slot]
            if (d >= 0) {
                val key = keys[slot]
                val lower = (key ushr 32).toInt()
                val higher = key.toInt()
                val a = if (ascending[slot]) lower else higher
                val b = if (ascending[slot]) higher else lower
                val c = third[slot]
                // with twice the digits: the angles that matter here are fractions of a degree
                val ux = p[b * 3].toDouble() - p[a * 3]
                val uy = p[b * 3 + 1].toDouble() - p[a * 3 + 1]
                val uz = p[b * 3 + 2].toDouble() - p[a * 3 + 2]
                var vx = p[c * 3].toDouble() - p[a * 3]
                var vy = p[c * 3 + 1].toDouble() - p[a * 3 + 1]
                var vz = p[c * 3 + 2].toDouble() - p[a * 3 + 2]
                val n1x = uy * vz - uz * vy
                val n1y = uz * vx - ux * vz
                val n1z = ux * vy - uy * vx
                vx = p[d * 3].toDouble() - p[a * 3]
                vy = p[d * 3 + 1].toDouble() - p[a * 3 + 1]
                vz = p[d * 3 + 2].toDouble() - p[a * 3 + 2]
                // the second triangle runs along the edge the other way
                val n2x = vy * uz - vz * uy
                val n2y = vz * ux - vx * uz
                val n2z = vx * uy - vy * ux
                val cx = n1y * n2z - n1z * n2y
                val cy = n1z * n2x - n1x * n2z
                val cz = n1x * n2y - n1y * n2x
                val sine = sqrt(cx * cx + cy * cy + cz * cz)
                val cosine = n1x * n2x + n1y * n2y + n1z * n2z
                if (sine > 0.0 || cosine != 0.0) angle = Math.toDegrees(atan2(sine, cosine)).toFloat()
                if (angle < minAngle) continue
            }
            chosen[count] = slot
            angles[count] = angle
            count++
        }

        var limit = 0f
        if (count > maxLines) {
            if (!cut) return null
            // the sharpest edges say most about the shape
            val sorted = angles.copyOf(count)
            sorted.sort()
            limit = sorted[count - maxLines]
        }
        val out = FloatArray(min(count, maxLines) * STRIDE)
        var written = 0
        for (i in 0 until count) {
            if (written >= out.size) break
            if (angles[i] < limit) continue
            val slot = chosen[i]
            val key = keys[slot]
            val lower = (key ushr 32).toInt()
            val higher = key.toInt()
            val a = if (ascending[slot]) lower else higher
            val b = if (ascending[slot]) higher else lower
            val c = third[slot]
            val d = if (other[slot] >= 0) other[slot] else a
            p.copyInto(out, written, a * 3, a * 3 + 3)
            p.copyInto(out, written + 3, b * 3, b * 3 + 3)
            p.copyInto(out, written + 6, c * 3, c * 3 + 3)
            p.copyInto(out, written + 9, d * 3, d * 3 + 3)
            written += STRIDE
        }
        return if (written == out.size) out else out.copyOf(written)
    }
}
