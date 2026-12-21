package io.github.madtreasures.slicy.gl

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Ray as PaintRay
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

/** Remembers the viewer's position while the view itself comes and goes. */
class CameraMemory {
    var camera: Camera? = null
    var bed: Bed? = null
    internal var painting = false
}

/**
 * A 3D view that can hand out a second renderer, which shows what the view shows at this moment.
 * The tests on the PC draw with it: there the view itself has no OpenGL.
 */
internal interface SnapshotSource {
    fun snapshotRenderer(): GLSurfaceView.Renderer
}

/** One thread for the arithmetic that must not hold up the drawing or the fingers: the edges of meshes. */
internal object Background {
    private const val TAG = "Background"

    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "slicy-3d").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    /**
     * Runs [task] on the thread, after the tasks given before. Whatever a task throws goes to the
     * log: a mistake in one task must neither end the app (through the handler of the thread for
     * what nobody caught) nor keep the tasks after it from running.
     */
    fun run(task: () -> Unit) {
        executor.execute {
            try {
                task()
            } catch (e: Throwable) {
                try {
                    Log.e(TAG, "a task of the 3D views failed", e)
                } catch (ignored: Throwable) {
                    // (not even the log could take it: too little memory left)
                }
            }
        }
    }
}

/**
 * The 3D view of the plate. One finger turns the view (or moves the selected object when the
 * finger starts on it), two fingers shift and zoom, a tap selects.
 */
@SuppressLint("ViewConstructor")
class PlateView(context: Context, private val memory: CameraMemory) : GLSurfaceView(context), SnapshotSource {
    private val renderer = PlateRenderer()
    private var input = RenderInput()

    /**
     * By the id of a mesh: the edges among which the outline of a selected object is found. They
     * are kept for the selected object and the one selected before it, which the selection often
     * goes back to; the outlines of large meshes take megabytes.
     */
    private var outlines: Map<Long, FloatArray> = emptyMap()
    private var outlineInWork = NO_MESH

    /** counts up whenever the view leaves the screen: outline work for an older count is not wanted */
    @Volatile
    private var outlineSerial = 0

    /** Finds the edges for the outline of a mesh, on the thread of [Background]; the tests watch it. */
    internal var outlineOf: (ObjectMesh) -> FloatArray = { mesh -> MeshEdges.outline(mesh.data.positions, mesh.data.indices) }

    /** The outlines that the renderer of the view has been given (for the tests). */
    internal val shownOutlines: Map<Long, FloatArray> get() = renderer.outlines
    private var camera: Camera = memory.camera ?: Camera.fit(0f, 0f, 350f, 320f, 1f)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    internal val shownCamera: Camera get() = camera
    private var fitOnLayout = false
    private val paintGesture = PaintGesture(resources.displayMetrics.density, slop) { samples, start, end ->
        onPaint?.invoke(samples, start, end)
    }

    /** Ordered paint samples, and whether this batch begins or ends the stroke. */
    var onPaint: ((List<PaintRay>, Boolean, Boolean) -> Unit)? = null
        set(value) {
            if (value == null) paintGesture.cancel()
            field = value
        }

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
        setEGLConfigChooser(SurfaceConfig())
        preserveEGLContextOnPause = true
        renderer.camera = camera
        renderer.density = resources.displayMetrics.density
        renderer.onFailure = { message -> post { onFailure?.invoke(message) } }
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setInput(newInput: RenderInput) {
        val sceneChanged = newInput.scene !== input.scene
        val painting = newInput.paint != null
        val subjectChanged = painting && input.paint != null &&
            (input.selectedObject != newInput.selectedObject || input.selectedInstance != newInput.selectedInstance)
        if (input.paint?.session?.kind != newInput.paint?.session?.kind || subjectChanged ||
            input.scene.currentPlate != newInput.scene.currentPlate
        ) {
            paintGesture.cancel()
            if (painting || input.paint != null) {
                gesture = Gesture.IGNORE
                pendingDrag = null
                renderer.drag = null
            }
        }
        if (newInput.scene.currentPlate != input.scene.currentPlate) {
            // A pointer that went down on the previous plate must not drag a copy here.
            gesture = Gesture.IGNORE
            pendingDrag = null
        }
        input = newInput
        renderer.input = newInput
        if (sceneChanged) {
            // the engine has confirmed (or refused) the move: its scene shows the truth
            removeCallbacks(clearDrag)
            renderer.drag = null
        }
        val bed = newInput.scene.bed
        if (memory.bed != bed || memory.painting != painting || subjectChanged) {
            memory.bed = bed
            if (width > 0 && height > 0) resetView() else fitOnLayout = true
        }
        prepareOutline()
        requestRender()
    }

