package io.github.madtreasures.slicy.gl

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** 4x4 matrices in the layout that OpenGL expects (column after column). */
object Mat4 {
    fun identity(): FloatArray = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /** a * b: the result applies b first, then a. */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (column in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + row] * b[column * 4 + k]
                out[column * 4 + row] = sum
            }
        }
        return out
    }

    fun translation(x: Float, y: Float, z: Float): FloatArray = identity().also {
        it[12] = x
        it[13] = y
        it[14] = z
    }

    /** Scales first, then moves: maps the unit cube onto a box. */
    fun box(x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float): FloatArray =
        floatArrayOf(sx, 0f, 0f, 0f, 0f, sy, 0f, 0f, 0f, 0f, sz, 0f, x, y, z, 1f)

    fun perspective(fovYDegrees: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1f / tan(Math.toRadians(fovYDegrees.toDouble()) / 2).toFloat()
        val out = FloatArray(16)
        out[0] = f / aspect
        out[5] = f
        out[10] = (far + near) / (near - far)
        out[11] = -1f
        out[14] = 2f * far * near / (near - far)
        return out
    }

    fun lookAt(eye: FloatArray, target: FloatArray, up: FloatArray): FloatArray {
        val f = normalize(floatArrayOf(target[0] - eye[0], target[1] - eye[1], target[2] - eye[2]))
        val s = normalize(cross(f, up))
        val u = cross(s, f)
        return floatArrayOf(
            s[0], u[0], -f[0], 0f,
            s[1], u[1], -f[1], 0f,
            s[2], u[2], -f[2], 0f,
            -dot(s, eye), -dot(u, eye), dot(f, eye), 1f,
        )
    }

    /** Applies the matrix to a point and returns x, y, z, w. */
    fun transform(m: FloatArray, x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14],
        m[3] * x + m[7] * y + m[11] * z + m[15],
    )

    /** The matrix that undoes [m], or null if there is none (a body squeezed flat). */
    fun invert(m: FloatArray): FloatArray? {
        val a = m[0] * m[5] - m[1] * m[4]
        val b = m[0] * m[6] - m[2] * m[4]
        val c = m[0] * m[7] - m[3] * m[4]
        val d = m[1] * m[6] - m[2] * m[5]
        val e = m[1] * m[7] - m[3] * m[5]
        val f = m[2] * m[7] - m[3] * m[6]
        val g = m[8] * m[13] - m[9] * m[12]
        val h = m[8] * m[14] - m[10] * m[12]
        val i = m[8] * m[15] - m[11] * m[12]
        val j = m[9] * m[14] - m[10] * m[13]
        val k = m[9] * m[15] - m[11] * m[13]
        val l = m[10] * m[15] - m[11] * m[14]
        val determinant = a * l - b * k + c * j + d * i - e * h + f * g
        if (determinant == 0f || determinant.isNaN()) return null
        val s = 1f / determinant
        return floatArrayOf(
            (m[5] * l - m[6] * k + m[7] * j) * s,
            (-m[1] * l + m[2] * k - m[3] * j) * s,
            (m[13] * f - m[14] * e + m[15] * d) * s,
            (-m[9] * f + m[10] * e - m[11] * d) * s,
            (-m[4] * l + m[6] * i - m[7] * h) * s,
            (m[0] * l - m[2] * i + m[3] * h) * s,
            (-m[12] * f + m[14] * c - m[15] * b) * s,
            (m[8] * f - m[10] * c + m[11] * b) * s,
            (m[4] * k - m[5] * i + m[7] * g) * s,
            (-m[0] * k + m[1] * i - m[3] * g) * s,
            (m[12] * e - m[13] * c + m[15] * a) * s,
            (-m[8] * e + m[9] * c - m[11] * a) * s,
            (-m[4] * j + m[5] * h - m[6] * g) * s,
            (m[0] * j - m[1] * h + m[2] * g) * s,
            (-m[12] * d + m[13] * b - m[14] * a) * s,
            (m[8] * d - m[9] * b + m[10] * a) * s,
        )
    }

    /** Whether the matrix turns a body inside out (a mirrored copy). */
    fun mirrors(m: FloatArray): Boolean =
        m[0] * (m[5] * m[10] - m[6] * m[9]) - m[4] * (m[1] * m[10] - m[2] * m[9]) + m[8] * (m[1] * m[6] - m[2] * m[5]) < 0f

    fun cross(a: FloatArray, b: FloatArray): FloatArray =
        floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    fun dot(a: FloatArray, b: FloatArray): Float = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    fun normalize(v: FloatArray): FloatArray {
        val length = sqrt(dot(v, v))
        return if (length > 0f) floatArrayOf(v[0] / length, v[1] / length, v[2] / length) else floatArrayOf(0f, 0f, 1f)
    }
}

