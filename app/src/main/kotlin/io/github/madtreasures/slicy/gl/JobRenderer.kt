package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Draws a print job on its plate: what is printed of it as a solid body with its layers, what is
 * to come as wires of light that everything behind is seen through, and the layer in work glowing
 * on the body itself. All methods except the setters of the volatile properties run on the GL
 * thread.
 */
internal class JobRenderer : GLSurfaceView.Renderer {
    /** What is shown (see [JobGeometry]: worked out from a [JobScene] away from the GL thread). */
    @Volatile
    var geometry: JobGeometry = NOTHING

    @Volatile
    var camera: Camera = Camera.fit(0f, 0f, 350f, 320f, 1f)

    /** How far the job is printed. A change glides to its new place, frame after frame. */
    @Volatile
    var progress: JobProgress = JobProgress.NONE

    /** Called once (on the GL thread) if this device cannot draw the view. */
    @Volatile
    var onFailure: ((String) -> Unit)? = null

    /** Called on the GL thread after a frame during which something was still moving: another frame is wanted. */
    @Volatile
    var onMoving: (() -> Unit)? = null

    /** Pixels per dp of the screen, so that lines are as wide on every screen. */
    @Volatile
    var density = 1f

    /** The time in nanoseconds; the tests bring their own. */
    @Volatile
    var clock: () -> Long = System::nanoTime

    @Volatile
    private var jump = true

    /** The next frame shows the progress where it is, without gliding there. */
    fun settle() {
        jump = true
    }

    /** What OpenGL holds of a mesh; copies of an object share it. */
    private class Uploaded(val positions: FloatArray, val indices: IntArray, val body: Body, val wire: LineSet?) {
        fun delete() {
            body.delete()
            wire?.delete()
        }
    }

    private var width = 1
    private var height = 1
    private var failed = false

    private var stage: Stage? = null
    private var jobProgram: Program? = null
    private var pathProgram: Program? = null
    private var widestLine = 1f

    private var synced: JobGeometry? = null
    private var uploaded = ArrayList<Uploaded>()
    private var ofPart: Array<Uploaded?> = arrayOfNulls(0)
    private var paths: PathSet? = null

    // the progress as it is shown: on its way to where the printer is
    private var shownFor: JobGeometry? = null
    private var shownHeight = 0f
    private var shownLine = 0f

