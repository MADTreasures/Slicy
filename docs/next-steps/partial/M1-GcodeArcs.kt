package io.github.madtreasures.slicy.engine

import java.io.File
import java.io.IOException
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Counts the points that Bambu Studio's G-code processor draws the arcs of a G-code file with
 * (GCodeProcessor::process_G2_G3): a G2/G3 move with I or J becomes one point every 2 acos(1 - 0.0125 mm / r) radians,
 * some 110 - 150 for a full circle of 30 - 60 mm radius. Every point stays with its move and becomes a vertex of the
 * tool paths, so arcs cost far more memory than their bytes in the file. Follows the position as the processor does:
 * G0 - G3, G28, G92, absolute (G90) and relative (G91) moves, mm (G21) and inches (G20).
 */
internal object GcodeArcs {
    private const val TOLERANCE = 0.0125
    private const val INCH = 25.4
    private const val MAX_LINE = 1024

    /** The arc points of [file]; 0 for a file without arcs or one that cannot be read. */
    fun points(file: File): Long {
        val scan = Scan()
        try {
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    scan.feed(buffer, n)
                }
            }
        } catch (_: IOException) {
            // loadGcode() reports what is wrong with the file
        }
        scan.endOfFile()
        return scan.points
    }

    private class Scan {
        var points = 0L

        // position in the units and origin of the file, which is all that the shape of an arc depends on
        private var x = 0.0
        private var y = 0.0
        private var relative = false
        private var scale = 1.0

        private val line = ByteArray(MAX_LINE)
        private var length = 0

        // 0: start of a line, 1: in a G command (collected into line), 2: in anything else up to the end of the line
        private var mode = 0

        fun feed(buffer: ByteArray, n: Int) {
            var i = 0
            while (i < n) {
                val b = buffer[i].toInt()
                when (mode) {
                    0 -> when (b) {
                        ' '.code, '\t'.code, '\r'.code, '\n'.code -> {}
                        'G'.code, 'g'.code -> {
                            mode = 1
                            length = 0
                        }
                        else -> mode = 2
                    }
                    1 -> when (b) {
                        '\n'.code -> {
                            command()
                            mode = 0
                        }
                        ';'.code -> {
                            command()
                            mode = 2
                        }
                        else -> if (length < MAX_LINE) line[length++] = b.toByte()
                    }
                    else -> {
                        // the rest of a line that is not a G command (most comments and settings are long)
                        while (i < n && buffer[i] != '\n'.code.toByte()) i++
                        if (i < n) mode = 0
                    }
                }
                i++
            }
        }

        fun endOfFile() {
            if (mode == 1) command()
            mode = 0
        }

        private var at = 0

        /** The number at [at] (sign, digits, point), NaN if there is none. */
        private fun number(): Double {
            var negative = false
            if (at < length && (line[at] == '-'.code.toByte() || line[at] == '+'.code.toByte())) {
                negative = line[at] == '-'.code.toByte()
                at++
            }
            var value = 0.0
            var digits = 0
            while (at < length && line[at] in '0'.code.toByte()..'9'.code.toByte()) {
                value = value * 10 + (line[at] - '0'.code.toByte())
                at++
                digits++
            }
            if (at < length && line[at] == '.'.code.toByte()) {
                at++
                var factor = 0.1
                while (at < length && line[at] in '0'.code.toByte()..'9'.code.toByte()) {
                    value += (line[at] - '0'.code.toByte()) * factor
                    factor *= 0.1
                    at++
                    digits++
                }
            }
            if (digits == 0) return Double.NaN
            return if (negative) -value else value
        }

        private fun isSpace(b: Byte) = b == ' '.code.toByte() || b == '\t'.code.toByte() || b == '\r'.code.toByte()

        /** A G command without its comment: the number after the G, then words such as X12.5. */
        private fun command() {
            at = 0
            var code = 0
            var digits = 0
            while (at < length && line[at] in '0'.code.toByte()..'9'.code.toByte()) {
                code = code * 10 + (line[at] - '0'.code.toByte())
                at++
                digits++
            }
            // "G1X5" or "G29.1" are other commands for the processor
            if (digits == 0 || digits > 2 || (at < length && !isSpace(line[at]))) return
            when (code) {
                0, 1, 2, 3, 28, 92 -> {}
                20 -> scale = INCH
                21 -> scale = 1.0
                90 -> relative = false
                91 -> relative = true
                else -> return
            }
            if (code in 20..21 || code in 90..91) return
            var wx = Double.NaN
            var wy = Double.NaN
            var wi = Double.NaN
            var wj = Double.NaN
            var hasX = false
            var hasY = false
            var hasAxis = false
            while (at < length) {
                while (at < length && isSpace(line[at])) at++
                if (at >= length) break
                val letter = line[at].toInt().toChar().uppercaseChar()
                at++
                val value = number() * scale
                when (letter) {
                    'X' -> {
                        wx = value
                        hasX = true
                    }
                    'Y' -> {
                        wy = value
                        hasY = true
                    }
                    'I' -> wi = value
                    'J' -> wj = value
                }
                if (letter in "XYZE") hasAxis = true
                // skips what is left of the word
                while (at < length && !isSpace(line[at])) at++
            }
            when (code) {
                // homes the given axes, all of them without any
                28 -> {
                    if (hasX || !hasAxis) x = 0.0
                    if (hasY || !hasAxis) y = 0.0
                }
                // the current position gets the given coordinates, all of them 0 without any
                92 -> {
                    if (!hasAxis) {
                        x = 0.0
                        y = 0.0
                    }
                    if (!wx.isNaN()) x = wx
                    if (!wy.isNaN()) y = wy
                }
                else -> {
                    val startX = x
                    val startY = y
                    val endX = if (wx.isNaN()) startX else if (relative) startX + wx else wx
                    val endY = if (wy.isNaN()) startY else if (relative) startY + wy else wy
                    x = endX
                    y = endY
                    // without I and J the processor ignores the arc
                    if ((code == 2 || code == 3) && !(wi.isNaN() && wj.isNaN())) {
                        val cx = startX + if (wi.isNaN()) 0.0 else wi
                        val cy = startY + if (wj.isNaN()) 0.0 else wj
                        points += arcPoints(startX, startY, endX, endY, cx, cy, ccw = code == 3)
                    }
                }
            }
        }
    }

    /** GCodeProcessor's arc_interpolation(): the points between the ends of an arc around (cx, cy). */
    fun arcPoints(startX: Double, startY: Double, endX: Double, endY: Double, cx: Double, cy: Double, ccw: Boolean): Long {
        val radius = hypot(cx - startX, cy - startY)
        if (radius <= TOLERANCE || radius.isNaN()) return 0
        val d1x = cx - startX
        val d1y = cy - startY
        val d2x = cx - endX
        val d2y = cy - endY
        val radian = if (hypot(d1x - d2x, d1y - d2y) < 1e-6) {
            // the same start and end: a full circle
            2 * Math.PI
        } else {
            val angle = atan2(d1x * d2y - d1y * d2x, d1x * d2x + d1y * d2y)
            if (ccw) (if (angle < 0) 2 * Math.PI + angle else angle) else (if (angle < 0) -angle else 2 * Math.PI - angle)
        }
        val step = 2 * acos((radius - TOLERANCE) / radius)
        return floor(radian / step).toLong().coerceAtLeast(0)
    }
}