/** A line of sight: where it starts and where it goes (unit length). */
class Ray(val origin: FloatArray, val direction: FloatArray) {
    /**
     * Distance along the ray to the box, or null if the ray misses it.
     */
    fun hitBox(minX: Float, minY: Float, minZ: Float, maxX: Float, maxY: Float, maxZ: Float): Float? {
        var near = Float.NEGATIVE_INFINITY
        var far = Float.POSITIVE_INFINITY
        val lows = floatArrayOf(minX, minY, minZ)
        val highs = floatArrayOf(maxX, maxY, maxZ)
        for (axis in 0 until 3) {
            val d = direction[axis]
            if (d == 0f) {
                if (origin[axis] < lows[axis] || origin[axis] > highs[axis]) return null
            } else {
                var t1 = (lows[axis] - origin[axis]) / d
                var t2 = (highs[axis] - origin[axis]) / d
                if (t1 > t2) {
                    val swap = t1
                    t1 = t2
                    t2 = swap
                }
                near = max(near, t1)
                far = min(far, t2)
                if (near > far) return null
            }
        }
        if (far < 0f) return null
        return max(near, 0f)
    }

    /** Where the ray meets the horizontal plane at height [z]: x and y, or null if it never does. */
    fun hitPlane(z: Float): FloatArray? {
        val d = direction[2]
        if (d == 0f) return null
        val t = (z - origin[2]) / d
        if (t <= 0f) return null
        return floatArrayOf(origin[0] + direction[0] * t, origin[1] + direction[1] * t)
    }

    fun at(distance: Float): FloatArray =
        floatArrayOf(origin[0] + direction[0] * distance, origin[1] + direction[1] * distance, origin[2] + direction[2] * distance)
}

/**
 * The viewer's position: it circles around a point above the plate. The plate lies in the x/y
 * plane with x to the right, y to the back and z up.
 *
 * @param yaw degrees; 0 looks from the front of the printer to the back
 * @param pitch degrees above the plate
 */
