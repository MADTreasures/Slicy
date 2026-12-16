package io.github.madtreasures.slicy.gl

import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer
import org.lwjgl.system.MemoryUtil
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.lwjgl.opengles.GLES20 as Real20
import org.lwjgl.opengles.GLES30 as Real30

// What stands in for Android's OpenGL bindings in the tests of the 3D views: every call goes on
// to the real OpenGL ES context of the rig (see GlRig). On a thread without such a context a call
// does nothing and returns 0, which is what Robolectric does with OpenGL anyway.
//
// Only the functions listed here reach OpenGL. GlShadowsTest checks that the renderers of the app
// call no others.

private inline fun live(block: (GlSession) -> Unit) {
    GlSession.current()?.let(block)
}

private inline fun <T> live(otherwise: T, block: (GlSession) -> T): T {
    val session = GlSession.current() ?: return otherwise
    return block(session)
}

private fun elementSize(data: Buffer): Int = when (data) {
    is ByteBuffer -> 1
    is ShortBuffer -> 2
    is IntBuffer, is FloatBuffer -> 4
    else -> throw IllegalArgumentException("the rig does not know buffers of ${data.javaClass.simpleName}")
}

/**
 * Runs [block] with the address of what the buffer holds from its position on. Android accepts
 * buffers on the Java heap as well as direct ones; the former are copied here, and copied back
 * afterwards if OpenGL was to [fill] them.
 */
private inline fun <T> withAddress(data: Buffer?, fill: Boolean = false, block: (Long) -> T): T {
    if (data == null) return block(0L)
    if (data.isDirect) {
        val address = when (data) {
            is ByteBuffer -> MemoryUtil.memAddress(data)
            is ShortBuffer -> MemoryUtil.memAddress(data)
            is IntBuffer -> MemoryUtil.memAddress(data)
            is FloatBuffer -> MemoryUtil.memAddress(data)
            else -> throw IllegalArgumentException("the rig does not know buffers of ${data.javaClass.simpleName}")
        }
        return block(address)
    }
    val copy = MemoryUtil.memAlloc((data.remaining() * elementSize(data)).coerceAtLeast(1))
    try {
        when (data) {
            is ByteBuffer -> copy.put(data.duplicate())
            is ShortBuffer -> copy.asShortBuffer().put(data.duplicate())
            is IntBuffer -> copy.asIntBuffer().put(data.duplicate())
            is FloatBuffer -> copy.asFloatBuffer().put(data.duplicate())
        }
        copy.position(0)
        val result = block(MemoryUtil.memAddress(copy))
        if (fill) {
            when (data) {
                is ByteBuffer -> data.duplicate().put(copy)
                is ShortBuffer -> data.duplicate().put(copy.asShortBuffer())
                is IntBuffer -> data.duplicate().put(copy.asIntBuffer())
                is FloatBuffer -> data.duplicate().put(copy.asFloatBuffer())
            }
        }
        return result
    } finally {
        MemoryUtil.memFree(copy)
    }
}

private fun generate(n: Int, target: IntArray, offset: Int, one: () -> Int) {
    for (i in 0 until n) target[offset + i] = one()
}

private fun generate(n: Int, target: IntBuffer, one: () -> Int) {
    for (i in 0 until n) target.put(target.position() + i, one())
}

private fun names(n: Int, source: IntArray, offset: Int): IntArray = source.copyOfRange(offset, offset + n)

private fun names(n: Int, source: IntBuffer): IntArray = IntArray(n) { source.get(source.position() + it) }

