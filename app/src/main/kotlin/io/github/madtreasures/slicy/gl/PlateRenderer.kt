package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.ToolpathData
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min

/** Everything the 3D view shows, as one unchangeable value. */
class RenderInput(
    val scene: Scene = Scene.EMPTY,
    val meshes: List<ObjectMesh> = emptyList(),
    /** ARGB colour of each filament of the project */
    val filamentColors: IntArray = IntArray(0),
    val selectedObject: Int = -1,
    val selectedInstance: Int = 0,
    /** show the tool paths instead of the objects */
    val preview: Boolean = false,
    val toolpaths: ToolpathData? = null,
    /** changes when [toolpaths] are those of another slicing run */
    val toolpathSerial: Long = 0,
    /** number of layers to show, from the bottom */
    val visibleLayers: Int = Int.MAX_VALUE,
    val colorByFilament: Boolean = false,
    /** kinds of line that are not shown */
    val hiddenRoles: Set<Int> = emptySet(),
    /** without effect: the view is dark, as the whole app is */
    val dark: Boolean = true,
    /** ARGB colour of the screen around the view, which the view starts from */
    val background: Int = Palette.BACKGROUND,
    /** The open painting session, including strokes not yet applied to the object. */
    val paint: Painting? = null,
) {
    // Plate coordinates overlap. Drawing, shadows, selection and picking must all see
    // exactly the same copies, keeping the engine's original object and instance indices.
    // The engine's painting rays test just the active copy. Keep other geometry out of its way.
    internal val visibleCopies = scene.objects.mapIndexed { index, obj ->
        when {
            paint != null && paint.session.objectIndex != index -> emptyList()
            paint != null -> obj.instances.filter { it.plate == scene.currentPlate && it.index == paint.instanceIndex }
            scene.plates.size <= 1 -> obj.instances
            else -> obj.instances.filter { it.plate == scene.currentPlate }
        }
    }
    internal val visibleMeshes = if (paint == null && scene.plates.size <= 1) meshes else meshes.filterIndexed { index, _ ->
        !visibleCopies.getOrNull(index).isNullOrEmpty()
    }
    internal val visibleTower = if (paint == null) scene.wipeTower else null
}

/** An object that follows the finger, before the engine knows about its new place. */
class DragOffset(val objectIndex: Int, val instanceIndex: Int, val dx: Float, val dy: Float)

/**
 * Draws the plate, the objects on it and the tool paths. All methods except the setters of the
 * volatile properties run on the GL thread.
 */
class PlateRenderer : GLSurfaceView.Renderer {
    @Volatile
    var input: RenderInput = RenderInput()

    @Volatile
    var camera: Camera = Camera.fit(0f, 0f, 350f, 320f, 1f)

    @Volatile
    var drag: DragOffset? = null

    /** Called once (on the GL thread) if this device cannot draw the view. */
    @Volatile
    var onFailure: ((String) -> Unit)? = null

    /** Pixels per dp of the screen, so that lines are as wide on every screen. */
    @Volatile
    internal var density = 1f

    /**
     * By the id of a mesh: the edges among which the outline of that object is found when it is
     * selected (see [MeshEdges.outline]). Without them a selected object has no outline, only
     * the light on the plate around it.
     */
    @Volatile
    internal var outlines: Map<Long, FloatArray> = emptyMap()

    private class Outline(val source: FloatArray, val lines: LineSet)

    /** How many outlines OpenGL holds (for the tests; on the GL thread). */
    internal val outlinesHeld: Int get() = outlineSets.size

    /** Upload counters and visible paint for the GL rig, read on the GL thread. */
    internal var meshUploads = 0
        private set
    internal var paintUploads = 0
        private set
    internal val paintChunksHeld: Int get() = paintRenderer.chunksHeld
    internal var paintCursorVisible = false
        private set

    private var width = 1
    private var height = 1
    private var failed = false

