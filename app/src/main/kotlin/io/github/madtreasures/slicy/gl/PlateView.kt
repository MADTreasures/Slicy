package io.github.madtreasures.slicy.gl

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ViewConfiguration
import io.github.madtreasures.slicy.engine.Bed
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.abs
import kotlin.math.hypot

/** Remembers the viewer's position while the view itself comes and goes. */
class CameraMemory {
    var camera: Camera? = null
    var bed: Bed? = null
}

/**
 * The 3D view of the plate. One finger turns the view (or moves the selected object when the
 * finger starts on it), two fingers shift and zoom, a tap selects.
 */
@SuppressLint("ViewConstructor")
class PlateView(context: Context, private val memory: CameraMemory) : GLSurfaceView(context) {
    private val renderer = PlateRenderer()
    private var input = RenderInput()
    private var camera: Camera = memory.camera ?: Camera.fit(0f, 0f, 350f, 320f, 1f)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    /** A tap on a copy of an object (or -1, 0 for a tap beside all objects). */
    var onSelect: ((objectIndex: Int, instanceIndex: Int) -> Unit)? = null

    /** The selected copy was dragged by (dx, dy) mm. */
    var onMove: ((objectIndex: Int, instanceIndex: Int, dx: Double, dy: Double) -> Unit)? = null

    /** The device cannot draw the view. Called on the main thread. */
    var onFailure: ((String) -> Unit)? = null

    private enum class Gesture { NONE, PENDING, ORBIT, MOVE, TWO_FINGERS, IGNORE }

    private var gesture = Gesture.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var downTime = 0L
    private var grabbedObject = -1
    private var grabbedInstance = 0
    private var grabHeight = 0f
    private var grabStart: FloatArray? = null
    private var pendingDrag: DragOffset? = null
    private val clearDrag = Runnable {
        renderer.drag = null
        requestRender()
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(ConfigChooser())
        preserveEGLContextOnPause = true
        renderer.camera = camera
        renderer.onFailure = { message -> post { onFailure?.invoke(message) } }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setInput(newInput: RenderInput) {
        val sceneChanged = newInput.scene !== input.scene
        input = newInput
        renderer.input = newInput
        if (sceneChanged) {
            // the engine has confirmed (or refused) the move: its scene shows the truth
            removeCallbacks(clearDrag)
            renderer.drag = null
        }
        val bed = newInput.scene.bed
        if (memory.bed != bed) {
            memory.bed = bed
            if (width > 0 && height > 0) resetView()
        }
        requestRender()
    }

    /** Shows the whole plate again. */
    fun resetView() {
        val bed = input.scene.bed
        val aspect = if (height > 0) width.toFloat() / height.toFloat() else 1f
        setCamera(Camera.fit(bed.min.x.toFloat(), bed.min.y.toFloat(), bed.max.x.toFloat(), bed.max.y.toFloat(), aspect))
    }

    private fun setCamera(value: Camera) {
        camera = value
        memory.camera = value
        renderer.camera = value
        requestRender()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && memory.camera == null) {
            memory.bed = input.scene.bed
            resetView()
        }
    }

    private class Hit(val objectIndex: Int, val instanceIndex: Int, val distance: Float)