@Implements(GLES20::class)
class RigGles20 {
    companion object {
        // --- state ------------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glActiveTexture(texture: Int) = live { Real20.glActiveTexture(texture) }

        @JvmStatic @Implementation
        fun glBlendColor(red: Float, green: Float, blue: Float, alpha: Float) = live { Real20.glBlendColor(red, green, blue, alpha) }

        @JvmStatic @Implementation
        fun glBlendEquation(mode: Int) = live { Real20.glBlendEquation(mode) }

        @JvmStatic @Implementation
        fun glBlendEquationSeparate(modeRGB: Int, modeAlpha: Int) = live { Real20.glBlendEquationSeparate(modeRGB, modeAlpha) }

        @JvmStatic @Implementation
        fun glBlendFunc(sfactor: Int, dfactor: Int) = live { Real20.glBlendFunc(sfactor, dfactor) }

        @JvmStatic @Implementation
        fun glBlendFuncSeparate(srcRGB: Int, dstRGB: Int, srcAlpha: Int, dstAlpha: Int) =
            live { Real20.glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha) }

        @JvmStatic @Implementation
        fun glClear(mask: Int) = live {
            it.checkFramebuffer("glClear")
            Real20.glClear(mask)
        }

        @JvmStatic @Implementation
        fun glClearColor(red: Float, green: Float, blue: Float, alpha: Float) = live { Real20.glClearColor(red, green, blue, alpha) }

        @JvmStatic @Implementation
        fun glClearDepthf(depth: Float) = live { Real20.glClearDepthf(depth) }

        @JvmStatic @Implementation
        fun glClearStencil(s: Int) = live { Real20.glClearStencil(s) }

        @JvmStatic @Implementation
        fun glColorMask(red: Boolean, green: Boolean, blue: Boolean, alpha: Boolean) = live { Real20.glColorMask(red, green, blue, alpha) }

        @JvmStatic @Implementation
        fun glCullFace(mode: Int) = live { Real20.glCullFace(mode) }

        @JvmStatic @Implementation
        fun glDepthFunc(func: Int) = live { Real20.glDepthFunc(func) }

        @JvmStatic @Implementation
        fun glDepthMask(flag: Boolean) = live { Real20.glDepthMask(flag) }

        @JvmStatic @Implementation
        fun glDepthRangef(zNear: Float, zFar: Float) = live { Real20.glDepthRangef(zNear, zFar) }

        @JvmStatic @Implementation
        fun glDisable(cap: Int) = live { Real20.glDisable(cap) }

        @JvmStatic @Implementation
        fun glEnable(cap: Int) = live { Real20.glEnable(cap) }

        @JvmStatic @Implementation
        fun glFinish() = live { Real20.glFinish() }

        @JvmStatic @Implementation
        fun glFlush() = live { Real20.glFlush() }

        @JvmStatic @Implementation
        fun glFrontFace(mode: Int) = live { Real20.glFrontFace(mode) }

        @JvmStatic @Implementation
        fun glHint(target: Int, mode: Int) = live { Real20.glHint(target, mode) }

        @JvmStatic @Implementation
        fun glIsEnabled(cap: Int): Boolean = live(false) { Real20.glIsEnabled(cap) }

        @JvmStatic @Implementation
        fun glLineWidth(width: Float) = live { Real20.glLineWidth(width) }

        @JvmStatic @Implementation
        fun glPixelStorei(pname: Int, param: Int) = live { Real20.glPixelStorei(pname, param) }

        @JvmStatic @Implementation
        fun glPolygonOffset(factor: Float, units: Float) = live { Real20.glPolygonOffset(factor, units) }

        @JvmStatic @Implementation
        fun glSampleCoverage(value: Float, invert: Boolean) = live { Real20.glSampleCoverage(value, invert) }

        @JvmStatic @Implementation
        fun glScissor(x: Int, y: Int, width: Int, height: Int) = live { Real20.glScissor(x, y, width, height) }

        @JvmStatic @Implementation
        fun glStencilFunc(func: Int, ref: Int, mask: Int) = live { Real20.glStencilFunc(func, ref, mask) }

        @JvmStatic @Implementation
        fun glStencilFuncSeparate(face: Int, func: Int, ref: Int, mask: Int) = live { Real20.glStencilFuncSeparate(face, func, ref, mask) }

