package io.github.madtreasures.slicy.gl

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * The 3D view of a print job: the model on its plate, solid up to where the printer is and made
 * of lines of light above. One finger turns the view, two fingers shift and zoom, a double tap
 * shows the whole job again.
 *
 * The view draws only when something has changed; while the progress glides to a new height it
 * draws frame after frame, then it rests again. Like every GLSurfaceView it has to be told when
 * the screen it is on pauses and resumes ([onPause], [onResume]): paused, nothing runs.
 */
class JobView(context: Context) : GLSurfaceView(context), SnapshotSource {
    private val renderer = JobRenderer()

    /** what the renderer shows: of [scene], or still of the one before while the new one is worked on */
    private var geometry = JobRenderer.NOTHING
    private var scene = geometry.scene
    private var progress = JobProgress.NONE
    private var camera = renderer.camera

    /** the view chooses the viewer's position itself, until a finger chooses another */
    private var framed = true

    /** counts up with every new scene and whenever the view leaves the screen: work for an older count is not wanted */
    @Volatile
    private var sceneSerial = 0
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()

    /** The view cannot show the job it was given, or the device cannot draw it. Called on the main thread. */
    var onFailure: ((String) -> Unit)? = null

    /** Works out what is drawn of a scene, on the thread of [Background]; the tests watch it or make it fail. */
    internal var geometryOf: (scene: JobScene, wires: Boolean) -> JobGeometry = { scene, wires -> JobGeometry(scene, wires) }

    /** What the renderer of the view has been given to draw (for the tests). */
    internal val shownGeometry: JobGeometry get() = renderer.geometry
    internal val shownCamera: Camera get() = renderer.camera

    private enum class Gesture { NONE, PENDING, ORBIT, TWO_FINGERS, IGNORE }

    private var gesture = Gesture.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var downTime = 0L
    private var tapTime = NO_TAP
    private var tapX = 0f
    private var tapY = 0f

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(SurfaceConfig())
        preserveEGLContextOnPause = true
        renderer.density = resources.displayMetrics.density
        renderer.onFailure = { message -> post { onFailure?.invoke(message) } }
        renderer.onMoving = { requestRender() }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /**
     * Shows another job. What has to be worked out for it (the edges of large meshes take a
     * moment) is done on another thread; until then the view shows what it showed before.
     *
     * The screen may hand over a new scene with every status of the printer: the view knows the
     * job again if the meshes come in the same arrays (the [JobMesh.positions] and
     * [JobMesh.indices] of a mesh, the [JobScene.toolpaths]) at the same places on the same plate.
     * Then the view that a finger has chosen stays, and what was worked out for the bodies is used
     * again; layers, hidden kinds of line and the colour around may be new values each time. A
     * job in other arrays is worked out anew and shown whole.
     */
    fun setScene(newScene: JobScene) {
        val old = scene
        if (sameScene(newScene, old)) return
        scene = newScene
        if (!sameJob(newScene, old)) framed = true
        when {
            // what is shown has the same shapes (only the look is new, or the view is back at what it shows):
            // nothing has to be worked out, and what is being worked out for a scene in between is not wanted
            sameShapes(newScene, geometry.scene) -> {
                sceneSerial++
                show(geometry.restyled(newScene))
            }
            // What is being worked out has the same shapes: it takes the new look when it is done. (A printer that
            // sends its status every second does not start the work for a large job anew each time.)
            sameShapes(newScene, old) -> {}
            else -> prepare()
        }
    }

    /** Has what is drawn of [scene] worked out on the other thread, if the view is on the screen. */
    private fun prepare() {
        val mine = ++sceneSerial
        // nothing runs for a view that is not on the screen: it starts when the view comes (back)
        if (!isAttachedToWindow) return
        val wanted = scene
        Background.run { work(wanted, mine) }
    }

    /** On the thread of [Background]. */
    private fun work(wanted: JobScene, mine: Int) {
        // a scene that was replaced in the meantime, or a view that has left the screen, is not worth the work
        if (mine != sceneSerial) return
        var failure: Throwable? = null
        val made = try {
            geometryOf(wanted, true)
        } catch (e: OutOfMemoryError) {
            // The edges of large meshes take the most memory: without them the bodies may still fit, else the plate is shown alone.
            try {
                geometryOf(wanted, false)
            } catch (again: OutOfMemoryError) {
                JobGeometry.bare(wanted)
            }
        } catch (e: Throwable) {
            // a mistake, not a lack of memory: it is told, and the plate is shown alone
            Log.e(TAG, "the job cannot be shown", e)
            failure = e
            JobGeometry.bare(wanted)
        }
        post {
            if (mine == sceneSerial) {
                // (the scene may have taken another look in the meantime)
                show(if (made.scene === scene) made else made.restyled(scene))
                failure?.let { onFailure?.invoke(it.message ?: it.javaClass.simpleName) }
            }
        }
    }

    private fun show(made: JobGeometry) {
        geometry = made
        renderer.geometry = made
        if (framed) frame()
        requestRender()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // what was left undone when the view left the screen
        if (geometry.scene !== scene) prepare()
    }

