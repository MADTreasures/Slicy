package io.github.madtreasures.slicy.gl

import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.junit.Assume.assumeTrue
import org.lwjgl.PointerBuffer
import org.lwjgl.egl.EGL
import org.lwjgl.egl.EGL10
import org.lwjgl.egl.EGL12
import org.lwjgl.egl.EGL14
import org.lwjgl.egl.EGL15
import org.lwjgl.egl.EXTDeviceEnumeration
import org.lwjgl.egl.EXTDeviceQuery
import org.lwjgl.opengles.GLDebugMessageKHRCallback
import org.lwjgl.opengles.GLES
import org.lwjgl.opengles.GLES20
import org.lwjgl.opengles.GLES30
import org.lwjgl.opengles.KHRDebug
import org.lwjgl.system.Configuration
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil

/** A picture that the rig has drawn. [pixels] are ARGB numbers, row after row from the top; all are opaque. */
class GlPicture(val width: Int, val height: Int, val pixels: IntArray) {
    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]

    fun red(x: Int, y: Int): Int = (get(x, y) shr 16) and 0xFF

    fun green(x: Int, y: Int): Int = (get(x, y) shr 8) and 0xFF

    fun blue(x: Int, y: Int): Int = get(x, y) and 0xFF

    /** Brightness of a pixel, 0..255. */
    fun light(x: Int, y: Int): Int = (red(x, y) * 3 + green(x, y) * 6 + blue(x, y)) / 10

    /** How many pixels of the rectangle (given in parts of the width and height) fulfil the condition. */
    fun count(left: Float = 0f, top: Float = 0f, right: Float = 1f, bottom: Float = 1f, condition: (red: Int, green: Int, blue: Int) -> Boolean): Int {
        var found = 0
        for (y in (top * height).toInt().coerceIn(0, height) until (bottom * height).toInt().coerceIn(0, height)) {
            for (x in (left * width).toInt().coerceIn(0, width) until (right * width).toInt().coerceIn(0, width)) {
                val p = pixels[y * width + x]
                if (condition((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)) found++
            }
        }
        return found
    }

    /** How many pixels at most [radius] to the left, right, top or bottom of a place fulfil the condition. */
    fun countAround(x: Float, y: Float, radius: Int, condition: (red: Int, green: Int, blue: Int) -> Boolean): Int {
        var found = 0
        for (py in (y.toInt() - radius).coerceAtLeast(0)..(y.toInt() + radius).coerceAtMost(height - 1)) {
            for (px in (x.toInt() - radius).coerceAtLeast(0)..(x.toInt() + radius).coerceAtMost(width - 1)) {
                val p = pixels[py * width + px]
                if (condition((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)) found++
            }
        }
        return found
    }

    /** The part of the picture around a place: [halfWidth] pixels to its left and right, [halfHeight] above and below, as far as the picture goes. */
    fun around(x: Float, y: Float, halfWidth: Int, halfHeight: Int = halfWidth): GlPicture {
        val left = (x.toInt() - halfWidth).coerceIn(0, width - 1)
        val right = (x.toInt() + halfWidth).coerceIn(left, width - 1)
        val top = (y.toInt() - halfHeight).coerceIn(0, height - 1)
        val bottom = (y.toInt() + halfHeight).coerceIn(top, height - 1)
        val w = right - left + 1
        return GlPicture(w, bottom - top + 1, IntArray(w * (bottom - top + 1)) { pixels[(top + it / w) * width + left + it % w] })
    }

    /** The share (0..1) of the pixels that fulfil the condition. */
    fun share(condition: (red: Int, green: Int, blue: Int) -> Boolean): Float = count(condition = condition).toFloat() / pixels.size

    /** The mean colour: red, green and blue, 0..255 each. */
    fun mean(): IntArray {
        val sum = LongArray(3)
        for (p in pixels) {
            sum[0] += ((p shr 16) and 0xFF).toLong()
            sum[1] += ((p shr 8) and 0xFF).toLong()
            sum[2] += (p and 0xFF).toLong()
        }
        return IntArray(3) { (sum[it] / pixels.size).toInt() }
    }

    /** The share (0..1) of pixels that differ visibly from those of the other picture. */
    fun difference(other: GlPicture, tolerance: Int = 6): Float {
        require(width == other.width && height == other.height) { "pictures of different sizes" }
        var different = 0
        for (i in pixels.indices) {
            val a = pixels[i]
            val b = other.pixels[i]
            val d = maxOf(
                kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
                kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)),
                kotlin.math.abs((a and 0xFF) - (b and 0xFF)),
            )
            if (d > tolerance) different++
        }
        return different.toFloat() / pixels.size
    }

    fun toBitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

    /** Writes a PNG file (without the help of Android's graphics, which a test may have switched off). */
    fun save(file: File): File {
        file.parentFile?.mkdirs()
        val rows = ByteArrayOutputStream(width * height * 3 + height)
        DeflaterOutputStream(rows, Deflater(Deflater.BEST_SPEED)).use { out ->
            val row = ByteArray(1 + width * 3)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val p = pixels[y * width + x]
                    row[1 + x * 3] = (p shr 16).toByte()
                    row[2 + x * 3] = (p shr 8).toByte()
                    row[3 + x * 3] = p.toByte()
                }
                out.write(row)
            }
        }
        DataOutputStream(file.outputStream().buffered()).use { out ->
            fun chunk(type: String, data: ByteArray) {
                out.writeInt(data.size)
                val body = type.toByteArray(Charsets.US_ASCII) + data
                out.write(body)
                out.writeInt(CRC32().apply { update(body) }.value.toInt())
            }
            out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            val header = ByteArrayOutputStream()
            DataOutputStream(header).run {
                writeInt(width)
                writeInt(height)
                // 8 bits per channel, RGB, no interlacing
                write(byteArrayOf(8, 2, 0, 0, 0))
            }
            chunk("IHDR", header.toByteArray())
            chunk("IDAT", rows.toByteArray())
            chunk("IEND", ByteArray(0))
        }
        return file
    }
}