        @JvmStatic @Implementation
        fun glStencilMask(mask: Int) = live { Real20.glStencilMask(mask) }

        @JvmStatic @Implementation
        fun glStencilMaskSeparate(face: Int, mask: Int) = live { Real20.glStencilMaskSeparate(face, mask) }

        @JvmStatic @Implementation
        fun glStencilOp(fail: Int, zfail: Int, zpass: Int) = live { Real20.glStencilOp(fail, zfail, zpass) }

        @JvmStatic @Implementation
        fun glStencilOpSeparate(face: Int, fail: Int, zfail: Int, zpass: Int) = live { Real20.glStencilOpSeparate(face, fail, zfail, zpass) }

        @JvmStatic @Implementation
        fun glViewport(x: Int, y: Int, width: Int, height: Int) = live { Real20.glViewport(x, y, width, height) }

        // --- questions --------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glGetError(): Int = live(0) { Real20.glGetError() }

        @JvmStatic @Implementation
        fun glGetString(name: Int): String? = live<String?>(null) { Real20.glGetString(name) }

        @JvmStatic @Implementation
        fun glGetIntegerv(pname: Int, params: IntArray, offset: Int) = live {
            val values = IntArray(maxOf(params.size - offset, 16))
            Real20.glGetIntegerv(pname, values)
            values.copyInto(params, offset, 0, params.size - offset)
        }

        @JvmStatic @Implementation
        fun glGetIntegerv(pname: Int, params: IntBuffer) = live {
            val values = IntArray(maxOf(params.remaining(), 16))
            Real20.glGetIntegerv(pname, values)
            for (i in 0 until params.remaining()) params.put(params.position() + i, values[i])
        }

        @JvmStatic @Implementation
        fun glGetFloatv(pname: Int, params: FloatArray, offset: Int) = live {
            val values = FloatArray(maxOf(params.size - offset, 16))
            Real20.glGetFloatv(pname, values)
            values.copyInto(params, offset, 0, params.size - offset)
        }

        @JvmStatic @Implementation
        fun glGetFloatv(pname: Int, params: FloatBuffer) = live {
            val values = FloatArray(maxOf(params.remaining(), 16))
            Real20.glGetFloatv(pname, values)
            for (i in 0 until params.remaining()) params.put(params.position() + i, values[i])
        }

        @JvmStatic @Implementation
        fun glGetBooleanv(pname: Int, params: BooleanArray, offset: Int) = live {
            val values = MemoryUtil.memAlloc(maxOf(params.size - offset, 16))
            try {
                Real20.glGetBooleanv(pname, values)
                for (i in 0 until params.size - offset) params[offset + i] = values.get(i).toInt() != 0
            } finally {
                MemoryUtil.memFree(values)
            }
        }

        // --- buffers ----------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glBindBuffer(target: Int, buffer: Int) = live { Real20.glBindBuffer(target, buffer) }

        @JvmStatic @Implementation
        fun glGenBuffers(n: Int, buffers: IntArray, offset: Int) = live { generate(n, buffers, offset) { Real20.glGenBuffers() } }

        @JvmStatic @Implementation
        fun glGenBuffers(n: Int, buffers: IntBuffer) = live { generate(n, buffers) { Real20.glGenBuffers() } }

        @JvmStatic @Implementation
        fun glDeleteBuffers(n: Int, buffers: IntArray, offset: Int) = live { Real20.glDeleteBuffers(names(n, buffers, offset)) }

        @JvmStatic @Implementation
        fun glDeleteBuffers(n: Int, buffers: IntBuffer) = live { Real20.glDeleteBuffers(names(n, buffers)) }

        @JvmStatic @Implementation
        fun glIsBuffer(buffer: Int): Boolean = live(false) { Real20.glIsBuffer(buffer) }

