package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import io.github.madtreasures.slicy.engine.ToolpathData
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

// The building blocks of the 3D views: programs, and the things they draw. All of it belongs to one
// OpenGL context and is used on the GL thread only; after the context is lost it is simply dropped.

/** Small steps that every part of the drawing code needs. */
internal object Gl {
    fun buffer(): Int {
        val id = IntArray(1)
        GLES30.glGenBuffers(1, id, 0)
        if (id[0] == 0) throw IllegalStateException("glGenBuffers failed")
        return id[0]
    }

    fun vertexArray(): Int {
        val id = IntArray(1)
        GLES30.glGenVertexArrays(1, id, 0)
        if (id[0] == 0) throw IllegalStateException("glGenVertexArrays failed")
        return id[0]
    }

    fun deleteBuffers(vararg ids: Int) = GLES30.glDeleteBuffers(ids.size, ids, 0)

    fun deleteVertexArray(id: Int) = GLES30.glDeleteVertexArrays(1, intArrayOf(id), 0)

    // The arrays are handed over as they are; only if a device insists on it, a copy outside the Java heap is made.

    fun floats(target: Int, data: FloatArray) {
        val bytes = data.size * 4
        try {
            GLES30.glBufferData(target, bytes, FloatBuffer.wrap(data), GLES30.GL_STATIC_DRAW)
        } catch (e: IllegalArgumentException) {
            val copy = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            copy.asFloatBuffer().put(data)
            GLES30.glBufferData(target, bytes, copy, GLES30.GL_STATIC_DRAW)
        }
    }

    fun ints(target: Int, data: IntArray) {
        val bytes = data.size * 4
        try {
            GLES30.glBufferData(target, bytes, IntBuffer.wrap(data), GLES30.GL_STATIC_DRAW)
        } catch (e: IllegalArgumentException) {
            val copy = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
            copy.asIntBuffer().put(data)
            GLES30.glBufferData(target, bytes, copy, GLES30.GL_STATIC_DRAW)
        }
    }

    fun bytes(target: Int, data: ByteArray) {
        try {
            GLES30.glBufferData(target, data.size, ByteBuffer.wrap(data), GLES30.GL_STATIC_DRAW)
        } catch (e: IllegalArgumentException) {
            val copy = ByteBuffer.allocateDirect(data.size)
            copy.put(data)
            copy.position(0)
            GLES30.glBufferData(target, data.size, copy, GLES30.GL_STATIC_DRAW)
        }
    }

    /** What is drawn from now on is laid over the picture; the shaders hand out colours already multiplied with their alpha. */
    fun blendOver() {
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    /**
     * What is drawn from now on is light: it makes the picture brighter. Where the picture is
     * bright already it adds less, so that lights which lie over each other do not burn out.
     */
    fun blendLight() {
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE_MINUS_DST_COLOR, GLES30.GL_ONE)
    }

    fun blendOff() = GLES30.glDisable(GLES30.GL_BLEND)
}

/** A vertex and a fragment shader, linked. Uniforms are set by their names. */
internal class Program(vertexSource: String, fragmentSource: String) {
    val id: Int
    private val places = HashMap<String, Int>()

    init {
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
        id = program
    }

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

    fun use() = GLES30.glUseProgram(id)

    private fun place(name: String): Int = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun set(name: String, x: Float) = GLES30.glUniform1f(place(name), x)

    fun set(name: String, x: Float, y: Float) = GLES30.glUniform2f(place(name), x, y)

    fun set(name: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(place(name), x, y, z)

    fun set(name: String, x: Float, y: Float, z: Float, w: Float) = GLES30.glUniform4f(place(name), x, y, z, w)

    fun set(name: String, value: Int) = GLES30.glUniform1i(place(name), value)

    fun matrix(name: String, value: FloatArray) = GLES30.glUniformMatrix4fv(place(name), 1, false, value, 0)

    /** A colour without its alpha, made brighter or darker by [factor]. */
    fun rgb(name: String, argb: Int, factor: Float = 1f) =
        GLES30.glUniform3f(place(name), Palette.red(argb) * factor, Palette.green(argb) * factor, Palette.blue(argb) * factor)

    fun rgba(name: String, argb: Int, alpha: Float = 1f) =
        GLES30.glUniform4f(place(name), Palette.red(argb), Palette.green(argb), Palette.blue(argb), alpha)

    /** [count] colours of four numbers each. */
    fun colors(name: String, count: Int, values: FloatArray) = GLES30.glUniform4fv(place(name), count, values, 0)
}

/** The square from 0 to 1 as a strip of two triangles: what every rectangle on the screen is made of. */
internal class Quad {
    val buffer = Gl.buffer()
    private val array = Gl.vertexArray()