data class Camera(
    val targetX: Float,
    val targetY: Float,
    val targetZ: Float,
    val distance: Float,
    val yaw: Float,
    val pitch: Float,
) {
    private val yawRad: Double get() = Math.toRadians(yaw.toDouble())
    private val pitchRad: Double get() = Math.toRadians(pitch.toDouble())

    /** from the viewer towards the target */
    internal fun forward(): FloatArray = floatArrayOf(
        (sin(yawRad) * cos(pitchRad)).toFloat(),
        (cos(yawRad) * cos(pitchRad)).toFloat(),
        (-sin(pitchRad)).toFloat(),
    )

    internal fun right(): FloatArray = floatArrayOf(cos(yawRad).toFloat(), (-sin(yawRad)).toFloat(), 0f)

    internal fun up(): FloatArray = floatArrayOf(
        (sin(yawRad) * sin(pitchRad)).toFloat(),
        (cos(yawRad) * sin(pitchRad)).toFloat(),
        cos(pitchRad).toFloat(),
    )

    fun eye(): FloatArray {
        val f = forward()
        return floatArrayOf(targetX - f[0] * distance, targetY - f[1] * distance, targetZ - f[2] * distance)
    }

    fun view(): FloatArray = Mat4.lookAt(eye(), floatArrayOf(targetX, targetY, targetZ), floatArrayOf(0f, 0f, 1f))

    fun projection(aspect: Float): FloatArray =
        Mat4.perspective(FOV_Y, aspect.coerceAtLeast(0.01f), max(distance * 0.05f, 1f), distance * 4f + 1500f)

    /** The line of sight through a point of the view, given in pixels from its top left corner. */
    fun ray(x: Float, y: Float, width: Int, height: Int): Ray {
        val w = max(width, 1).toFloat()
        val h = max(height, 1).toFloat()
        val tanHalf = tan(Math.toRadians(FOV_Y.toDouble()) / 2).toFloat()
        val nx = (2f * x / w - 1f) * tanHalf * (w / h)
        val ny = (1f - 2f * y / h) * tanHalf
        val f = forward()
        val r = right()
        val u = up()
        val direction = Mat4.normalize(
            floatArrayOf(f[0] + r[0] * nx + u[0] * ny, f[1] + r[1] * nx + u[1] * ny, f[2] + r[2] * nx + u[2] * ny),
        )
        return Ray(eye(), direction)
    }

    /** Turns around the target; the arguments are degrees. */
    fun orbit(deltaYaw: Float, deltaPitch: Float): Camera {
        var newYaw = (yaw + deltaYaw) % 360f
        if (newYaw < 0f) newYaw += 360f
        return copy(yaw = newYaw, pitch = (pitch + deltaPitch).coerceIn(MIN_PITCH, MAX_PITCH))
    }

    /** Shifts the picture by a distance in pixels. */
    fun pan(dx: Float, dy: Float, viewHeight: Int): Camera {
        val unitsPerPixel = 2f * distance * tan(Math.toRadians(FOV_Y.toDouble()) / 2).toFloat() / max(viewHeight, 1)
        val r = right()
        val u = up()
        val mx = -dx * unitsPerPixel
        val my = dy * unitsPerPixel
        return copy(
            targetX = (targetX + r[0] * mx + u[0] * my).coerceIn(-LIMIT, LIMIT),
            targetY = (targetY + r[1] * mx + u[1] * my).coerceIn(-LIMIT, LIMIT),
            targetZ = (targetZ + r[2] * mx + u[2] * my).coerceIn(-LIMIT, LIMIT),
        )
    }

    /** [factor] > 1 comes closer. */
    fun zoom(factor: Float): Camera =
        if (factor > 0f && !factor.isNaN()) copy(distance = (distance / factor).coerceIn(MIN_DISTANCE, MAX_DISTANCE)) else this

    /**
     * The same picture, from a viewer who turns and comes closer around the point of the line of
     * sight that is nearest to (x, y, z) (mm). A view made by [frame] looks at a point in front
     * of the job; turned around that point, the job would swing aside.
     */
    fun pivotAt(x: Float, y: Float, z: Float): Camera {
        val eye = eye()
        val f = forward()
        val along = (x - eye[0]) * f[0] + (y - eye[1]) * f[1] + (z - eye[2]) * f[2]
        if (!(along in MIN_DISTANCE..MAX_DISTANCE)) return this
        val target = floatArrayOf(eye[0] + f[0] * along, eye[1] + f[1] * along, eye[2] + f[2] * along)
        if (target.any { abs(it) > LIMIT }) return this
        return copy(targetX = target[0], targetY = target[1], targetZ = target[2], distance = along)
    }

    companion object {
        const val FOV_Y = 35f
        const val MIN_PITCH = 3f
        const val MAX_PITCH = 89f
        const val MIN_DISTANCE = 15f
        const val MAX_DISTANCE = 6000f
        private const val LIMIT = 2000f

        /** how much of the picture the plate takes up in a fitted view */
        private const val FILL = 0.94f

        /** the view of a print job: from the front left, the plate seen from a little above */
        const val JOB_YAW = 40f
        const val JOB_SLOPE = 17f

        /** A view that shows a whole plate of the given size (mm) in a view of the given shape. */
        fun fit(minX: Float, minY: Float, maxX: Float, maxY: Float, aspect: Float): Camera {
            val start = Camera((minX + maxX) / 2f, (minY + maxY) / 2f, 0f, 1f, 20f, 38f)
            val forward = start.forward()
            val right = start.right()
            val up = start.up()
            val tanVertical = tan(Math.toRadians(FOV_Y.toDouble()) / 2).toFloat() * FILL
            val tanHorizontal = tanVertical * aspect.coerceAtLeast(0.01f)
            // far enough that each corner of the plate is inside the picture
            var distance = MIN_DISTANCE
            for (x in floatArrayOf(minX, maxX)) {
                for (y in floatArrayOf(minY, maxY)) {
                    val corner = floatArrayOf(x - start.targetX, y - start.targetY, 0f)
                    val depth = Mat4.dot(corner, forward)
                    distance = max(distance, abs(Mat4.dot(corner, right)) / tanHorizontal - depth)
                    distance = max(distance, abs(Mat4.dot(corner, up)) / tanVertical - depth)
                }
            }
            return start.copy(distance = distance.coerceIn(MIN_DISTANCE, MAX_DISTANCE))
        }

        /**
         * A view that shows a box (mm) completely and in the middle of the picture, whatever the
         * shape of the view: what a print job is looked at with. The plate under the box is seen
         * from [slope] degrees above it however tall the box is: a tall figure is looked at from its
         * side, a flat one from further above.
         *
         * @param fill the part of the picture that the box may take up (0..1)
         */
        fun frame(min: FloatArray, max: FloatArray, aspect: Float, fill: Float = 0.8f, yaw: Float = JOB_YAW, slope: Float = JOB_SLOPE): Camera {
            // a box of numbers that are none is taken for a point: the view must not get lost
            val low = FloatArray(3) { if (min[it].isFinite() && max[it].isFinite()) min(min[it], max[it]).coerceIn(-LIMIT, LIMIT) else 0f }
            val high = FloatArray(3) { if (min[it].isFinite() && max[it].isFinite()) max(min[it], max[it]).coerceIn(-LIMIT, LIMIT) else 0f }
            val size = max(high[0] - low[0], max(high[1] - low[1], high[2] - low[2]))
            val ground = slope.coerceIn(MIN_PITCH, MAX_PITCH)
            val middle = (low[2] + high[2]) / 2f
            var camera = Camera((low[0] + high[0]) / 2f, (low[1] + high[1]) / 2f, middle, 1f, yaw, ground)
            val tanVertical = tan(Math.toRadians(FOV_Y.toDouble()) / 2).toFloat() * (if (fill.isFinite()) fill.coerceIn(0.05f, 1f) else 0.8f)
            val tanHorizontal = tanVertical * (if (aspect.isFinite()) aspect.coerceAtLeast(0.01f) else 1f)
            val corner = FloatArray(3)
            // Seen at an angle, the near side of the box is larger than the far one: the middle of the
            // box is not the middle of its picture, and how far away the viewer has to be depends on
            // the angle. A few rounds bring all of it together.
            for (round in 0..FRAME_ROUNDS) {
                var forward = camera.forward()
                var right = camera.right()
                var up = camera.up()
                var distance = MIN_DISTANCE
                for (i in 0 until 8) {
                    corner[0] = (if (i and 1 == 0) low[0] else high[0]) - camera.targetX
                    corner[1] = (if (i and 2 == 0) low[1] else high[1]) - camera.targetY
                    corner[2] = (if (i and 4 == 0) low[2] else high[2]) - camera.targetZ
                    val depth = Mat4.dot(corner, forward)
                    distance = max(distance, abs(Mat4.dot(corner, right)) / tanHorizontal - depth)
                    distance = max(distance, abs(Mat4.dot(corner, up)) / tanVertical - depth)
                }
                camera = camera.copy(distance = distance.coerceIn(MIN_DISTANCE, MAX_DISTANCE))
                if (round == FRAME_ROUNDS) break
                // the viewer looks at the middle of the box: the higher that lies above the plate, the less he looks down
                val above = ((middle - low[2]) / camera.distance * cos(Math.toRadians(ground.toDouble()))).coerceIn(0.0, 1.0)
                camera = camera.copy(pitch = (ground - Math.toDegrees(asin(above)).toFloat()).coerceIn(MIN_PITCH, MAX_PITCH))
                forward = camera.forward()
                right = camera.right()
                up = camera.up()
                var left = Float.POSITIVE_INFINITY
                var rightmost = Float.NEGATIVE_INFINITY
                var bottom = Float.POSITIVE_INFINITY
                var top = Float.NEGATIVE_INFINITY
                for (i in 0 until 8) {
                    corner[0] = (if (i and 1 == 0) low[0] else high[0]) - camera.targetX
                    corner[1] = (if (i and 2 == 0) low[1] else high[1]) - camera.targetY
                    corner[2] = (if (i and 4 == 0) low[2] else high[2]) - camera.targetZ
                    val z = (camera.distance + Mat4.dot(corner, forward)).coerceAtLeast(0.001f)
                    val x = Mat4.dot(corner, right) / z
                    val y = Mat4.dot(corner, up) / z
                    left = min(left, x)
                    rightmost = max(rightmost, x)
                    bottom = min(bottom, y)
                    top = max(top, y)
                }
                val shiftX = (left + rightmost) / 2f * camera.distance
                val shiftY = (bottom + top) / 2f * camera.distance
                var x = camera.targetX + right[0] * shiftX + up[0] * shiftY
                var y = camera.targetY + right[1] * shiftX + up[1] * shiftY
                val z = camera.targetZ + right[2] * shiftX + up[2] * shiftY
                // every point on the line of sight gives the same picture: the one at half the height of the box is taken
                val along = (middle - z) / forward[2]
                x += forward[0] * along
                y += forward[1] * along
                // (it lies in the box or close to it; the limits only keep numbers out of every range from the view)
                camera = camera.copy(
                    targetX = x.coerceIn(low[0] - size, high[0] + size), targetY = y.coerceIn(low[1] - size, high[1] + size), targetZ = middle,
                )
            }
            return camera
        }

        private const val FRAME_ROUNDS = 6
    }
}