        @JvmStatic @Implementation
        fun glBufferData(target: Int, size: Int, data: Buffer?, usage: Int) = live {
            // as on the phone: a buffer that holds less than announced is refused
            if (data != null && data.remaining() * elementSize(data) < size) throw IllegalArgumentException("remaining() < size < needed")
            withAddress(data) { address -> Real20.nglBufferData(target, size.toLong(), address, usage) }
        }

        @JvmStatic @Implementation
        fun glBufferSubData(target: Int, offset: Int, size: Int, data: Buffer) = live {
            if (data.remaining() * elementSize(data) < size) throw IllegalArgumentException("remaining() < size < needed")
            withAddress(data) { address -> Real20.nglBufferSubData(target, offset.toLong(), size.toLong(), address) }
        }

        // --- shaders and programs ---------------------------------------------------------------

        @JvmStatic @Implementation
        fun glCreateShader(type: Int): Int = live(0) { Real20.glCreateShader(type) }

        @JvmStatic @Implementation
        fun glShaderSource(shader: Int, string: String) = live { Real20.glShaderSource(shader, string) }

        @JvmStatic @Implementation
        fun glCompileShader(shader: Int) = live {
            Real20.glCompileShader(shader)
            if (Real20.glIsShader(shader) && Real20.glGetShaderi(shader, Real20.GL_COMPILE_STATUS) == 0) {
                it.problem("a shader does not compile: ${Real20.glGetShaderInfoLog(shader)}\n${Real20.glGetShaderSource(shader)}")
            }
        }

        @JvmStatic @Implementation
        fun glGetShaderiv(shader: Int, pname: Int, params: IntArray, offset: Int) = live { params[offset] = Real20.glGetShaderi(shader, pname) }

        @JvmStatic @Implementation
        fun glGetShaderiv(shader: Int, pname: Int, params: IntBuffer) = live { params.put(params.position(), Real20.glGetShaderi(shader, pname)) }

        @JvmStatic @Implementation
        fun glGetShaderInfoLog(shader: Int): String = live("") { Real20.glGetShaderInfoLog(shader) }

        @JvmStatic @Implementation
        fun glDeleteShader(shader: Int) = live { Real20.glDeleteShader(shader) }

        @JvmStatic @Implementation
        fun glIsShader(shader: Int): Boolean = live(false) { Real20.glIsShader(shader) }

        @JvmStatic @Implementation
        fun glCreateProgram(): Int = live(0) { Real20.glCreateProgram() }

        @JvmStatic @Implementation
        fun glAttachShader(program: Int, shader: Int) = live { Real20.glAttachShader(program, shader) }

        @JvmStatic @Implementation
        fun glDetachShader(program: Int, shader: Int) = live { Real20.glDetachShader(program, shader) }

        @JvmStatic @Implementation
        fun glBindAttribLocation(program: Int, index: Int, name: String) = live { Real20.glBindAttribLocation(program, index, name) }

        @JvmStatic @Implementation
        fun glLinkProgram(program: Int) = live {
            Real20.glLinkProgram(program)
            if (Real20.glIsProgram(program) && Real20.glGetProgrami(program, Real20.GL_LINK_STATUS) == 0) {
                it.problem("a program does not link: ${Real20.glGetProgramInfoLog(program)}")
            }
        }

        @JvmStatic @Implementation
        fun glValidateProgram(program: Int) = live { Real20.glValidateProgram(program) }

        @JvmStatic @Implementation
        fun glGetProgramiv(program: Int, pname: Int, params: IntArray, offset: Int) = live { params[offset] = Real20.glGetProgrami(program, pname) }

        @JvmStatic @Implementation
        fun glGetProgramiv(program: Int, pname: Int, params: IntBuffer) = live { params.put(params.position(), Real20.glGetProgrami(program, pname)) }

        @JvmStatic @Implementation
        fun glGetProgramInfoLog(program: Int): String = live("") { Real20.glGetProgramInfoLog(program) }