    override fun onDetachedFromWindow() {
        // what is waiting or running for this view is no longer wanted
        sceneSerial++
        super.onDetachedFromWindow()
    }

    /** Whether two scenes show the same job on the same plate: then the view that a finger chose stays. */
    private fun sameJob(a: JobScene, b: JobScene): Boolean {
        if (a === b) return true
        if (a.bed != b.bed || a.toolpaths !== b.toolpaths || a.meshes.size != b.meshes.size) return false
        for (i in a.meshes.indices) {
            val x = a.meshes[i]
            val y = b.meshes[i]
            if (x.positions !== y.positions || x.indices !== y.indices || !x.matrix.contentEquals(y.matrix)) return false
        }
        return true
    }

    /** Whether two scenes differ at most in their look (hidden kinds of line, the colour around): then nothing has to be worked out. */
    private fun sameShapes(a: JobScene, b: JobScene): Boolean {
        if (!sameJob(a, b) || a.totalHeight != b.totalHeight) return false
        val x = a.layerHeights
        val y = b.layerHeights
        if (x !== y && (x == null || y == null || !x.contentEquals(y))) return false
        for (i in a.meshes.indices) if (a.meshes[i].color != b.meshes[i].color) return false
        return true
    }

    /** Whether two scenes show the same: then nothing changes. */
    private fun sameScene(a: JobScene, b: JobScene): Boolean =
        a === b || (sameShapes(a, b) && a.hiddenRoles == b.hiddenRoles && a.background == b.background)

    /**
     * Says how far the job is printed. The view glides to the new height, unless [animate] is
     * false (the first time it is always there at once).
     */
    fun setProgress(newProgress: JobProgress, animate: Boolean = true) {
        if (newProgress == progress && animate) return
        progress = newProgress
        renderer.progress = newProgress
        if (!animate) renderer.settle()
        requestRender()
    }

    /** Shows the whole job again, from the side the view starts with. */
    fun resetView() {
        framed = true
        frame()
    }

    private fun frame() {
        if (width <= 0 || height <= 0) return
        setCamera(framed(geometry, width, height))
    }

    private fun setCamera(value: Camera) {
        camera = value
        renderer.camera = value
        requestRender()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (framed) frame()
    }

    override fun snapshotRenderer(): GLSurfaceView.Renderer {
        val twin = JobRenderer()
        // what the view is about to show, even if the other thread has not finished it
        val shown = if (geometry.scene === scene) geometry else JobGeometry(scene)
        twin.geometry = shown
        twin.camera = if (framed && width > 0 && height > 0) framed(shown, width, height) else camera
        twin.progress = progress
        twin.density = renderer.density
        return twin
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
            }

            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount >= 2) {
                gesture = Gesture.TWO_FINGERS
                lastX = (event.getX(0) + event.getX(1)) / 2
                lastY = (event.getY(0) + event.getY(1)) / 2
                lastSpan = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            }

            MotionEvent.ACTION_MOVE -> when (gesture) {
                Gesture.PENDING -> if (hypot(event.x - downX, event.y - downY) > slop) {
                    gesture = Gesture.ORBIT
                    lastX = event.x
                    lastY = event.y
                }

                Gesture.ORBIT -> {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x
                    lastY = event.y
                    val degreesPerPixel = 180f / width.coerceAtLeast(1)
                    framed = false
                    setCamera(camera.orbit(dx * degreesPerPixel, dy * degreesPerPixel))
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
                    framed = false
                    setCamera(next)
                }

                else -> {}
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // lifting one of two fingers must not make the picture jump
                gesture = Gesture.IGNORE
            }

            MotionEvent.ACTION_UP -> {
                if (gesture == Gesture.PENDING && event.eventTime - downTime < TAP_MILLIS) {
                    performClick()
                    val second = tapTime != NO_TAP && event.eventTime - tapTime < ViewConfiguration.getDoubleTapTimeout() &&
                        hypot(event.x - tapX, event.y - tapY) < doubleTapSlop
                    if (second) {
                        tapTime = NO_TAP
                        resetView()
                    } else {
                        tapTime = event.eventTime
                        tapX = event.x
                        tapY = event.y
                    }
                }
                gesture = Gesture.NONE
            }

            MotionEvent.ACTION_CANCEL -> gesture = Gesture.NONE
        }
        return true
    }

    internal companion object {
        /** how much of the picture the job takes up when the view chooses the viewer's position */
        const val FILL = 0.74f
        private const val TAP_MILLIS = 300L
        private const val TAG = "JobView"
        private const val NO_TAP = -1L

        /** The view that the view chooses for a job in a picture of this size: all of the job, turning around its middle. */
        fun framed(geometry: JobGeometry, width: Int, height: Int): Camera {
            val low = geometry.low
            val high = geometry.high
            return Camera.frame(low, high, width.toFloat() / height.toFloat(), FILL)
                .pivotAt((low[0] + high[0]) / 2f, (low[1] + high[1]) / 2f, (low[2] + high[2]) / 2f)
        }
    }
}
