package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import io.github.madtreasures.slicy.core.ObjectMesh
import io.github.madtreasures.slicy.engine.Bed
import io.github.madtreasures.slicy.engine.Scene
import io.github.madtreasures.slicy.engine.ToolpathData
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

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
    val dark: Boolean = true,
)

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

    private class Program(val id: Int) {
        fun uniform(name: String): Int = GLES30.glGetUniformLocation(id, name)
    }

    private class GpuMesh(val vertexBuffer: Int, val indexBuffer: Int, val mesh: ObjectMesh)

    private var width = 1
    private var height = 1
    private var ready = false
    private var failed = false

    private var meshProgram: Program? = null
    private var meshMvp = -1
    private var meshMv = -1
    private var meshColor = -1
    private var flatProgram: Program? = null
    private var flatMvp = -1
    private var flatColor = -1
    private var pathProgram: Program? = null
    private var pathMvp = -1
    private var pathColors = -1
    private var pathByFilament = -1
    private var pathZScale = -1

    private val gpuMeshes = HashMap<Long, GpuMesh>()
    private var bedBuffer = 0
    private var bedGeometry: BedGeometry? = null
    private var bedSource: Bed? = null
    private var cubeBuffer = 0
    private var cubeLineBuffer = 0

    private var pathPositions = 0
    private var pathRoles = 0
    private var pathFilaments = 0
    private var pathIndices = 0
    private var pathSerial = -1L
    private var pathSource: ToolpathData? = null
    private var lineWidth = 1f
    private val colorTable = FloatArray(64 * 4)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: whatever was uploaded before is gone.
        gpuMeshes.clear()
        bedBuffer = 0
        bedGeometry = null
        bedSource = null
        pathPositions = 0
        pathRoles = 0
        pathFilaments = 0
        pathIndices = 0
        pathSerial = -1
        pathSource = null
        ready = false
        try {
            meshProgram = link(Shaders.MESH_VERTEX, Shaders.MESH_FRAGMENT).also {
                meshMvp = it.uniform("u_mvp")
                meshMv = it.uniform("u_mv")
                meshColor = it.uniform("u_color")
            }
            flatProgram = link(Shaders.FLAT_VERTEX, Shaders.FLAT_FRAGMENT).also {
                flatMvp = it.uniform("u_mvp")
                flatColor = it.uniform("u_color")
            }
            pathProgram = link(Shaders.PATH_VERTEX, Shaders.PATH_FRAGMENT).also {
                pathMvp = it.uniform("u_mvp")
                pathColors = it.uniform("u_colors")
                pathByFilament = it.uniform("u_by_filament")
                pathZScale = it.uniform("u_z_scale")
            }
            val buffers = IntArray(2)
            GLES30.glGenBuffers(2, buffers, 0)
            cubeBuffer = buffers[0]
            cubeLineBuffer = buffers[1]
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cubeBuffer)
            uploadFloats(GLES30.GL_ARRAY_BUFFER, CUBE_TRIANGLES)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cubeLineBuffer)
            uploadFloats(GLES30.GL_ARRAY_BUFFER, CUBE_LINES)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

            val range = FloatArray(2)
            GLES30.glGetFloatv(GLES30.GL_ALIASED_LINE_WIDTH_RANGE, range, 0)
            lineWidth = 2f.coerceAtMost(range[1].coerceAtLeast(1f))

            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glDepthFunc(GLES30.GL_LEQUAL)
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            ready = true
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
        val theme = if (input.dark) Palette.dark else Palette.light
        GLES30.glClearColor(Palette.red(theme.background), Palette.green(theme.background), Palette.blue(theme.background), 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (!ready || failed) return
        try {
            draw(input, theme)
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

    private fun draw(input: RenderInput, theme: Palette.Theme) {
        val camera = this.camera
        val view = camera.view()
        val projection = camera.projection(width.toFloat() / height.toFloat())
        val viewProjection = Mat4.multiply(projection, view)

        syncBed(input.scene.bed)
        syncMeshes(input.meshes)
        syncPaths(input)

        drawBed(viewProjection, theme)
        if (input.preview) {
            drawPaths(input, viewProjection)
        } else {
            drawObjects(input, view, projection, theme)
            drawSelection(input, viewProjection)
            drawTower(input, view, projection, theme)
        }
    }

    private fun color(location: Int, argb: Int, alpha: Float = 1f) {
        GLES30.glUniform4f(location, Palette.red(argb), Palette.green(argb), Palette.blue(argb), alpha)
    }

    private fun drawBed(viewProjection: FloatArray, theme: Palette.Theme) {
        val geometry = bedGeometry ?: return
        val program = flatProgram ?: return
        GLES30.glUseProgram(program.id)
        GLES30.glUniformMatrix4fv(flatMvp, 1, false, viewProjection, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bedBuffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)

        // The plate is pushed back a little so that what lies on it stays visible.
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(1f, 2f)
        color(flatColor, theme.plate)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, geometry.plate.first, geometry.plate.count)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)

        GLES30.glLineWidth(1f)
        color(flatColor, theme.gridMinor)
        GLES30.glDrawArrays(GLES30.GL_LINES, geometry.minorGrid.first, geometry.minorGrid.count)
        color(flatColor, theme.gridMajor)
        GLES30.glDrawArrays(GLES30.GL_LINES, geometry.majorGrid.first, geometry.majorGrid.count)
        GLES30.glLineWidth(lineWidth)
        color(flatColor, theme.border)
        GLES30.glDrawArrays(GLES30.GL_LINES, geometry.border.first, geometry.border.count)
        if (geometry.leftLimit.count > 0) {
            color(flatColor, Palette.LEFT_NOZZLE)
            GLES30.glDrawArrays(GLES30.GL_LINES, geometry.leftLimit.first, geometry.leftLimit.count)
        }
        if (geometry.rightLimit.count > 0) {
            color(flatColor, Palette.RIGHT_NOZZLE)
            GLES30.glDrawArrays(GLES30.GL_LINES, geometry.rightLimit.first, geometry.rightLimit.count)
        }
        GLES30.glLineWidth(1f)
        if (geometry.exclude.count > 0) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            color(flatColor, Palette.OUTSIDE, 0.25f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, geometry.exclude.first, geometry.exclude.count)
            GLES30.glDisable(GLES30.GL_BLEND)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawObjects(input: RenderInput, view: FloatArray, projection: FloatArray, theme: Palette.Theme) {
        val program = meshProgram ?: return
        val drag = this.drag
        GLES30.glUseProgram(program.id)
        GLES30.glEnableVertexAttribArray(0)
        for ((index, obj) in input.scene.objects.withIndex()) {
            val gpu = input.meshes.getOrNull(index)?.let { gpuMeshes[it.id] } ?: continue
            val data = gpu.mesh.data
            if (data.indices.isEmpty()) continue
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gpu.vertexBuffer)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, gpu.indexBuffer)
            for (instance in obj.instances) {
                var model = instance.matrix
                if (drag != null && drag.objectIndex == index && drag.instanceIndex == instance.index) {
                    model = Mat4.multiply(Mat4.translation(drag.dx, drag.dy, 0f), model)
                }
                val modelView = Mat4.multiply(view, model)
                GLES30.glUniformMatrix4fv(meshMv, 1, false, modelView, 0)
                GLES30.glUniformMatrix4fv(meshMvp, 1, false, Mat4.multiply(projection, modelView), 0)
                val selected = index == input.selectedObject
                for (part in 0 until data.partCount) {
                    var argb = input.filamentColors.getOrElse(data.partFilament(part) - 1) { DEFAULT_OBJECT_COLOR }
                    // very dark and very light filaments would lose all shading
                    argb = Palette.mix(argb, 0xFF808080.toInt(), 0.12f)
                    if (!instance.inside) argb = Palette.mix(argb, Palette.OUTSIDE, 0.65f)
                    if (selected) argb = Palette.mix(argb, 0xFFFFFFFF.toInt(), 0.22f)
                    color(meshColor, argb)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, data.partIndexCount(part), GLES30.GL_UNSIGNED_INT, data.partFirstIndex(part) * 4)
                }
            }
        }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** A box of lines around the selected copy. */
    private fun drawSelection(input: RenderInput, viewProjection: FloatArray) {
        val obj = input.scene.objects.getOrNull(input.selectedObject) ?: return
        val program = flatProgram ?: return
        val drag = this.drag
        GLES30.glUseProgram(program.id)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cubeLineBuffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glLineWidth(lineWidth)
        for (instance in obj.instances) {
            val chosen = instance.index == input.selectedInstance || obj.instances.size == 1
            var dx = 0f
            var dy = 0f
            if (drag != null && drag.objectIndex == input.selectedObject && drag.instanceIndex == instance.index) {
                dx = drag.dx
                dy = drag.dy
            }
            val box = Mat4.box(
                instance.min.x.toFloat() + dx - MARGIN,
                instance.min.y.toFloat() + dy - MARGIN,
                instance.min.z.toFloat(),
                (instance.max.x - instance.min.x).toFloat() + 2 * MARGIN,
                (instance.max.y - instance.min.y).toFloat() + 2 * MARGIN,
                (instance.max.z - instance.min.z).toFloat() + MARGIN,
            )
            GLES30.glUniformMatrix4fv(flatMvp, 1, false, Mat4.multiply(viewProjection, box), 0)
            color(flatColor, if (instance.inside) Palette.SELECTION else Palette.OUTSIDE, if (chosen) 1f else 0.45f)
            if (!chosen) {
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            }
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, CUBE_LINES.size / 3)
            if (!chosen) GLES30.glDisable(GLES30.GL_BLEND)
        }
        GLES30.glLineWidth(1f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** The place that the prime tower of a print with several filaments will take. */
    private fun drawTower(input: RenderInput, view: FloatArray, projection: FloatArray, theme: Palette.Theme) {
        val tower = input.scene.wipeTower ?: return
        val program = meshProgram ?: return
        GLES30.glUseProgram(program.id)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cubeBuffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        val box = Mat4.box(
            tower.x.toFloat(),
            tower.y.toFloat(),
            0f,
            tower.width.toFloat(),
            tower.depth.toFloat(),
            tower.height.toFloat().coerceAtLeast(1f),
        )
        val modelView = Mat4.multiply(view, box)
        GLES30.glUniformMatrix4fv(meshMv, 1, false, modelView, 0)
        GLES30.glUniformMatrix4fv(meshMvp, 1, false, Mat4.multiply(projection, modelView), 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        color(meshColor, theme.tower, 0.45f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, CUBE_TRIANGLES.size / 3)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawPaths(input: RenderInput, viewProjection: FloatArray) {
        val paths = pathSource ?: return
        val program = pathProgram ?: return
        if (pathIndices == 0 || paths.layerCount == 0) return
        val layers = input.visibleLayers.coerceIn(0, paths.layerCount)
        if (layers == 0) return
        val count = paths.layerIndexEnd[layers - 1].coerceIn(0, paths.indices.size)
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
        GLES30.glUseProgram(program.id)
        GLES30.glUniformMatrix4fv(pathMvp, 1, false, viewProjection, 0)
        GLES30.glUniform4fv(pathColors, 64, colorTable, 0)
        GLES30.glUniform1f(pathByFilament, if (input.colorByFilament) 1f else 0f)
        val top = paths.layerZ[paths.layerCount - 1]
        GLES30.glUniform1f(pathZScale, if (top > 0f) 1f / top else 0f)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pathPositions)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pathRoles)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_UNSIGNED_BYTE, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pathFilaments)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_UNSIGNED_BYTE, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, pathIndices)

        GLES30.glEnable(GLES30.GL_PRIMITIVE_RESTART_FIXED_INDEX)
        GLES30.glLineWidth(lineWidth)
        GLES30.glDrawElements(GLES30.GL_LINE_STRIP, count, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glLineWidth(1f)
        GLES30.glDisable(GLES30.GL_PRIMITIVE_RESTART_FIXED_INDEX)

        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    // --- uploading ------------------------------------------------------------------------------

    private fun syncBed(bed: Bed) {
        if (bedSource == bed && bedBuffer != 0) return
        val geometry = BedGeometry(bed)
        if (bedBuffer == 0) bedBuffer = newBuffer()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bedBuffer)
        uploadFloats(GLES30.GL_ARRAY_BUFFER, geometry.vertices)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        bedGeometry = geometry
        bedSource = bed
    }

    private fun syncMeshes(meshes: List<ObjectMesh>) {
        if (gpuMeshes.isNotEmpty()) {
            val wanted = HashSet<Long>(meshes.size * 2)
            for (mesh in meshes) wanted.add(mesh.id)
            val iterator = gpuMeshes.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in wanted) {
                    GLES30.glDeleteBuffers(2, intArrayOf(entry.value.vertexBuffer, entry.value.indexBuffer), 0)
                    iterator.remove()
                }
            }
        }
        for (mesh in meshes) {
            if (gpuMeshes.containsKey(mesh.id)) continue
            val vertexBuffer = newBuffer()
            val indexBuffer = newBuffer()
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBuffer)
            uploadFloats(GLES30.GL_ARRAY_BUFFER, mesh.data.positions)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBuffer)
            uploadInts(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.data.indices)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
            gpuMeshes[mesh.id] = GpuMesh(vertexBuffer, indexBuffer, mesh)
        }
    }

    private fun syncPaths(input: RenderInput) {
        val paths = input.toolpaths
        if (paths == null) {
            if (pathIndices != 0) {
                GLES30.glDeleteBuffers(4, intArrayOf(pathPositions, pathRoles, pathFilaments, pathIndices), 0)
                pathPositions = 0
                pathRoles = 0
                pathFilaments = 0
                pathIndices = 0
            }
            pathSource = null
            pathSerial = -1
            return
        }
        if (pathIndices != 0 && pathSerial == input.toolpathSerial && pathSource === paths) return
        if (pathIndices == 0) {
            pathPositions = newBuffer()
            pathRoles = newBuffer()
            pathFilaments = newBuffer()
            pathIndices = newBuffer()
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pathPositions)
        uploadFloats(GLES30.GL_ARRAY_BUFFER, paths.positions)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pathRoles)
        uploadBytes(GLES30.GL_ARRAY_BUFFER, paths.roles)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pathFilaments)
        uploadBytes(GLES30.GL_ARRAY_BUFFER, paths.filaments)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, pathIndices)
        uploadInts(GLES30.GL_ELEMENT_ARRAY_BUFFER, paths.indices)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        pathSource = paths
        pathSerial = input.toolpathSerial
    }

    private fun newBuffer(): Int {
        val id = IntArray(1)
        GLES30.glGenBuffers(1, id, 0)
        if (id[0] == 0) throw IllegalStateException("glGenBuffers failed")
        return id[0]
    }

    // The arrays are handed over as they are; only if a device insists on it, a copy outside the Java heap is made.

    private fun uploadFloats(target: Int, data: FloatArray) {
        val bytes = data.size * 4
        try {
            GLES30.glBufferData(target, bytes, FloatBuffer.wrap(data), GLES30.GL_STATIC_DRAW)
        } catch (e: IllegalArgumentException) {
            val copy = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            copy.asFloatBuffer().put(data)
            GLES30.glBufferData(target, bytes, copy, GLES30.GL_STATIC_DRAW)
        }
    }

    private fun uploadInts(target: Int, data: IntArray) {
        val bytes = data.size * 4
        try {
            GLES30.glBufferData(target, bytes, IntBuffer.wrap(data), GLES30.GL_STATIC_DRAW)
        } catch (e: IllegalArgumentException) {
            val copy = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            copy.asIntBuffer().put(data)
            GLES30.glBufferData(target, bytes, copy, GLES30.GL_STATIC_DRAW)
        }
    }

    private fun uploadBytes(target: Int, data: ByteArray) {
        try {
            GLES30.glBufferData(target, data.size, ByteBuffer.wrap(data), GLES30.GL_STATIC_DRAW)
        } catch (e: IllegalArgumentException) {
            val copy = ByteBuffer.allocateDirect(data.size)
            copy.put(data)
            copy.position(0)
            GLES30.glBufferData(target, data.size, copy, GLES30.GL_STATIC_DRAW)
        }
    }

    // --- programs -------------------------------------------------------------------------------

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) throw IllegalStateException("glCreateShader failed")
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Shader: $log")
        }
        return shader
    }

    private fun link(vertexSource: String, fragmentSource: String): Program {
        val vertex = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fragment = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        if (program == 0) throw IllegalStateException("glCreateProgram failed")
        GLES30.glAttachShader(program, vertex)
        GLES30.glAttachShader(program, fragment)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vertex)
        GLES30.glDeleteShader(fragment)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("Program: $log")
        }
        return Program(program)
    }

    private companion object {
        const val DEFAULT_OBJECT_COLOR = 0xFF9AA5A0.toInt()
        const val MARGIN = 0.6f

        /** The cube from 0 to 1 as 12 triangles. */
        val CUBE_TRIANGLES: FloatArray = run {
            val corners = arrayOf(
                floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 0f, 0f), floatArrayOf(1f, 1f, 0f), floatArrayOf(0f, 1f, 0f),
                floatArrayOf(0f, 0f, 1f), floatArrayOf(1f, 0f, 1f), floatArrayOf(1f, 1f, 1f), floatArrayOf(0f, 1f, 1f),
            )
            val faces = intArrayOf(
                0, 2, 1, 0, 3, 2, // bottom
                4, 5, 6, 4, 6, 7, // top
                0, 1, 5, 0, 5, 4, // front
                1, 2, 6, 1, 6, 5, // right
                2, 3, 7, 2, 7, 6, // back
                3, 0, 4, 3, 4, 7, // left
            )
            FloatArray(faces.size * 3) { i -> corners[faces[i / 3]][i % 3] }
        }

        /** Its 12 edges as lines. */
        val CUBE_LINES: FloatArray = run {
            val corners = arrayOf(
                floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 0f, 0f), floatArrayOf(1f, 1f, 0f), floatArrayOf(0f, 1f, 0f),
                floatArrayOf(0f, 0f, 1f), floatArrayOf(1f, 0f, 1f), floatArrayOf(1f, 1f, 1f), floatArrayOf(0f, 1f, 1f),
            )
            val edges = intArrayOf(0, 1, 1, 2, 2, 3, 3, 0, 4, 5, 5, 6, 6, 7, 7, 4, 0, 4, 1, 5, 2, 6, 3, 7)
            FloatArray(edges.size * 3) { i -> corners[edges[i / 3]][i % 3] }
        }
    }
}