        @JvmStatic @Implementation
        fun glDeleteProgram(program: Int) = live { Real20.glDeleteProgram(program) }

        @JvmStatic @Implementation
        fun glIsProgram(program: Int): Boolean = live(false) { Real20.glIsProgram(program) }

        @JvmStatic @Implementation
        fun glUseProgram(program: Int) = live { Real20.glUseProgram(program) }

        @JvmStatic @Implementation
        fun glGetUniformLocation(program: Int, name: String): Int = live(-1) { Real20.glGetUniformLocation(program, name) }

        @JvmStatic @Implementation
        fun glGetAttribLocation(program: Int, name: String): Int = live(-1) { Real20.glGetAttribLocation(program, name) }

        // --- uniforms ---------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glUniform1f(location: Int, x: Float) = live { Real20.glUniform1f(location, x) }

        @JvmStatic @Implementation
        fun glUniform2f(location: Int, x: Float, y: Float) = live { Real20.glUniform2f(location, x, y) }

        @JvmStatic @Implementation
        fun glUniform3f(location: Int, x: Float, y: Float, z: Float) = live { Real20.glUniform3f(location, x, y, z) }

        @JvmStatic @Implementation
        fun glUniform4f(location: Int, x: Float, y: Float, z: Float, w: Float) = live { Real20.glUniform4f(location, x, y, z, w) }

        @JvmStatic @Implementation
        fun glUniform1i(location: Int, x: Int) = live { Real20.glUniform1i(location, x) }

        @JvmStatic @Implementation
        fun glUniform2i(location: Int, x: Int, y: Int) = live { Real20.glUniform2i(location, x, y) }

        @JvmStatic @Implementation
        fun glUniform3i(location: Int, x: Int, y: Int, z: Int) = live { Real20.glUniform3i(location, x, y, z) }

        @JvmStatic @Implementation
        fun glUniform4i(location: Int, x: Int, y: Int, z: Int, w: Int) = live { Real20.glUniform4i(location, x, y, z, w) }

        @JvmStatic @Implementation
        fun glUniform1fv(location: Int, count: Int, v: FloatArray, offset: Int) = live { Real20.glUniform1fv(location, v.copyOfRange(offset, offset + count)) }

        @JvmStatic @Implementation
        fun glUniform2fv(location: Int, count: Int, v: FloatArray, offset: Int) =
            live { Real20.glUniform2fv(location, v.copyOfRange(offset, offset + count * 2)) }

        @JvmStatic @Implementation
        fun glUniform3fv(location: Int, count: Int, v: FloatArray, offset: Int) =
            live { Real20.glUniform3fv(location, v.copyOfRange(offset, offset + count * 3)) }

        @JvmStatic @Implementation
        fun glUniform4fv(location: Int, count: Int, v: FloatArray, offset: Int) =
            live { Real20.glUniform4fv(location, v.copyOfRange(offset, offset + count * 4)) }

        @JvmStatic @Implementation
        fun glUniform1iv(location: Int, count: Int, v: IntArray, offset: Int) = live { Real20.glUniform1iv(location, v.copyOfRange(offset, offset + count)) }

        @JvmStatic @Implementation
        fun glUniformMatrix2fv(location: Int, count: Int, transpose: Boolean, value: FloatArray, offset: Int) =
            live { Real20.glUniformMatrix2fv(location, transpose, value.copyOfRange(offset, offset + count * 4)) }

        @JvmStatic @Implementation
        fun glUniformMatrix3fv(location: Int, count: Int, transpose: Boolean, value: FloatArray, offset: Int) =
            live { Real20.glUniformMatrix3fv(location, transpose, value.copyOfRange(offset, offset + count * 9)) }

        @JvmStatic @Implementation
        fun glUniformMatrix4fv(location: Int, count: Int, transpose: Boolean, value: FloatArray, offset: Int) =
            live { Real20.glUniformMatrix4fv(location, transpose, value.copyOfRange(offset, offset + count * 16)) }