    /**
     * The outline of the selected object is found among the edges of its mesh. Looking for them
     * takes a moment for a large mesh: another thread does it, and until it is done the object
     * is marked by the light on the plate around it alone.
     */
    private fun prepareOutline() {
        val mesh = selectedMesh()
        keepOutlines(mesh?.id)
        if (mesh == null || outlines.containsKey(mesh.id) || outlineInWork == mesh.id) return
        // nothing runs for a view that is not on the screen: it starts when the view comes (back)
        if (!isAttachedToWindow) return
        outlineInWork = mesh.id
        val mine = outlineSerial
        Background.run {
            // a view that has left the screen in the meantime does not want it
            if (mine != outlineSerial) return@run
            val lines = try {
                outlineOf(mesh)
            } catch (e: OutOfMemoryError) {
                // a mesh too large for the memory of the phone goes without an outline
                FloatArray(0)
            } catch (e: Throwable) {
                // a mistake, not a lack of memory: it goes to the log, and the object goes without an outline
                Log.e(TAG, "no outline for the selected object", e)
                FloatArray(0)
            }
            post {
                if (mine != outlineSerial) return@post
                if (outlineInWork == mesh.id) outlineInWork = NO_MESH
                if (input.meshes.any { it.id == mesh.id }) {
                    outlines = outlines + (mesh.id to lines)
                    keepOutlines(selectedMesh()?.id)
                    requestRender()
                }
                // the selection may have moved on in the meantime
                prepareOutline()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // what was left undone when the view left the screen
        prepareOutline()
    }

    override fun onPause() {
        paintGesture.cancel()
        super.onPause()
    }

    override fun onDetachedFromWindow() {
        paintGesture.cancel()
        // what is waiting or running for this view is no longer wanted
        outlineSerial++
        outlineInWork = NO_MESH
        super.onDetachedFromWindow()
    }

    /**
     * Keeps the outlines of objects that are on the plate, at most [KEPT_OUTLINES] of them: the
     * newest, and the one of the [selected] mesh, which counts as the newest.
     */
    private fun keepOutlines(selected: Long?) {
        val shown = input.meshes
        val kept = LinkedHashMap<Long, FloatArray>()
        for ((id, lines) in outlines) if (id != selected && shown.any { it.id == id }) kept[id] = lines
        if (selected != null) outlines[selected]?.let { kept[selected] = it }
        while (kept.size > KEPT_OUTLINES) kept.remove(kept.keys.first())
        // (the renderer knows the arrays it has uploaded: handing it the same ones again costs nothing)
        outlines = kept
        renderer.outlines = kept
    }

    private fun selectedMesh(): ObjectMesh? = if (input.preview) null else input.meshes.getOrNull(input.selectedObject)

    override fun snapshotRenderer(): GLSurfaceView.Renderer {
        val twin = PlateRenderer()
        twin.input = input
        twin.camera = camera
        twin.drag = renderer.drag
        twin.density = renderer.density
        var lines = outlines
        val mesh = selectedMesh()
        if (mesh != null && !lines.containsKey(mesh.id)) lines = lines + (mesh.id to MeshEdges.outline(mesh.data.positions, mesh.data.indices))
        twin.outlines = lines
        return twin
    }

    /** Shows the whole plate, or the selected copy when painting. */
    fun resetView() {
        paintGesture.cancel()
        fitOnLayout = false
        val bed = input.scene.bed
        val aspect = if (height > 0) width.toFloat() / height.toFloat() else 1f
        if (input.paint != null) {
            val copy = input.visibleCopies.getOrNull(input.selectedObject)?.firstOrNull { it.index == input.selectedInstance }
            if (copy != null) {
                // Leave room for the fingertip below the bottom of the object, also in landscape.
                val margin = PAINT_OFFSET_DP * resources.displayMetrics.density
                val fill = (1f - 2f * margin / height.coerceAtLeast(1)).coerceIn(0.25f, 0.68f)
                val low = floatArrayOf(copy.min.x.toFloat(), copy.min.y.toFloat(), copy.min.z.toFloat())
                val high = floatArrayOf(copy.max.x.toFloat(), copy.max.y.toFloat(), copy.max.z.toFloat())
                val view = Camera.frame(low, high, aspect, fill, yaw = 20f, slope = 38f)
                setCamera(view.pivotAt((low[0] + high[0]) / 2, (low[1] + high[1]) / 2, (low[2] + high[2]) / 2))
                return
            }
        }
        setCamera(Camera.fit(bed.min.x.toFloat(), bed.min.y.toFloat(), bed.max.x.toFloat(), bed.max.y.toFloat(), aspect))
    }

    private fun setCamera(value: Camera) {
        camera = value
        memory.camera = value
        memory.painting = input.paint != null
        renderer.camera = value
        requestRender()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        paintGesture.cancel()
        if (w > 0 && h > 0 && (memory.camera == null || fitOnLayout)) {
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
        for ((index, copies) in input.visibleCopies.withIndex()) {
            for (instance in copies) {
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
        if (input.paint != null) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
            paintGesture.touch(event, camera, width, height)?.let { setCamera(it) }
            return true
        }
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

    private companion object {
        const val NO_MESH = Long.MIN_VALUE
        const val KEPT_OUTLINES = 2
        const val TAG = "PlateView"
    }
}