    /** for a job printed object after object, the run of layers that [shownHeight] is in; -1 if it holds for every body */
    private var shownRun = -1
    private var moving = false
    private var lastFrame = 0L

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: whatever was uploaded before is gone.
        stage = null
        jobProgram = null
        pathProgram = null
        synced = null
        uploaded = ArrayList()
        ofPart = arrayOfNulls(0)
        paths = null
        try {
            val stage = Stage()
            jobProgram = Program(Shaders.BODY_VERTEX, Shaders.JOB_FRAGMENT)
            pathProgram = Program(Shaders.JOB_PATH_VERTEX, Shaders.JOB_PATH_FRAGMENT)
            val range = FloatArray(2)
            GLES30.glGetFloatv(GLES30.GL_ALIASED_LINE_WIDTH_RANGE, range, 0)
            widestLine = range[1].coerceAtLeast(1f)
            this.stage = stage
        } catch (e: Throwable) {
            fail(e)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, this.width, this.height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val geometry = this.geometry
        val background = geometry.scene.background
        GLES30.glClearColor(Palette.red(background), Palette.green(background), Palette.blue(background), 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val stage = this.stage
        if (stage == null || failed) return
        try {
            val more = advance(geometry)
            draw(stage, geometry)
            if (more) onMoving?.invoke()
        } catch (e: Throwable) {
            fail(e)
        }
    }

    private fun fail(e: Throwable) {
        if (failed) return
        failed = true
        onFailure?.invoke(e.message ?: e.javaClass.simpleName)
    }

    /** Moves the shown progress towards where the printer is. True while it has not arrived. */
    private fun advance(geometry: JobGeometry): Boolean {
        val progress = this.progress
        val (height, glows) = progress.resolve(geometry.scene)
        val run = progress.run(geometry.scene)
        val line = if (glows) 1f else 0f
        val now = clock()
        // (a job of which nothing is known has nothing that could glide; nor does the height when the printer goes on to
        // the next object: on its way down it would show the new object printed)
        if (jump || shownFor !== geometry || geometry.isEmpty || !shownHeight.isFinite() || run != shownRun) {
            jump = false
            shownFor = geometry
            shownHeight = height
            shownLine = line
            shownRun = run
            moving = false
            return false
        }
        if (shownHeight == height && shownLine == line) {
            moving = false
            return false
        }
        // the first frame of a movement only starts the clock; a frame that comes late does not make it leap
        val seconds = if (moving) ((now - lastFrame) / 1e9f).coerceIn(0f, 0.1f) else 0f
        lastFrame = now
        moving = true
        val part = 1f - exp(-seconds / GLIDE_SECONDS)
        val nextHeight = shownHeight + (height - shownHeight) * part
        val nextLine = shownLine + (line - shownLine) * part
        // Close enough, or so close that the step is lost in the digits of a large number: there.
        val stuck = part > 0f && nextHeight == shownHeight && nextLine == shownLine
        if (stuck || (abs(height - nextHeight) < ARRIVED_MM && abs(line - nextLine) < 0.01f)) {
            shownHeight = height
            shownLine = line
            moving = false
        } else {
            shownHeight = nextHeight
            shownLine = nextLine
        }
        return moving
    }

    // --- uploading ------------------------------------------------------------------------------

    private fun sync(stage: Stage, geometry: JobGeometry) {
        if (synced === geometry) return
        val old = uploaded
        val next = ArrayList<Uploaded>()
        val parts = geometry.parts
        val assigned = arrayOfNulls<Uploaded>(parts.size)
        for ((i, part) in parts.withIndex()) {
            val mesh = part.mesh
            var found = next.firstOrNull { it.positions === mesh.positions && it.indices === mesh.indices }
            if (found == null) {
                // what the scene before has brought stays
                found = old.firstOrNull { it.positions === mesh.positions && it.indices === mesh.indices }
                if (found != null) {
                    old.remove(found)
                } else {
                    found = Uploaded(
                        mesh.positions, mesh.indices, Body(mesh.positions, mesh.indices),
                        if (part.wire.isNotEmpty()) LineSet(stage.quad, part.wire) else null,
                    )
                }
                next.add(found)
            }
            assigned[i] = found
        }
        for (gone in old) gone.delete()
        uploaded = next
        ofPart = assigned

        val lines = geometry.paths
        if (paths?.source !== lines) {
            paths?.delete()
            paths = null
            if (lines != null) paths = PathSet(lines)
        }
        synced = geometry
    }

    // --- drawing --------------------------------------------------------------------------------

    private fun draw(stage: Stage, geometry: JobGeometry) {
        // the fingers may hand over another camera while this frame is drawn: all of it is drawn with this one
        val camera = this.camera
        val scene = geometry.scene
        stage.look(camera, width, height, density)
        sync(stage, geometry)

        val top = geometry.top
        val level = shownHeight
        // a body is printed up to a hair above the height, so that the top of the finished print is not cut away
        val cut = level + 0.01f
        // (printed object after object, the objects before the one in work are finished and those after it not begun)
        val split = shownRun >= 0
        val somethingPrinted = split || level > 0.001f
        val somethingToCome = split || level < top - 0.001f

        // the light behind the job
        val middle = stage.project(
            (geometry.low[0] + geometry.high[0]) / 2f, (geometry.low[1] + geometry.high[1]) / 2f, (geometry.low[2] + geometry.high[2]) / 2f,
        )
        stage.backdrop(
            (middle[0] * 0.6f).coerceIn(-0.4f, 0.4f), (middle[1] * 0.6f + 0.08f).coerceIn(-0.4f, 0.4f), 1f,
            Palette.BLUE, 0.20f, Palette.PURPLE, 0.17f,
        )
        stage.plate(scene.bed)

        // the plate catches some of the light of what stands on it
        Gl.blendLight()
        GLES30.glDepthMask(false)
        for (part in geometry.parts) {
            val f = part.footprint
            val smaller = min(f[2] - f[0], f[3] - f[1])
            stage.spot(f[0], f[1], f[2], f[3], (0.45f * smaller).coerceIn(4f, 22f), Palette.mix(Palette.CYAN, Palette.BLUE, 0.45f), 0.20f, ring = false)
        }
        GLES30.glDepthMask(true)
        Gl.blendOff()

        if (geometry.parts.isNotEmpty()) {
            // the layer in work: from where the layer below it ends up to the height
            val from = scene.layerStart(level, geometry.layerStep, shownRun)
            drawBodies(stage, geometry, camera, from, cut, somethingPrinted, somethingToCome)
        }
        if (geometry.paths != null) drawPaths(stage, geometry, camera, cut, somethingPrinted, somethingToCome)
        stage.fade(scene.background, 0.16f, 0.12f)
    }

    private fun drawBodies(
        stage: Stage, geometry: JobGeometry, camera: Camera, from: Float, cut: Float, somethingPrinted: Boolean, somethingToCome: Boolean,
    ) {
        val program = jobProgram ?: return
        val parts = geometry.parts
        program.use()
        program.set("u_up", stage.up[0], stage.up[1], stage.up[2])
        program.set("u_viewport", stage.width.toFloat(), stage.height.toFloat())
        program.set("u_scale", stage.scale)
        program.set("u_progress", cut)
        program.set("u_from", from)
        program.set("u_line", shownLine)
        program.set("u_layer", layerLines(geometry, camera))
        val wires = wireSpacing(height, camera.distance, density)
        program.set("u_mesh", wires[0], wires[1])
        val across = across(stage, geometry)
        program.set("u_across", across[0], across[1], across[2], across[3])
        for (pass in 0..1) {
            if (pass == 0 && !somethingPrinted) continue
            if (pass == 1 && !somethingToCome) continue
            if (pass == 1) {
                // What is to come hides nothing. Its wires lie over what is behind them rather than adding their light
                // to it: so they are seen in front of white filament as well.
                Gl.blendOver()
                GLES30.glDepthMask(false)
            }
            program.set("u_part", pass)
            for ((i, part) in parts.withIndex()) {
                val body = ofPart.getOrNull(i)?.body ?: continue
                if (shownRun >= 0) {
                    // each body has the height of its own object, and only the object in work has a layer that glows
                    val inWork = part.mesh.run == shownRun
                    val own = cutOf(part.mesh.run, cut)
                    program.set("u_progress", own)
                    program.set("u_from", if (inWork) from else own)
                    program.set("u_line", if (inWork) shownLine else 0f)
                }
                val model = part.mesh.matrix
                val modelView = Mat4.multiply(stage.view, model)
                program.matrix("u_model", model)
                program.matrix("u_mv", modelView)
                program.matrix("u_mvp", Mat4.multiply(stage.projection, modelView))
                val color = part.mesh.color
                program.set("u_tint", Palette.red(color), Palette.green(color), Palette.blue(color), if (color == 0) 0f else 1f)
                // the shader tells the inside of a body from its outside by the direction its triangles run in
                GLES30.glFrontFace(if (part.inverted) GLES30.GL_CW else GLES30.GL_CCW)
                body.draw()
            }
        }
        GLES30.glFrontFace(GLES30.GL_CCW)
        if (somethingToCome) {
            // still hiding nothing: the edges of what is to come
            val right = Palette.mix(Palette.CYAN, Palette.BLUE, 0.7f)
            for ((i, part) in parts.withIndex()) {
                val wire = ofPart.getOrNull(i)?.wire ?: continue
                // A body that is small in the picture has its edges close together: their halos would merge into one glare.
                // They are dimmed the closer they lie, so that the shape is still seen.
                val spacing = edgeSpacing(part, camera, height, density)
                val strength = 0.2f + 0.8f * ((spacing - CROWDED_DP) / (SPACIOUS_DP - CROWDED_DP)).coerceIn(0f, 1f)
                stage.lines(
                    wire, Palette.CYAN, Palette.mix(Palette.CYAN, Palette.BLUE, 0.3f), right,
                    core = 0.5f, reach = 3.6f, glow = 0.32f, strength = strength, model = part.mesh.matrix, mode = 1, hidden = 0.3f, bias = 0.3f,
                    cutHeight = cutOf(part.mesh.run, cut), cutSide = 1f,
                )
            }
            GLES30.glDepthMask(true)
            Gl.blendOff()
        }
    }

    /**
     * The height up to which the bodies of a [run] of layers are printed while the printer works at
     * [cut]: for a job printed object after object, the objects before the one in work are finished
     * and the others not begun (as is a body whose run is not known). Otherwise [cut] holds for all.
     */
    private fun cutOf(run: Int, cut: Float): Float = when {
        shownRun < 0 || run == shownRun -> cut
        run in 0 until shownRun -> JobProgress.TALLEST
        else -> -JobProgress.TALLEST
    }

    /**
     * The colours of the app run across the job, from its left end as the viewer sees it to its
     * right end, wherever in the picture the job is. Multiplied with a place on the plate
     * (x, y, z, 1) these four numbers give -1 at the left end and 1 at the right end.
     */
    private fun across(stage: Stage, geometry: JobGeometry): FloatArray {
        val low = geometry.low
        val high = geometry.high
        val view = stage.view
        // the first row of the matrix is "to the right" as the viewer sees it
        val reach = max(0.5f * (abs(view[0]) * (high[0] - low[0]) + abs(view[4]) * (high[1] - low[1]) + abs(view[8]) * (high[2] - low[2])), 1f)
        val x = view[0] / reach
        val y = view[4] / reach
        val z = view[8] / reach
        return floatArrayOf(x, y, z, -(x * (low[0] + high[0]) + y * (low[1] + high[1]) + z * (low[2] + high[2])) / 2f)
    }

    /**
     * The distance of the layer lines (mm). The layers of a print are finer than the pixels of
     * the picture: so many of them are taken together that the lines stay apart.
     */
    private fun layerLines(geometry: JobGeometry, camera: Camera): Float {
        val perMm = pixelsPerMm(height, camera.distance)
        val step = geometry.layerStep
        val wanted = LAYER_LINE_DP * density
        if (!(perMm > 0f) || step * perMm >= wanted) return step
        return step * ceil(wanted / (step * perMm)).coerceAtMost(4096f)
    }

    private fun drawPaths(stage: Stage, geometry: JobGeometry, camera: Camera, cut: Float, somethingPrinted: Boolean, somethingToCome: Boolean) {
        val set = paths ?: return
        val program = pathProgram ?: return
        val data = set.source
        val all = data.indices.size
        var hidden = 0
        for (role in geometry.scene.hiddenRoles) if (role in 0..31) hidden = hidden or (1 shl role)
        val lineWidth = (0.8f * density).coerceIn(1f, widestLine)
        program.use()
        program.matrix("u_mvp", stage.viewProjection)
        program.set("u_hidden", hidden)
        program.set("u_progress", cut)
        program.set("u_line", shownLine)
        program.set("u_layer", geometry.layerStep)
        program.set("u_layer_px", geometry.layerStep * pixelsPerMm(height, camera.distance))
        program.set("u_top", geometry.top)
        val across = across(stage, geometry)
        program.set("u_across", across[0], across[1], across[2], across[3])
        // the light of the bodies (from the upper left, in front), told in the coordinates of the plate
        val view = stage.view
        val light = Mat4.normalize(
            floatArrayOf(
                view[0] * LIGHT[0] + view[1] * LIGHT[1] + view[2] * LIGHT[2],
                view[4] * LIGHT[0] + view[5] * LIGHT[1] + view[6] * LIGHT[2],
                view[8] * LIGHT[0] + view[9] * LIGHT[1] + view[10] * LIGHT[2],
            ),
        )
        program.set("u_light", light[0], light[1], light[2])
        val runs = geometry.pathRuns
        if (shownRun >= 0 && runs.size > 1 && shownRun < runs.size) {
            drawRuns(set, program, runs, cut, lineWidth)
            return
        }
        // the layers up to the height are printed; a layer is all at one height
        var printedLayers = 0
        while (printedLayers < data.layerCount && data.layerZ[printedLayers] <= cut) printedLayers++
        val printed = if (printedLayers == 0) 0 else data.layerIndexEnd[printedLayers - 1].coerceIn(0, all)
        if (somethingPrinted && printed > 0) {
            program.set("u_part", 0)
            set.draw(0, printed, lineWidth)
        }
        if (somethingToCome && printed < all) {
            Gl.blendOver()
            GLES30.glDepthMask(false)
            program.set("u_part", 1)
            set.draw(printed, all - printed, lineWidth)
            GLES30.glDepthMask(true)
            Gl.blendOff()
        }
    }

    /**
     * The tool paths of a job printed object after object: each run of layers is an object that is
     * finished before the printer starts the next one at the plate again. Which lines are printed
     * follows from their place in the job, the height only counts within the object in work.
     */
    private fun drawRuns(set: PathSet, program: Program, runs: IntArray, cut: Float, lineWidth: Float) {
        val data = set.source
        val all = data.indices.size
        for (pass in 0..1) {
            if (pass == 1) {
                Gl.blendOver()
                GLES30.glDepthMask(false)
            }
            program.set("u_part", pass)
            for (run in runs.indices) {
                val first = runs[run]
                val end = if (run + 1 < runs.size) runs[run + 1] else data.layerCount
                val begin = if (first == 0) 0 else data.layerIndexEnd[first - 1].coerceIn(0, all)
                val finish = if (run + 1 < runs.size) data.layerIndexEnd[end - 1].coerceIn(begin, all) else all
                val own = cutOf(run, cut)
                var printedLayers = first
                while (printedLayers < end && data.layerZ[printedLayers] <= own) printedLayers++
                val printed = if (printedLayers == first) begin else data.layerIndexEnd[printedLayers - 1].coerceIn(begin, finish)
                val count = if (pass == 0) printed - begin else finish - printed
                if (count <= 0) continue
                program.set("u_progress", own)
                program.set("u_line", if (run == shownRun) shownLine else 0f)
                set.draw(if (pass == 0) begin else printed, count, lineWidth)
            }
        }
        GLES30.glDepthMask(true)
        Gl.blendOff()
    }

    companion object {
        /** A job of which nothing is known: the plate alone. */
        val NOTHING = JobGeometry(JobScene())

        /** after this time a third of the way to a new height is left */
        private const val GLIDE_SECONDS = 0.22f

        /** a glide ends when it is this close to its height (mm) */
        private const val ARRIVED_MM = 0.02f

        /** the least distance of two layer lines */
        private const val LAYER_LINE_DP = 1.3f

        /** edges that lie this close (dp, on average) are dimmed most, those this far apart not at all */
        private const val CROWDED_DP = 0.25f
        private const val SPACIOUS_DP = 0.9f

        /**
         * How far apart the edges of a part lie in the picture, on average (dp): the area that the
         * part takes up, against the length of its edges.
         */
        internal fun edgeSpacing(part: JobGeometry.Part, camera: Camera, pictureHeight: Int, density: Float): Float {
            if (!(part.wireLength > 0f)) return Float.POSITIVE_INFINITY
            val f = part.footprint
            val eye = camera.eye()
            val dx = (f[0] + f[2]) / 2f - eye[0]
            val dy = (f[1] + f[3]) / 2f - eye[1]
            val dz = (part.bottom + part.summit) / 2f - eye[2]
            val perMm = pixelsPerMm(pictureHeight, sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1f))
            // seen from the side, a body shows about the width of its footprint and its height
            val area = max(hypot(f[2] - f[0], f[3] - f[1]) * 0.8f * (part.summit - part.bottom), 1f)
            return area * perMm / (part.wireLength * max(density, 0.1f))
        }

        /** How large a millimetre is in a picture of this height (px), at this distance from the eye (mm). */
        private fun pixelsPerMm(pictureHeight: Int, distance: Float): Float =
            pictureHeight / (2f * distance * tan(Math.toRadians(Camera.FOV_Y.toDouble()) / 2).toFloat())

        /** the least distance of two wires of what is to come (dp), and the limits of that distance on the plate (mm) */
        private const val WIRE_DP = 11f
        private const val FINEST_WIRES_MM = 0.25f
        private const val COARSEST_WIRES_MM = 256f

        /**
         * How far apart the wires around what is to come are (mm), and how bright the wires between
         * every second one are (0..1), in a picture of this height seen from this distance. The
         * distance doubles from step to step, so that a wire stays where it is while the view
         * comes closer: new wires grow brighter between the old ones.
         */
        internal fun wireSpacing(pictureHeight: Int, distance: Float, density: Float): FloatArray {
            val wanted = WIRE_DP * density / pixelsPerMm(pictureHeight, distance)
            if (!(wanted > 0f) || !wanted.isFinite()) return floatArrayOf(8f, 1f)
            val mm = wanted.coerceIn(FINEST_WIRES_MM, COARSEST_WIRES_MM)
            val step = 2.0.pow(floor(log2(mm.toDouble()))).toFloat()
            return floatArrayOf(step, (2f - mm / step).coerceIn(0f, 1f))
        }

        /** from where the light falls onto the lines of a job, as the viewer sees it: as onto the bodies (see the shader) */
        private val LIGHT = floatArrayOf(-0.50f, 0.58f, 0.64f)
    }
}