/**
 * Draws with the app's own OpenGL code on this PC. The renderers call android.opengl.GLES30
 * statically; in a Robolectric test whose configuration names the shadows [RigGles20] and
 * [RigGles30], those calls reach a real OpenGL ES 3 context of Mesa's software renderer
 * (llvmpipe) through LWJGL, and the picture comes back.
 *
 * Needs the libraries libEGL.so.1 and libGLESv2.so.2 (Ubuntu: packages libegl1, libegl-mesa0,
 * libgles2). Where they are missing, [assumeAvailable] skips the test. The environment variable
 * SLICY_GL_RIG=off makes this PC behave like one without them; SLICY_GL_RIG=required makes a PC
 * without them fail those tests instead of skipping them, for the runs that must draw.
 */
object GlRig {
    private class Display(val handle: Long, val description: String)

    private val display: Result<Display> by lazy { runCatching { open() } }

    /** null if this PC can draw, else the reason why it cannot. */
    val unavailable: String? get() = display.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" }

    /** Skips the test that calls it on a PC without the OpenGL libraries (or fails it, with SLICY_GL_RIG=required). */
    fun assumeAvailable() = assumeAvailable(unavailable, required = System.getenv("SLICY_GL_RIG") == "required")

    /** Skips the test if there is a [reason] why the PC cannot draw, or fails it if drawing is [required]. */
    internal fun assumeAvailable(reason: String?, required: Boolean) {
        if (reason == null) return
        val message = "the GL rig needs Mesa's EGL and OpenGL ES libraries (Ubuntu: apt-get install libegl1 libegl-mesa0 libgles2): $reason"
        if (required) throw AssertionError("$message; SLICY_GL_RIG=required does not let the test be skipped")
        assumeTrue(message, false)
    }

    /** Where the tests put their pictures for a person to look at (-PslicyShots=...), or null. */
    val shots: File? = System.getProperty("slicy.shots")?.takeIf { it.isNotBlank() }?.let { File(it) }

    /** Saves the picture into the directory of [shots], if there is one. */
    fun keep(picture: GlPicture, name: String): GlPicture {
        shots?.let { picture.save(File(it, "$name.png")) }
        return picture
    }

    /**
     * Draws one picture: creates a surface of the given size, lets the renderer that [renderer]
     * returns set itself up and draw [frames] times, and returns the last frame. Throws if a
     * shader does not compile, OpenGL reports an error or a framebuffer is incomplete.
     */
    fun draw(width: Int, height: Int, samples: Int = 4, frames: Int = 1, stencil: Boolean = true, renderer: () -> GLSurfaceView.Renderer): GlPicture =
        session(width, height, samples, stencil) {
            start(renderer())
            var picture = frame()
            repeat(frames - 1) { picture = frame() }
            picture
        }

