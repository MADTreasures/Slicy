package io.github.madtreasures.slicy.gl

import android.view.MotionEvent
import io.github.madtreasures.slicy.engine.Ray as PaintRay
import io.github.madtreasures.slicy.engine.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/** Keep the hit and its ring visible above the fingertip at any display density. */
internal const val PAINT_OFFSET_DP = 32f

/** How long a finger that has hardly moved waits for a second one before its stroke starts. */
internal const val PAINT_START_MS = 100L

/** The same view and projection as the plate renderer. The engine expects plate coordinates in mm. */
internal fun Camera.paintRay(x: Float, y: Float, width: Int, height: Int, density: Float): PaintRay {
    val ray = ray(x, y - PAINT_OFFSET_DP * density, width, height)
    fun FloatArray.vector() = Vec3(this[0].toDouble(), this[1].toDouble(), this[2].toDouble())
    return PaintRay(ray.origin.vector(), ray.direction.vector())
}

/**
 * A finger starts a stroke only when it moves or lifts. If a second finger arrives first, both
 * move the camera. After a camera gesture all fingers have to lift before another stroke begins.
 *
 * The fingers of a pinch seldom land at the same moment, and Android reports the slightest change
 * of the first one as a move before the second one arrives. So the samples of a new stroke wait
 * until its finger has moved farther than [slop], has been down for [PAINT_START_MS] or lifts;
 * then the stroke starts with all of them. A second finger that comes first drops them.
 */
internal class PaintGesture(
    private val density: Float,
    private val slop: Float,
    private val emit: (List<PaintRay>, Boolean, Boolean) -> Unit,
) {
    private var down: PaintRay? = null
    private var downX = 0f
    private var downY = 0f
    // the samples after [down] of a stroke that has not started yet
    private val waiting = ArrayList<PaintRay>()
    private var drawing = false
    private var pair: Fingers? = null

    fun cancel() {
        down = null
        waiting.clear()
        pair = null
        if (drawing) {
            drawing = false
            emit(emptyList(), false, true)
        }
    }

    /** Returns a new camera only for a two-finger move. */
    fun touch(event: MotionEvent, camera: Camera, width: Int, height: Int): Camera? {
        if (width <= 0 || height <= 0) {
            cancel()
            return null
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                down = camera.paintRay(event.x, event.y, width, height, density)
                downX = event.x
                downY = event.y
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancel()
                pair = fingers(event)
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // If there were three fingers, start afresh with the remaining pair.
                pair = fingers(event, skip = event.actionIndex)
            }

            MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2) {
                val previous = pair
                val current = fingers(event)
                pair = current
                if (previous != null && current != null && current.ids == previous.ids) {
                    return navigate(camera, previous, current, width, height)
                }
            } else {
                samples(event, camera, width, height, end = false)
            }

            MotionEvent.ACTION_UP -> {
                samples(event, camera, width, height, end = true)
                pair = null
            }

            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return null
    }

    /** Android can pack several earlier finger positions into one event. Preserve their order. */
    private fun samples(event: MotionEvent, camera: Camera, width: Int, height: Int, end: Boolean) {
        val first = down
        if (first == null && !drawing) return
        val rays = ArrayList<PaintRay>(waiting.size + event.historySize + 2)
        if (first != null) {
            rays.add(first)
            rays.addAll(waiting)
        }
        var far = hypot(event.x - downX, event.y - downY) > slop
        for (i in 0 until event.historySize) {
            val x = event.getHistoricalX(i)
            val y = event.getHistoricalY(i)
            far = far || hypot(x - downX, y - downY) > slop
            rays.add(camera.paintRay(x, y, width, height, density))
        }
        val last = camera.paintRay(event.x, event.y, width, height, density)
        // A stationary tap is one sample, even for a fill tool.
        if (!end || last != first || rays.size > 1) rays.add(last)
        if (first != null && !end && !far && event.eventTime - event.downTime < PAINT_START_MS) {
            // perhaps the first finger of a pinch: wait
            waiting.clear()
            waiting.addAll(rays.subList(1, rays.size))
            return
        }
        down = null
        waiting.clear()
        drawing = !end
        emit(rays, first != null, end)
    }

    private class Fingers(val ids: Pair<Int, Int>, val x: Float, val y: Float, val dx: Float, val dy: Float) {
        val span = hypot(dx, dy)
    }

    private fun fingers(event: MotionEvent, skip: Int = -1): Fingers? {
        if (event.pointerCount - (if (skip < 0) 0 else 1) < 2) return null
        val a = if (skip == 0) 1 else 0
        val b = if (skip == 0 || skip == 1) 2 else 1
        // Pointer indices are not stable. Keep the vector directed from lower id to higher id.
        val first = if (event.getPointerId(a) < event.getPointerId(b)) a else b
        val second = if (first == a) b else a
        val x = event.getX(first)
        val y = event.getY(first)
        val dx = event.getX(second) - x
        val dy = event.getY(second) - y
        return Fingers(event.getPointerId(first) to event.getPointerId(second), x + dx / 2, y + dy / 2, dx, dy)
    }

    private fun navigate(camera: Camera, old: Fingers, now: Fingers, width: Int, height: Int): Camera {
        val dx = now.x - old.x
        val dy = now.y - old.y
        // Nearly coincident fingers give unreliable scale and rotation.
        if (minOf(old.span, now.span) < 10f * density) return camera.pan(dx, dy, height)
        val twist = atan2(old.dx * now.dy - old.dy * now.dx, old.dx * now.dx + old.dy * now.dy)
        val yaw = -Math.toDegrees(twist.toDouble()).toFloat()
        // Vertical drags with fingers side by side tilt the view, also below the plate for
        // support painting. With fingers one above the other both axes pan.
        val tilt = abs(old.dx) > 1.5f * abs(old.dy) && abs(dy) > abs(dx) &&
            abs(dy) > abs(now.span - old.span) / 2f && abs(dy) > abs(twist) * old.span / 2f
        val pitch = if (tilt) (camera.pitch + dy * 180f / height).coerceIn(-Camera.MAX_PITCH, Camera.MAX_PITCH) else camera.pitch
        val zoomed = camera.orbit(yaw, 0f).copy(pitch = pitch).zoom(now.span / old.span)
        // Keep the point under the pinch at the same screen position on the target plane.
        val scale = camera.distance / zoomed.distance - 1f
        return zoomed.pan(
            dx + (width / 2f - old.x) * scale,
            (if (tilt) 0f else dy) + (height / 2f - old.y) * scale,
            height,
        )
    }
}
