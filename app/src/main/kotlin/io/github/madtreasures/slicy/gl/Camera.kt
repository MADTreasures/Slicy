package io.github.madtreasures.slicy.gl

import kotlin.math.abs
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
    private fun forward(): FloatArray = floatArrayOf(
        (sin(yawRad) * cos(pitchRad)).toFloat(),
        (cos(yawRad) * cos(pitchRad)).toFloat(),
        (-sin(pitchRad)).toFloat(),
    )

    private fun right(): FloatArray = floatArrayOf(cos(yawRad).toFloat(), (-sin(yawRad)).toFloat(), 0f)

    private fun up(): FloatArray = floatArrayOf(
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

    companion object {
        const val FOV_Y = 35f
        const val MIN_PITCH = 3f
        const val MAX_PITCH = 89f
        const val MIN_DISTANCE = 15f
        const val MAX_DISTANCE = 6000f
        private const val LIMIT = 2000f

        /** how much of the picture the plate takes up in a fitted view */
        private const val FILL = 0.94f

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
    }
}