    private var stage: Stage? = null
    private var meshProgram: Program? = null
    private var pathProgram: Program? = null
    private var paintRenderer = PaintRenderer()
    private var cube: Corners? = null
    private var cubeEdges: LineSet? = null
    private val bodies = HashMap<Long, Body>()
    private val outlineSets = HashMap<Long, Outline>()
    private var paths: PathSet? = null
    private var pathSerial = -1L
    private var widestLine = 1f

    /** whether the surface can remember where an object was drawn (not every device offers that with smoothed edges) */
    private var hasStencil = false
    private val colorTable = FloatArray(64 * 4)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: whatever was uploaded before is gone.
        stage = null
        meshProgram = null
        pathProgram = null
        paintRenderer = PaintRenderer()
        paintCursorVisible = false
        cube = null
        cubeEdges = null
        bodies.clear()
        outlineSets.clear()
        paths = null
        pathSerial = -1
        try {
            val stage = Stage()
            meshProgram = Program(Shaders.BODY_VERTEX, Shaders.MESH_FRAGMENT)
            pathProgram = Program(Shaders.PATH_VERTEX, Shaders.PATH_FRAGMENT)
            cube = Corners(CUBE_TRIANGLES)
            cubeEdges = LineSet(stage.quad, CUBE_EDGES)
            val range = FloatArray(2)
            GLES30.glGetFloatv(GLES30.GL_ALIASED_LINE_WIDTH_RANGE, range, 0)
            widestLine = range[1].coerceAtLeast(1f)
            val bits = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_STENCIL_BITS, bits, 0)
            hasStencil = bits[0] > 0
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
        val input = this.input
        GLES30.glClearColor(Palette.red(input.background), Palette.green(input.background), Palette.blue(input.background), 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT or GLES30.GL_STENCIL_BUFFER_BIT)
        val stage = this.stage
        if (stage == null || failed) return
        try {
            draw(stage, input)
        } catch (e: Throwable) {
            fail(e)
        }
    }

    private fun fail(e: Throwable) {
        if (failed) return
        failed = true
        onFailure?.invoke(e.message ?: e.javaClass.simpleName)
    }

    // --- drawing --------------------------------------------------------------------------------

    private fun draw(stage: Stage, input: RenderInput) {
        stage.look(camera, width, height, density)
        syncMeshes(input.visibleMeshes, outlines)
        syncPaths(input)
        paintUploads += paintRenderer.sync(input)
        paintCursorVisible = false

        val bed = input.scene.bed
        val middle = stage.project(bed.center.x.toFloat(), bed.center.y.toFloat(), 0f)
        stage.backdrop(middle[0] * 0.5f, middle[1] * 0.5f, 1f, Palette.BLUE, 0.10f, Palette.PURPLE, 0.10f)
        // The underside must be reachable when painting support and seam marks.
        val showPlate = input.paint == null || stage.eye[2] > 0f
        if (showPlate) {
            stage.plate(bed)
            stage.marks()
        }
        if (input.preview) {
            drawPaths(stage, input)
        } else {
            if (showPlate) drawShadows(stage, input)
            drawObjects(stage, input)
            drawSelection(stage, input)
            if (showPlate) drawTower(stage, input)
            paintCursorVisible = paintRenderer.drawCursor(stage, input)
        }
    }

    private val shift = FloatArray(2)

    /** Fills [shift] with the way (mm) by which the finger has moved a copy of an object. */
    private fun findShift(objectIndex: Int, instanceIndex: Int) {
        val drag = this.drag
        if (drag != null && drag.objectIndex == objectIndex && drag.instanceIndex == instanceIndex) {
            shift[0] = drag.dx
            shift[1] = drag.dy
        } else {
            shift[0] = 0f
            shift[1] = 0f
        }
    }

    /** Under every object the plate is a little darker; around the selected one, and around one that does not fit, it is lit. */
    private fun drawShadows(stage: Stage, input: RenderInput) {
        GLES30.glDepthMask(false)
        for ((index, copies) in input.visibleCopies.withIndex()) {
            val selected = index == input.selectedObject
            for (instance in copies) {
                findShift(index, instance.index)
                val minX = instance.min.x.toFloat() + shift[0]
                val minY = instance.min.y.toFloat() + shift[1]
                val maxX = instance.max.x.toFloat() + shift[0]
                val maxY = instance.max.y.toFloat() + shift[1]
                val smaller = min(maxX - minX, maxY - minY)
                Gl.blendOver()
                stage.spot(minX, minY, maxX, maxY, (0.22f * smaller).coerceIn(2f, 9f), 0xFF000000.toInt(), 0.55f, ring = false)
                if (selected || !instance.inside) {
                    val chosen = selected && (instance.index == input.selectedInstance || copies.size == 1)
                    Gl.blendLight()
                    stage.spot(
                        minX, minY, maxX, maxY, (0.3f * smaller).coerceIn(4f, 14f),
                        if (instance.inside) Palette.SELECTION else Palette.OUTSIDE, if (chosen) 0.5f else 0.24f, ring = true,
                    )
                }
            }
        }
        Gl.blendOff()
        GLES30.glDepthMask(true)
    }

    private fun drawObjects(stage: Stage, input: RenderInput) {
        val program = meshProgram ?: return
        program.use()
        program.set("u_up", stage.up[0], stage.up[1], stage.up[2])
        for ((index, copies) in input.visibleCopies.withIndex()) {
            if (copies.isEmpty()) continue
            val mesh = input.meshes.getOrNull(index) ?: continue
            val body = bodies[mesh.id] ?: continue
            val data = mesh.data
            if (data.indices.isEmpty()) continue
            val selected = index == input.selectedObject
            if (selected && hasStencil) {
                // where the selected object is seen is remembered: its outline is drawn around that, not across it
                GLES30.glEnable(GLES30.GL_STENCIL_TEST)
                GLES30.glStencilFunc(GLES30.GL_ALWAYS, 1, 0xFF)
                GLES30.glStencilOp(GLES30.GL_KEEP, GLES30.GL_KEEP, GLES30.GL_REPLACE)
            }
            for (instance in copies) {
                findShift(index, instance.index)
                var model = instance.matrix
                if (shift[0] != 0f || shift[1] != 0f) model = Mat4.multiply(Mat4.translation(shift[0], shift[1], 0f), model)
                val modelView = Mat4.multiply(stage.view, model)
                program.matrix("u_model", model)
                program.matrix("u_mv", modelView)
                program.matrix("u_mvp", Mat4.multiply(stage.projection, modelView))
                val chosen = selected && (instance.index == input.selectedInstance || copies.size == 1)
                program.set("u_glow", if (!selected || !instance.inside) 0f else if (chosen) 1f else 0.4f)
                for (part in 0 until data.partCount) {
                    var argb = input.filamentColors.getOrElse(data.partFilament(part) - 1) { DEFAULT_OBJECT_COLOR }
                    // very dark and very light filaments would lose all shading
                    argb = Palette.mix(argb, 0xFF808080.toInt(), 0.12f)
                    if (!instance.inside) argb = Palette.mix(argb, Palette.OUTSIDE, 0.78f)
                    program.rgba("u_color", argb)
                    body.draw(data.partFirstIndex(part), data.partIndexCount(part))
                }
                paintRenderer.draw(mesh.id, program, input.filamentColors)
            }
            if (selected && hasStencil) GLES30.glDisable(GLES30.GL_STENCIL_TEST)
        }
    }

    /** A line of light around every copy of the selected object: bright around the chosen one. */
    private fun drawSelection(stage: Stage, input: RenderInput) {
        val copies = input.visibleCopies.getOrNull(input.selectedObject) ?: return
        if (copies.isEmpty()) return
        val mesh = input.meshes.getOrNull(input.selectedObject) ?: return
        val lines = outline(stage, mesh.id) ?: return
        Gl.blendLight()
        GLES30.glDepthMask(false)
        if (hasStencil) {
            GLES30.glEnable(GLES30.GL_STENCIL_TEST)
            GLES30.glStencilFunc(GLES30.GL_NOTEQUAL, 1, 0xFF)
            GLES30.glStencilOp(GLES30.GL_KEEP, GLES30.GL_KEEP, GLES30.GL_KEEP)
        }
        for (instance in copies) {
            findShift(input.selectedObject, instance.index)
            var model = instance.matrix
            if (shift[0] != 0f || shift[1] != 0f) model = Mat4.multiply(Mat4.translation(shift[0], shift[1], 0f), model)
            val chosen = instance.index == input.selectedInstance || copies.size == 1
            stage.lines(
                lines, if (instance.inside) Palette.SELECTION else Palette.OUTSIDE,
                core = 1.3f, reach = 6.5f, glow = 0.4f, strength = if (chosen) 1f else 0.4f, model = model, mode = 2, bias = 0.4f,
            )
        }
        if (hasStencil) GLES30.glDisable(GLES30.GL_STENCIL_TEST)
        GLES30.glDepthMask(true)
        Gl.blendOff()
    }

    private fun outline(stage: Stage, id: Long): LineSet? {
        val source = outlines[id]
        val known = outlineSets[id]
        if (known != null && known.source === source) return known.lines
        known?.lines?.delete()
        outlineSets.remove(id)
        if (source == null || source.isEmpty()) return null
        val made = Outline(source, LineSet(stage.quad, source))
        outlineSets[id] = made
        return made.lines
    }

    /** The place that the prime tower of a print with several filaments will take. */
    private fun drawTower(stage: Stage, input: RenderInput) {
        val tower = input.visibleTower ?: return
        val program = meshProgram ?: return
        val box = Mat4.box(
            tower.x.toFloat(),
            tower.y.toFloat(),
            0f,
            tower.width.toFloat(),
            tower.depth.toFloat(),
            tower.height.toFloat().coerceAtLeast(1f),
        )
        val modelView = Mat4.multiply(stage.view, box)
        program.use()
        program.set("u_up", stage.up[0], stage.up[1], stage.up[2])
        program.matrix("u_model", box)
        program.matrix("u_mv", modelView)
        program.matrix("u_mvp", Mat4.multiply(stage.projection, modelView))
        program.set("u_glow", 0f)
        program.rgba("u_color", Palette.dark.tower, 0.2f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        cube?.draw()
        Gl.blendLight()
        stage.lines(cubeEdges, Palette.dark.tower, core = 0.7f, reach = 5f, glow = 0.3f, strength = 0.8f, model = box, bias = 0.3f)
        GLES30.glDepthMask(true)
        Gl.blendOff()
    }

    private fun drawPaths(stage: Stage, input: RenderInput) {
        val set = paths ?: return
        val program = pathProgram ?: return
        val data = set.source
        if (data.layerCount == 0) return
        val layers = input.visibleLayers.coerceIn(0, data.layerCount)
        if (layers == 0) return
        val count = data.layerIndexEnd[layers - 1].coerceIn(0, data.indices.size)
        if (count == 0) return

        for (i in 0 until 32) {
            val role = Palette.role(i)
            colorTable[i * 4] = Palette.red(role)
            colorTable[i * 4 + 1] = Palette.green(role)
            colorTable[i * 4 + 2] = Palette.blue(role)
            colorTable[i * 4 + 3] = if (i in input.hiddenRoles) 0f else 1f
            val filament = input.filamentColors.getOrElse(i) { DEFAULT_OBJECT_COLOR }
            colorTable[(32 + i) * 4] = Palette.red(filament)
            colorTable[(32 + i) * 4 + 1] = Palette.green(filament)
            colorTable[(32 + i) * 4 + 2] = Palette.blue(filament)
            colorTable[(32 + i) * 4 + 3] = 1f
        }
        program.use()
        program.matrix("u_mvp", stage.viewProjection)
        program.colors("u_colors", 64, colorTable)
        program.set("u_by_filament", if (input.colorByFilament) 1f else 0f)
        val top = data.layerZ[data.layerCount - 1]
        program.set("u_z_scale", if (top > 0f) 1f / top else 0f)
        set.draw(0, count, (0.8f * density).coerceIn(1f, widestLine))
    }

    // --- uploading ------------------------------------------------------------------------------

    private fun syncMeshes(meshes: List<ObjectMesh>, outlines: Map<Long, FloatArray>) {
        if (bodies.isNotEmpty() || outlineSets.isNotEmpty()) {
            val wanted = HashSet<Long>(meshes.size * 2)
            for (mesh in meshes) wanted.add(mesh.id)
            val iterator = bodies.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in wanted) {
                    entry.value.delete()
                    iterator.remove()
                }
            }
            // an outline that the view no longer keeps goes from the GPU as well
            val outlineIterator = outlineSets.entries.iterator()
            while (outlineIterator.hasNext()) {
                val entry = outlineIterator.next()
                if (entry.key !in wanted || outlines[entry.key] !== entry.value.source) {
                    entry.value.lines.delete()
                    outlineIterator.remove()
                }
            }
        }
        for (mesh in meshes) {
            if (!bodies.containsKey(mesh.id)) {
                bodies[mesh.id] = Body(mesh.data.positions, mesh.data.indices)
                meshUploads++
            }
        }
    }

    private fun syncPaths(input: RenderInput) {
        val wanted = input.toolpaths
        val known = paths
        if (wanted == null) {
            known?.delete()
            paths = null
            pathSerial = -1
            return
        }
        if (known != null && pathSerial == input.toolpathSerial && known.source === wanted) return
        known?.delete()
        paths = null
        paths = PathSet(wanted)
        pathSerial = input.toolpathSerial
    }

    private companion object {
        const val DEFAULT_OBJECT_COLOR = 0xFF9AA5A0.toInt()

        private val CUBE_CORNERS = arrayOf(
            floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 0f, 0f), floatArrayOf(1f, 1f, 0f), floatArrayOf(0f, 1f, 0f),
            floatArrayOf(0f, 0f, 1f), floatArrayOf(1f, 0f, 1f), floatArrayOf(1f, 1f, 1f), floatArrayOf(0f, 1f, 1f),
        )

        /** The cube from 0 to 1 as 12 triangles. */
        val CUBE_TRIANGLES: FloatArray = run {
            val faces = intArrayOf(
                0, 2, 1, 0, 3, 2, // bottom
                4, 5, 6, 4, 6, 7, // top
                0, 1, 5, 0, 5, 4, // front
                1, 2, 6, 1, 6, 5, // right
                2, 3, 7, 2, 7, 6, // back
                3, 0, 4, 3, 4, 7, // left
            )
            FloatArray(faces.size * 3) { i -> CUBE_CORNERS[faces[i / 3]][i % 3] }
        }

        /** Its 12 edges as lines without faces beside them (see MeshEdges for the form). */
        val CUBE_EDGES: FloatArray = run {
            val edges = intArrayOf(0, 1, 1, 2, 2, 3, 3, 0, 4, 5, 5, 6, 6, 7, 7, 4, 0, 4, 1, 5, 2, 6, 3, 7)
            val out = FloatArray(edges.size / 2 * MeshEdges.STRIDE)
            for (line in 0 until edges.size / 2) {
                val from = CUBE_CORNERS[edges[line * 2]]
                val to = CUBE_CORNERS[edges[line * 2 + 1]]
                for (part in 0 until 4) (if (part == 1) to else from).copyInto(out, line * MeshEdges.STRIDE + part * 3)
            }
            out
        }
    }
}