    /**
     * Runs [block] on a thread that has an OpenGL ES 3 context with a surface of the given size.
     * [samples] per pixel are used if the software renderer offers them (see [GlSession.samples]).
     * Without [stencil] the surface is one of those that only have colour and depth, as some phones offer.
     */
    fun <T> session(width: Int, height: Int, samples: Int = 4, stencil: Boolean = true, block: GlSession.() -> T): T {
        val display = this.display.getOrThrow()
        var result: Result<T>? = null
        val thread = Thread({
            result = runCatching {
                val session = GlSession(display.handle, display.description, width, height, samples, stencil)
                try {
                    session.block()
                } finally {
                    session.close()
                }
            }
        }, "gl-rig")
        thread.start()
        thread.join()
        return result!!.getOrThrow()
    }

    private const val EGL_PLATFORM_DEVICE_EXT = 0x313F
    private const val EGL_PLATFORM_SURFACELESS_MESA = 0x31DD

    private fun open(): Display {
        // SLICY_GL_RIG=off: behave like a PC without the OpenGL libraries, to see that nothing else needs them
        if (System.getenv("SLICY_GL_RIG") == "off") Configuration.EGL_LIBRARY_NAME.set("EGL-switched-off")
        // Loads libEGL outside the attempts below: they would swallow the error that names the missing library
        EGL.getFunctionProvider()
        MemoryStack.stackPush().use { stack ->
            var handle = EGL10.EGL_NO_DISPLAY
            var how = ""
            // Mesa's software renderer, also on a PC that has a graphics card: the pictures are the same everywhere
            runCatching {
                val count = stack.mallocInt(1)
                if (EXTDeviceEnumeration.eglQueryDevicesEXT(null as PointerBuffer?, count) && count[0] > 0) {
                    val devices = stack.mallocPointer(count[0])
                    EXTDeviceEnumeration.eglQueryDevicesEXT(devices, count)
                    for (i in 0 until count[0]) {
                        val extensions = EXTDeviceQuery.eglQueryDeviceStringEXT(devices[i], EGL10.EGL_EXTENSIONS).orEmpty()
                        if (handle == EGL10.EGL_NO_DISPLAY && extensions.contains("EGL_MESA_device_software")) {
                            handle = EGL15.eglGetPlatformDisplay(EGL_PLATFORM_DEVICE_EXT, devices[i], null as PointerBuffer?)
                            how = "software device"
                        }
                    }
                }
            }
            if (handle == EGL10.EGL_NO_DISPLAY) {
                runCatching {
                    handle = EGL15.eglGetPlatformDisplay(EGL_PLATFORM_SURFACELESS_MESA, 0L, null as PointerBuffer?)
                    how = "surfaceless"
                }
            }
            if (handle == EGL10.EGL_NO_DISPLAY) {
                handle = EGL10.eglGetDisplay(0L)
                how = "default display"
            }
            check(handle != EGL10.EGL_NO_DISPLAY) { "no EGL display" }
            val major = stack.mallocInt(1)
            val minor = stack.mallocInt(1)
            check(EGL10.eglInitialize(handle, major, minor)) { "eglInitialize failed: 0x${Integer.toHexString(EGL10.eglGetError())}" }
            EGL.createDisplayCapabilities(handle, major[0], minor[0])
            check(EGL12.eglBindAPI(EGL14.EGL_OPENGL_ES_API)) { "no OpenGL ES" }
            return Display(handle, "EGL ${major[0]}.${minor[0]} (${EGL10.eglQueryString(handle, EGL10.EGL_VENDOR)}, $how)")
        }
    }
}