    init {
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        Gl.floats(GLES30.GL_ARRAY_BUFFER, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun draw() {
        GLES30.glBindVertexArray(array)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }
}

/** Triangles given by their corners alone (x, y, z each). */
internal class Corners(data: FloatArray) {
    private val buffer = Gl.buffer()
    private val array = Gl.vertexArray()
    val count = data.size / 3

    init {
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        Gl.floats(GLES30.GL_ARRAY_BUFFER, data)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun draw(first: Int = 0, count: Int = this.count) {
        if (count <= 0) return
        GLES30.glBindVertexArray(array)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, first, count)
        GLES30.glBindVertexArray(0)
    }

    fun delete() {
        Gl.deleteVertexArray(array)
        Gl.deleteBuffers(buffer)
    }
}

/** A body: its corners (x, y, z each) and the triangles between them (three corners each). */
internal class Body(positions: FloatArray, indices: IntArray) {
    private val vertexBuffer = Gl.buffer()
    private val indexBuffer = Gl.buffer()
    private val array = Gl.vertexArray()
    val indexCount = indices.size / 3 * 3

    init {
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBuffer)
        Gl.floats(GLES30.GL_ARRAY_BUFFER, positions)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        // the vertex array remembers which triangles belong to it
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBuffer)
        Gl.ints(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun draw(firstIndex: Int = 0, count: Int = indexCount) {
        if (count <= 0) return
        GLES30.glBindVertexArray(array)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, firstIndex * 4)
        GLES30.glBindVertexArray(0)
    }

    fun delete() {
        Gl.deleteVertexArray(array)
        Gl.deleteBuffers(vertexBuffer, indexBuffer)
    }
}

/**
 * Lines in the form that [MeshEdges] describes (12 numbers each), for the line program: each
 * line becomes one copy of the [Quad], stretched along it.
 */
internal class LineSet(quad: Quad, lines: FloatArray) {
    private val buffer = Gl.buffer()
    private val array = Gl.vertexArray()
    val count = lines.size / MeshEdges.STRIDE

    init {
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad.buffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        Gl.floats(GLES30.GL_ARRAY_BUFFER, lines)
        for (part in 0 until 4) {
            GLES30.glEnableVertexAttribArray(1 + part)
            GLES30.glVertexAttribPointer(1 + part, 3, GLES30.GL_FLOAT, false, MeshEdges.STRIDE * 4, part * 12)
            GLES30.glVertexAttribDivisor(1 + part, 1)
        }
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun draw() {
        if (count <= 0) return
        GLES30.glBindVertexArray(array)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count)
        GLES30.glBindVertexArray(0)
    }

    fun delete() {
        Gl.deleteVertexArray(array)
        Gl.deleteBuffers(buffer)
    }
}

/** Tool paths: line strips whose corners know their kind of line and their filament. */
internal class PathSet(val source: ToolpathData) {
    /**
     * The height of the highest layer (mm). Printed object after object, the last layer is that of
     * the last object, which need not be the highest.
     */
    val top: Float = source.layerZ.let { z ->
        var top = if (z.isEmpty()) 0f else z[z.size - 1]
        for (height in z) if (height > top) top = height
        top
    }

    private val positions = Gl.buffer()
    private val roles = Gl.buffer()
    private val filaments = Gl.buffer()
    private val indices = Gl.buffer()
    private val array = Gl.vertexArray()

    init {
        GLES30.glBindVertexArray(array)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, positions)
        Gl.floats(GLES30.GL_ARRAY_BUFFER, source.positions)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, roles)
        Gl.bytes(GLES30.GL_ARRAY_BUFFER, source.roles)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_UNSIGNED_BYTE, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, filaments)
        Gl.bytes(GLES30.GL_ARRAY_BUFFER, source.filaments)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_UNSIGNED_BYTE, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices)
        Gl.ints(GLES30.GL_ELEMENT_ARRAY_BUFFER, source.indices)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /** Draws [count] entries of the list of corners from entry [first] on; an entry of -1 ends a strip. */
    fun draw(first: Int, count: Int, lineWidth: Float) {
        if (count <= 0) return
        GLES30.glBindVertexArray(array)
        GLES30.glEnable(GLES30.GL_PRIMITIVE_RESTART_FIXED_INDEX)
        GLES30.glLineWidth(lineWidth)
        GLES30.glDrawElements(GLES30.GL_LINE_STRIP, count, GLES30.GL_UNSIGNED_INT, first * 4)
        GLES30.glLineWidth(1f)
        GLES30.glDisable(GLES30.GL_PRIMITIVE_RESTART_FIXED_INDEX)
        GLES30.glBindVertexArray(0)
    }

    fun delete() {
        Gl.deleteVertexArray(array)
        Gl.deleteBuffers(positions, roles, filaments, indices)
    }
}

/**
 * Picks a surface format with 8 bits per colour, a depth buffer and, where the device offers
 * them, smoothed edges and a stencil buffer (the outline of a selected object is nicer with one).
 */
internal class SurfaceConfig : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for (attempt in ATTEMPTS) {
            val spec = intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, attempt[0],
                EGL10.EGL_STENCIL_SIZE, attempt[2],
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

        /** depth bits, samples per pixel, stencil bits */
        val ATTEMPTS = arrayOf(intArrayOf(24, 4, 8), intArrayOf(24, 4, 0), intArrayOf(24, 0, 8), intArrayOf(24, 0, 0), intArrayOf(16, 0, 0))
    }
}