        // --- vertices ---------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glEnableVertexAttribArray(index: Int) = live { Real20.glEnableVertexAttribArray(index) }

        @JvmStatic @Implementation
        fun glDisableVertexAttribArray(index: Int) = live { Real20.glDisableVertexAttribArray(index) }

        @JvmStatic @Implementation
        fun glVertexAttribPointer(indx: Int, size: Int, type: Int, normalized: Boolean, stride: Int, offset: Int) =
            live { Real20.glVertexAttribPointer(indx, size, type, normalized, stride, offset.toLong()) }

        @JvmStatic @Implementation
        fun glVertexAttrib1f(indx: Int, x: Float) = live { Real20.glVertexAttrib1f(indx, x) }

        @JvmStatic @Implementation
        fun glVertexAttrib2f(indx: Int, x: Float, y: Float) = live { Real20.glVertexAttrib2f(indx, x, y) }

        @JvmStatic @Implementation
        fun glVertexAttrib3f(indx: Int, x: Float, y: Float, z: Float) = live { Real20.glVertexAttrib3f(indx, x, y, z) }

        @JvmStatic @Implementation
        fun glVertexAttrib4f(indx: Int, x: Float, y: Float, z: Float, w: Float) = live { Real20.glVertexAttrib4f(indx, x, y, z, w) }