    /** The copy of an object whose bounding box the line of sight meets first. */
    private fun pick(x: Float, y: Float): Pair<Hit, Ray>? {
        if (input.preview || width <= 0 || height <= 0) return null
        val ray = camera.ray(x, y, width, height)
        var best: Hit? = null
        for ((index, obj) in input.scene.objects.withIndex()) {
            for (instance in obj.instances) {
                val distance = ray.hitBox(
                    instance.min.x.toFloat(), instance.min.y.toFloat(), instance.min.z.toFloat(),
                    instance.max.x.toFloat(), instance.max.y.toFloat(), instance.max.z.toFloat(),
                ) ?: continue
                if (best == null || distance < best.distance) best = Hit(index, instance.index, distance)
            }
        }
        return best?.let { Pair(it, ray) }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                gesture = Gesture.PENDING
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                downTime = event.eventTime
                grabbedObject = -1
                grabStart = null
                // a finger that starts on the selected object may move it
                val picked = pick(event.x, event.y)
                if (picked != null && picked.first.objectIndex == input.selectedObject) {
                    val (hit, ray) = picked
                    grabHeight = ray.at(hit.distance)[2].coerceAtLeast(0f)
                    grabStart = ray.hitPlane(grabHeight)
                    if (grabStart != null) {
                        grabbedObject = hit.objectIndex
                        grabbedInstance = hit.instanceIndex
                    }
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (gesture == Gesture.MOVE) {
                    renderer.drag = null
                    pendingDrag = null
                }
                if (event.pointerCount >= 2) {
                    gesture = Gesture.TWO_FINGERS
                    lastX = (event.getX(0) + event.getX(1)) / 2
                    lastY = (event.getY(0) + event.getY(1)) / 2
                    lastSpan = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                }
                requestRender()
            }

            MotionEvent.ACTION_MOVE -> when (gesture) {
                Gesture.PENDING -> if (hypot(event.x - downX, event.y - downY) > slop) {
                    gesture = if (grabbedObject >= 0) Gesture.MOVE else Gesture.ORBIT
                    lastX = event.x
                    lastY = event.y
                }

                Gesture.ORBIT -> {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    val degreesPerPixel = 180f / width.coerceAtLeast(1)
                    setCamera(camera.orbit(dx * degreesPerPixel, dy * degreesPerPixel))
                }

                Gesture.MOVE -> {
                    val start = grabStart
                    val now = camera.ray(event.x, event.y, width, height).hitPlane(grabHeight)
                    if (start != null && now != null) {
                        val limit = 1000f
                        val drag = DragOffset(
                            grabbedObject,
                            grabbedInstance,
                            (now[0] - start[0]).coerceIn(-limit, limit),
                            (now[1] - start[1]).coerceIn(-limit, limit),
                        )
                        pendingDrag = drag
                        removeCallbacks(clearDrag)
                        renderer.drag = drag
                        requestRender()
                    }
                }

                Gesture.TWO_FINGERS -> if (event.pointerCount >= 2) {
                    val x = (event.getX(0) + event.getX(1)) / 2
                    val y = (event.getY(0) + event.getY(1)) / 2
                    val span = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    var next = camera.pan(x - lastX, y - lastY, height)
                    if (lastSpan > 20f && span > 20f) next = next.zoom(span / lastSpan)
                    lastX = x
                    lastY = y
                    lastSpan = span
                    setCamera(next)
                }

                else -> {}
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // lifting one of two fingers must not make the picture jump
                gesture = Gesture.IGNORE
            }

            MotionEvent.ACTION_UP -> {
                when (gesture) {
                    Gesture.PENDING -> if (event.eventTime - downTime < 500) {
                        performClick()
                        val hit = pick(event.x, event.y)?.first
                        onSelect?.invoke(hit?.objectIndex ?: -1, hit?.instanceIndex ?: 0)
                    }

                    Gesture.MOVE -> {
                        val drag = pendingDrag
                        if (drag != null && (abs(drag.dx) > 0.05f || abs(drag.dy) > 0.05f)) {
                            onMove?.invoke(drag.objectIndex, drag.instanceIndex, drag.dx.toDouble(), drag.dy.toDouble())
                            // if the engine does not answer with a new scene, the object goes back
                            postDelayed(clearDrag, 2500)
                        } else {
                            renderer.drag = null
                            requestRender()
                        }
                    }

                    else -> {}
                }
                pendingDrag = null
                gesture = Gesture.NONE
            }

            MotionEvent.ACTION_CANCEL -> {
                renderer.drag = null
                pendingDrag = null
                gesture = Gesture.NONE
                requestRender()
            }
        }
        return true
    }

    /**
     * Picks a surface format with 8 bits per colour, a depth buffer and, where the device offers
     * it, smoothed edges.
     */
    private class ConfigChooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            for (attempt in ATTEMPTS) {
                val spec = intArrayOf(
                    EGL10.EGL_RED_SIZE, 8,
                    EGL10.EGL_GREEN_SIZE, 8,
                    EGL10.EGL_BLUE_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, attempt[0],
                    EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                    EGL10.EGL_SAMPLE_BUFFERS, if (attempt[1] > 0) 1 else 0,
                    EGL10.EGL_SAMPLES, attempt[1],
                    EGL10.EGL_NONE,
                )
                val count = IntArray(1)
                if (!egl.eglChooseConfig(display, spec, null, 0, count) || count[0] <= 0) continue
                val configs = arrayOfNulls<EGLConfig>(count[0])
                if (!egl.eglChooseConfig(display, spec, configs, configs.size, count)) continue
                val value = IntArray(1)
                fun attribute(config: EGLConfig, name: Int): Int =
                    if (egl.eglGetConfigAttrib(display, config, name, value)) value[0] else 0
                // the list starts with the deepest colour formats; the window wants plain 8 bit ones
                val exact = configs.take(count[0]).filterNotNull().firstOrNull { config ->
                    attribute(config, EGL10.EGL_RED_SIZE) == 8 && attribute(config, EGL10.EGL_GREEN_SIZE) == 8 &&
                        attribute(config, EGL10.EGL_BLUE_SIZE) == 8
                }
                if (exact != null) return exact
            }
            throw IllegalArgumentException("No suitable EGL configuration")
        }

        private companion object {
            const val EGL_OPENGL_ES3_BIT = 0x40

            /** depth bits, samples per pixel */
            val ATTEMPTS = arrayOf(intArrayOf(24, 4), intArrayOf(24, 0), intArrayOf(16, 0))
        }
    }
}