/** A surface and an OpenGL ES 3 context, current on the thread that [GlRig.session] made for it. */
class GlSession internal constructor(
    private val display: Long,
    private val displayName: String,
    val width: Int,
    val height: Int,
    wantedSamples: Int,
    stencil: Boolean,
) {
    private var config = 0L
    private var surface = 0L
    private var context = 0L
    private var debugCallback: GLDebugMessageKHRCallback? = null
    private var renderer: GLSurfaceView.Renderer? = null
    private val problems = ArrayList<String>()

    /** Samples per pixel of the surface (1 = edges are not smoothed). */
    var samples = 1
        private set

    /** Bits of the stencil buffer of the surface (0 = it has none). */
    var stencilBits = 0
        private set

    /** What draws: "OpenGL ES 3.2 Mesa ... | llvmpipe ...". */
    var description = ""
        private set

    /** Messages of the OpenGL implementation that are no errors (hints about speed and the like). */
    val remarks = ArrayList<String>()

    init {
        MemoryStack.stackPush().use { stack ->
            for (attempt in intArrayOf(wantedSamples, 0)) {
                val spec = stack.ints(
                    EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT,
                    EGL12.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                    EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, 24,
                    EGL10.EGL_STENCIL_SIZE, if (stencil) 8 else 0,
                    EGL10.EGL_SAMPLE_BUFFERS, if (attempt > 1) 1 else 0,
                    EGL10.EGL_SAMPLES, if (attempt > 1) attempt else 0,
                    EGL10.EGL_NONE,
                )
                val configs = stack.mallocPointer(1)
                val found = stack.mallocInt(1)
                if (EGL10.eglChooseConfig(display, spec, configs, found) && found[0] > 0) {
                    config = configs[0]
                    break
                }
            }
            check(config != 0L) { "no EGL configuration for OpenGL ES 3 with a depth buffer" }
            surface = EGL10.eglCreatePbufferSurface(display, config, stack.ints(EGL10.EGL_WIDTH, width, EGL10.EGL_HEIGHT, height, EGL10.EGL_NONE))
            check(surface != EGL10.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed: 0x${Integer.toHexString(EGL10.eglGetError())}" }
        }
        current.set(this)
        createContext()
    }

    private fun createContext() {
        MemoryStack.stackPush().use { stack ->
            context = EGL10.eglCreateContext(
                display, config, EGL10.EGL_NO_CONTEXT,
                stack.ints(EGL15.EGL_CONTEXT_MAJOR_VERSION, 3, EGL15.EGL_CONTEXT_OPENGL_DEBUG, EGL10.EGL_TRUE, EGL10.EGL_NONE),
            )
            if (context == EGL10.EGL_NO_CONTEXT) {
                context = EGL10.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, stack.ints(EGL15.EGL_CONTEXT_MAJOR_VERSION, 3, EGL10.EGL_NONE))
            }
            check(context != EGL10.EGL_NO_CONTEXT) { "eglCreateContext failed: 0x${Integer.toHexString(EGL10.eglGetError())}" }
            check(EGL10.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed: 0x${Integer.toHexString(EGL10.eglGetError())}" }
        }
        val capabilities = GLES.createCapabilities()
        check(capabilities.GLES30) { "the context is not OpenGL ES 3" }
        samples = GLES20.glGetInteger(GLES20.GL_SAMPLES).coerceAtLeast(1)
        stencilBits = GLES20.glGetInteger(GLES20.GL_STENCIL_BITS)
        description = "${GLES20.glGetString(GLES20.GL_VERSION)} | ${GLES20.glGetString(GLES20.GL_RENDERER)} | $displayName | $samples samples"
        if (capabilities.GL_KHR_debug) {
            // every error comes with the implementation's own explanation
            val callback = GLDebugMessageKHRCallback.create { _, type, _, _, length, message, _ ->
                val text = GLDebugMessageKHRCallback.getMessage(length, message)
                if (type == KHRDebug.GL_DEBUG_TYPE_ERROR_KHR) problems.add(text) else remarks.add(text)
            }
            debugCallback = callback
            KHRDebug.glDebugMessageCallbackKHR(callback, 0L)
            GLES20.glEnable(KHRDebug.GL_DEBUG_OUTPUT_KHR)
            GLES20.glEnable(KHRDebug.GL_DEBUG_OUTPUT_SYNCHRONOUS_KHR)
        }
    }

    private fun destroyContext() {
        if (context == EGL10.EGL_NO_CONTEXT) return
        EGL10.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
        GLES.setCapabilities(null)
        EGL10.eglDestroyContext(display, context)
        context = EGL10.EGL_NO_CONTEXT
        debugCallback?.free()
        debugCallback = null
    }

    internal fun close() {
        destroyContext()
        if (surface != EGL10.EGL_NO_SURFACE) EGL10.eglDestroySurface(display, surface)
        surface = EGL10.EGL_NO_SURFACE
        current.remove()
    }

    /** Hands the surface to the renderer, as GLSurfaceView does when the view appears. */
    fun start(renderer: GLSurfaceView.Renderer) {
        // without the shadows the calls of the renderer would go nowhere and the picture would stay empty
        check(android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_VERSION) != null) {
            "android.opengl does not reach the rig: the test class needs @Config(shadows = [RigGles20::class, RigGles30::class])"
        }
        this.renderer = renderer
        // The old OpenGL interface and the configuration that GLSurfaceView hands over do not exist on the PC
        // (Robolectric leaves javax.* to the JDK); renderers get their OpenGL from android.opengl anyway.
        renderer.onSurfaceCreated(null, null)
        verify("onSurfaceCreated")
        renderer.onSurfaceChanged(null, width, height)
        verify("onSurfaceChanged")
    }

    /** Lets the renderer draw a frame and returns it. */
    fun frame(): GlPicture {
        val renderer = checkNotNull(this.renderer) { "start() comes first" }
        renderer.onDrawFrame(null)
        verify("onDrawFrame")
        return read()
    }

    /**
     * What happens when Android takes the context away: everything that the renderer has put
     * into OpenGL is gone. [start] has to follow.
     */
    fun loseContext() {
        destroyContext()
        createContext()
        renderer = null
    }

    /** Called by the shadows: something the test has to fail for. */
    internal fun problem(text: String) {
        problems.add(text)
    }

    /** Called by the shadows before something is drawn. */
    internal fun checkFramebuffer(what: String) {
        val status = GLES20.glCheckFramebufferStatus(GLES30.GL_DRAW_FRAMEBUFFER)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) problems.add("$what into an incomplete framebuffer (0x${Integer.toHexString(status)})")
    }

    private fun verify(stage: String) {
        while (true) {
            val error = GLES20.glGetError()
            if (error == GLES20.GL_NO_ERROR) break
            problems.add("glGetError: ${errorName(error)}")
        }
        if (problems.isNotEmpty()) {
            val text = problems.distinct().joinToString("\n")
            problems.clear()
            throw AssertionError("OpenGL problems in $stage:\n$text")
        }
    }

    private fun read(): GlPicture {
        val previousRead = GLES20.glGetInteger(GLES30.GL_READ_FRAMEBUFFER_BINDING)
        val previousDraw = GLES20.glGetInteger(GLES30.GL_DRAW_FRAMEBUFFER_BINDING)
        val previousRenderbuffer = GLES20.glGetInteger(GLES20.GL_RENDERBUFFER_BINDING)
        val scissor = GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST)
        var resolved = 0
        var storage = 0
        val buffer = MemoryUtil.memAlloc(width * height * 4)
        try {
            GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            if (samples > 1) {
                // Reading from a surface with several samples per pixel hands out one of them. What a
                // screen shows is their mean: the surface is copied into a plain one first.
                storage = GLES20.glGenRenderbuffers()
                GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, storage)
                GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES30.GL_RGBA8, width, height)
                resolved = GLES20.glGenFramebuffers()
                GLES20.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, resolved)
                GLES20.glFramebufferRenderbuffer(GLES30.GL_DRAW_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_RENDERBUFFER, storage)
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                GLES30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_NEAREST)
                GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, resolved)
            }
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, previousRead)
            GLES20.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, previousDraw)
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, previousRenderbuffer)
            if (scissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            if (resolved != 0) GLES20.glDeleteFramebuffers(resolved)
            if (storage != 0) GLES20.glDeleteRenderbuffers(storage)
            verify("reading the picture")
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                // OpenGL counts the rows from the bottom
                var source = (height - 1 - y) * width * 4
                for (x in 0 until width) {
                    val r = buffer.get(source).toInt() and 0xFF
                    val g = buffer.get(source + 1).toInt() and 0xFF
                    val b = buffer.get(source + 2).toInt() and 0xFF
                    // the surface of the view is opaque on the phone, whatever its alpha channel holds
                    pixels[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    source += 4
                }
            }
            return GlPicture(width, height, pixels)
        } finally {
            MemoryUtil.memFree(buffer)
        }
    }

    companion object {
        private const val EGL_OPENGL_ES3_BIT = 0x40

        private val current = ThreadLocal<GlSession?>()

        /** The session of the calling thread, or null: then OpenGL calls go nowhere, as usual under Robolectric. */
        internal fun current(): GlSession? = current.get()

        internal fun errorName(error: Int): String = when (error) {
            GLES20.GL_INVALID_ENUM -> "GL_INVALID_ENUM"
            GLES20.GL_INVALID_VALUE -> "GL_INVALID_VALUE"
            GLES20.GL_INVALID_OPERATION -> "GL_INVALID_OPERATION"
            GLES20.GL_INVALID_FRAMEBUFFER_OPERATION -> "GL_INVALID_FRAMEBUFFER_OPERATION"
            GLES20.GL_OUT_OF_MEMORY -> "GL_OUT_OF_MEMORY"
            else -> "0x${Integer.toHexString(error)}"
        }
    }
}