        // --- drawing ----------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glDrawArrays(mode: Int, first: Int, count: Int) = live {
            it.checkFramebuffer("glDrawArrays")
            Real20.glDrawArrays(mode, first, count)
        }

        @JvmStatic @Implementation
        fun glDrawElements(mode: Int, count: Int, type: Int, offset: Int) = live {
            it.checkFramebuffer("glDrawElements")
            Real20.glDrawElements(mode, count, type, offset.toLong())
        }

        @JvmStatic @Implementation
        fun glReadPixels(x: Int, y: Int, width: Int, height: Int, format: Int, type: Int, pixels: Buffer) = live {
            withAddress(pixels, fill = true) { address -> Real20.nglReadPixels(x, y, width, height, format, type, address) }
        }

        // --- textures ---------------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glBindTexture(target: Int, texture: Int) = live { Real20.glBindTexture(target, texture) }

        @JvmStatic @Implementation
        fun glGenTextures(n: Int, textures: IntArray, offset: Int) = live { generate(n, textures, offset) { Real20.glGenTextures() } }

        @JvmStatic @Implementation
        fun glGenTextures(n: Int, textures: IntBuffer) = live { generate(n, textures) { Real20.glGenTextures() } }

        @JvmStatic @Implementation
        fun glDeleteTextures(n: Int, textures: IntArray, offset: Int) = live { Real20.glDeleteTextures(names(n, textures, offset)) }

        @JvmStatic @Implementation
        fun glDeleteTextures(n: Int, textures: IntBuffer) = live { Real20.glDeleteTextures(names(n, textures)) }

        @JvmStatic @Implementation
        fun glIsTexture(texture: Int): Boolean = live(false) { Real20.glIsTexture(texture) }

        @JvmStatic @Implementation
        fun glTexImage2D(target: Int, level: Int, internalformat: Int, width: Int, height: Int, border: Int, format: Int, type: Int, pixels: Buffer?) =
            live { withAddress(pixels) { address -> Real20.nglTexImage2D(target, level, internalformat, width, height, border, format, type, address) } }

        @JvmStatic @Implementation
        fun glTexSubImage2D(target: Int, level: Int, xoffset: Int, yoffset: Int, width: Int, height: Int, format: Int, type: Int, pixels: Buffer) =
            live { withAddress(pixels) { address -> Real20.nglTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, address) } }

        @JvmStatic @Implementation
        fun glTexParameteri(target: Int, pname: Int, param: Int) = live { Real20.glTexParameteri(target, pname, param) }

        @JvmStatic @Implementation
        fun glTexParameterf(target: Int, pname: Int, param: Float) = live { Real20.glTexParameterf(target, pname, param) }

        @JvmStatic @Implementation
        fun glGenerateMipmap(target: Int) = live { Real20.glGenerateMipmap(target) }

        // --- framebuffers -----------------------------------------------------------------------

        @JvmStatic @Implementation
        fun glBindFramebuffer(target: Int, framebuffer: Int) = live { Real20.glBindFramebuffer(target, framebuffer) }

        @JvmStatic @Implementation
        fun glGenFramebuffers(n: Int, framebuffers: IntArray, offset: Int) = live { generate(n, framebuffers, offset) { Real20.glGenFramebuffers() } }

        @JvmStatic @Implementation
        fun glGenFramebuffers(n: Int, framebuffers: IntBuffer) = live { generate(n, framebuffers) { Real20.glGenFramebuffers() } }

        @JvmStatic @Implementation
        fun glDeleteFramebuffers(n: Int, framebuffers: IntArray, offset: Int) = live { Real20.glDeleteFramebuffers(names(n, framebuffers, offset)) }

        @JvmStatic @Implementation
        fun glDeleteFramebuffers(n: Int, framebuffers: IntBuffer) = live { Real20.glDeleteFramebuffers(names(n, framebuffers)) }

        @JvmStatic @Implementation
        fun glIsFramebuffer(framebuffer: Int): Boolean = live(false) { Real20.glIsFramebuffer(framebuffer) }

        @JvmStatic @Implementation
        fun glCheckFramebufferStatus(target: Int): Int = live(0) { Real20.glCheckFramebufferStatus(target) }

        @JvmStatic @Implementation
        fun glFramebufferTexture2D(target: Int, attachment: Int, textarget: Int, texture: Int, level: Int) =
            live { Real20.glFramebufferTexture2D(target, attachment, textarget, texture, level) }

        @JvmStatic @Implementation
        fun glFramebufferRenderbuffer(target: Int, attachment: Int, renderbuffertarget: Int, renderbuffer: Int) =
            live { Real20.glFramebufferRenderbuffer(target, attachment, renderbuffertarget, renderbuffer) }

        @JvmStatic @Implementation
        fun glBindRenderbuffer(target: Int, renderbuffer: Int) = live { Real20.glBindRenderbuffer(target, renderbuffer) }

        @JvmStatic @Implementation
        fun glGenRenderbuffers(n: Int, renderbuffers: IntArray, offset: Int) = live { generate(n, renderbuffers, offset) { Real20.glGenRenderbuffers() } }

        @JvmStatic @Implementation
        fun glGenRenderbuffers(n: Int, renderbuffers: IntBuffer) = live { generate(n, renderbuffers) { Real20.glGenRenderbuffers() } }

        @JvmStatic @Implementation
        fun glDeleteRenderbuffers(n: Int, renderbuffers: IntArray, offset: Int) = live { Real20.glDeleteRenderbuffers(names(n, renderbuffers, offset)) }

        @JvmStatic @Implementation
        fun glDeleteRenderbuffers(n: Int, renderbuffers: IntBuffer) = live { Real20.glDeleteRenderbuffers(names(n, renderbuffers)) }

        @JvmStatic @Implementation
        fun glIsRenderbuffer(renderbuffer: Int): Boolean = live(false) { Real20.glIsRenderbuffer(renderbuffer) }

        @JvmStatic @Implementation
        fun glRenderbufferStorage(target: Int, internalformat: Int, width: Int, height: Int) =
            live { Real20.glRenderbufferStorage(target, internalformat, width, height) }
    }
}

@Implements(GLES30::class)
class RigGles30 {
    companion object {
        @JvmStatic @Implementation
        fun glBindVertexArray(array: Int) = live { Real30.glBindVertexArray(array) }

        @JvmStatic @Implementation
        fun glGenVertexArrays(n: Int, arrays: IntArray, offset: Int) = live { generate(n, arrays, offset) { Real30.glGenVertexArrays() } }

        @JvmStatic @Implementation
        fun glGenVertexArrays(n: Int, arrays: IntBuffer) = live { generate(n, arrays) { Real30.glGenVertexArrays() } }

        @JvmStatic @Implementation
        fun glDeleteVertexArrays(n: Int, arrays: IntArray, offset: Int) = live { Real30.glDeleteVertexArrays(names(n, arrays, offset)) }

        @JvmStatic @Implementation
        fun glDeleteVertexArrays(n: Int, arrays: IntBuffer) = live { Real30.glDeleteVertexArrays(names(n, arrays)) }

        @JvmStatic @Implementation
        fun glIsVertexArray(array: Int): Boolean = live(false) { Real30.glIsVertexArray(array) }

        @JvmStatic @Implementation
        fun glVertexAttribDivisor(index: Int, divisor: Int) = live { Real30.glVertexAttribDivisor(index, divisor) }

        @JvmStatic @Implementation
        fun glVertexAttribIPointer(index: Int, size: Int, type: Int, stride: Int, offset: Int) =
            live { Real30.glVertexAttribIPointer(index, size, type, stride, offset.toLong()) }

        @JvmStatic @Implementation
        fun glDrawArraysInstanced(mode: Int, first: Int, count: Int, instanceCount: Int) = live {
            it.checkFramebuffer("glDrawArraysInstanced")
            Real30.glDrawArraysInstanced(mode, first, count, instanceCount)
        }

        @JvmStatic @Implementation
        fun glDrawElementsInstanced(mode: Int, count: Int, type: Int, indicesOffset: Int, instanceCount: Int) = live {
            it.checkFramebuffer("glDrawElementsInstanced")
            Real30.glDrawElementsInstanced(mode, count, type, indicesOffset.toLong(), instanceCount)
        }

        @JvmStatic @Implementation
        fun glDrawRangeElements(mode: Int, start: Int, end: Int, count: Int, type: Int, offset: Int) = live {
            it.checkFramebuffer("glDrawRangeElements")
            Real30.glDrawRangeElements(mode, start, end, count, type, offset.toLong())
        }

        @JvmStatic @Implementation
        fun glUniform1ui(location: Int, v0: Int) = live { Real30.glUniform1ui(location, v0) }

        @JvmStatic @Implementation
        fun glGetStringi(name: Int, index: Int): String? = live<String?>(null) { Real30.glGetStringi(name, index) }

        @JvmStatic @Implementation
        fun glReadBuffer(mode: Int) = live { Real30.glReadBuffer(mode) }

        @JvmStatic @Implementation
        fun glDrawBuffers(n: Int, bufs: IntArray, offset: Int) = live { Real30.glDrawBuffers(names(n, bufs, offset)) }

        @JvmStatic @Implementation
        fun glBlitFramebuffer(srcX0: Int, srcY0: Int, srcX1: Int, srcY1: Int, dstX0: Int, dstY0: Int, dstX1: Int, dstY1: Int, mask: Int, filter: Int) =
            live {
                it.checkFramebuffer("glBlitFramebuffer")
                Real30.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter)
            }

        @JvmStatic @Implementation
        fun glRenderbufferStorageMultisample(target: Int, samples: Int, internalformat: Int, width: Int, height: Int) =
            live { Real30.glRenderbufferStorageMultisample(target, samples, internalformat, width, height) }

        @JvmStatic @Implementation
        fun glTexStorage2D(target: Int, levels: Int, internalformat: Int, width: Int, height: Int) =
            live { Real30.glTexStorage2D(target, levels, internalformat, width, height) }

        @JvmStatic @Implementation
        fun glInvalidateFramebuffer(target: Int, numAttachments: Int, attachments: IntArray, offset: Int) =
            live { Real30.glInvalidateFramebuffer(target, names(numAttachments, attachments, offset)) }
    }
}
