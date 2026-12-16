package io.github.madtreasures.slicy.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The rig itself: that it draws what the app's code asks for, and that it does not keep quiet about mistakes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RigGles20::class, RigGles30::class])
class GlRigTest {
    @Before
    fun needsOpenGl() = GlRig.assumeAvailable()

    /** A renderer made of two pieces of code. */
    private class Probe(val created: () -> Unit = {}, val frame: (width: Int, height: Int) -> Unit = { _, _ -> }) : GLSurfaceView.Renderer {
        private var width = 0
        private var height = 0

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = created()

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            this.width = width
            this.height = height
            GLES30.glViewport(0, 0, width, height)
        }

        override fun onDrawFrame(gl: GL10?) = frame(width, height)
    }

    /** What the rig complains about, or null if it lets the renderer pass. */
    private fun complaint(renderer: GLSurfaceView.Renderer): String? = try {
        GlRig.draw(64, 64) { renderer }
        null
    } catch (e: AssertionError) {
        e.message.orEmpty()
    }

    private fun cubeOnThePlate(selected: Boolean = true): RenderInput {
        val (scene, meshes) = TestModels.scene(
            TestModels.h2dBed,
            listOf(TestModels.cube(40f) to listOf(TestModels.Copy(TestModels.placed(150f, 140f)))),
        )
        return RenderInput(scene = scene, meshes = meshes, filamentColors = intArrayOf(0xFF3D7BFF.toInt()), selectedObject = if (selected) 0 else -1)
    }

    private fun plateRenderer(input: RenderInput, failure: (String) -> Unit) = PlateRenderer().also { renderer ->
        renderer.onFailure = failure
        renderer.input = input
        renderer.camera = Camera.fit(0f, 0f, 350f, 320f, 1080f / 1100f)
        renderer.density = 2.75f
        input.meshes.getOrNull(input.selectedObject)?.let { renderer.outlines = mapOf(it.id to MeshEdges.outline(it.data.positions, it.data.indices)) }
    }

    @Test
    fun theRendererOfTheAppDrawsOnThisPc() {
        var failure: String? = null
        var description = ""
        var samples = 0
        val picture = GlRig.session(1080, 1100) {
            description = this.description
            samples = this.samples
            start(plateRenderer(cubeOnThePlate()) { failure = it })
            frame()
        }
        println("drawn by: $description")
        GlRig.keep(picture, "rig-first")
        assertNull("the renderer failed: $failure", failure)
        assertTrue("OpenGL ES 3 was asked for: $description", description.startsWith("OpenGL ES 3"))
        val background = picture[2, 2]
        val different = picture.count { r, g, b -> (0xFF shl 24) or (r shl 16) or (g shl 8) or b != background }
        assertTrue("only $different pixels differ from the background", different > picture.width * picture.height / 5)
        // the blue cube
        assertTrue(picture.count { r, g, b -> b > 150 && b > r + 60 && b > g + 40 } > 3000)
        assumeTrue("this PC smooths no edges", samples >= 4)
    }

    @Test
    fun thePictureIsTheRightWayUp() {
        val picture = GlRig.draw(40, 30, samples = 0) {
            Probe { width, height ->
                GLES30.glClearColor(0f, 0f, 1f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                // OpenGL counts from the bottom left corner
                GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                GLES30.glScissor(0, 0, width / 2, height / 2)
                GLES30.glClearColor(1f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            }
        }
        assertEquals(40, picture.width)
        assertEquals(30, picture.height)
        assertEquals(0xFFFF0000.toInt(), picture[3, 27])
        assertEquals(0xFF0000FF.toInt(), picture[3, 3])
        assertEquals(0xFF0000FF.toInt(), picture[36, 27])
        assertEquals(20 * 15, picture.count { r, _, b -> r == 255 && b == 0 })
    }

    @Test
    fun edgesAreSmoothedIfThePcCanDoIt() {
        fun slanted(samples: Int): Pair<Int, GlPicture> = GlRig.session(64, 64, samples) {
            start(
                Probe(created = {}) { _, _ ->
                    GLES30.glClearColor(0f, 0f, 0f, 1f)
                    GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                    val program = Program(
                        "#version 300 es\nlayout(location = 0) in vec2 a_pos;\nvoid main() { gl_Position = vec4(a_pos.x * 1.7 - 0.9, a_pos.y * 1.9 - 0.8 - a_pos.x, 0.0, 1.0); }",
                        "#version 300 es\nprecision mediump float;\nout vec4 o_color;\nvoid main() { o_color = vec4(1.0); }",
                    )
                    program.use()
                    Quad().draw()
                },
            )
            Pair(this.samples, frame())
        }
        val (plainSamples, plain) = slanted(0)
        assertEquals(1, plainSamples)
        assertEquals(0, plain.count { r, _, _ -> r in 1..254 })
        assertTrue(plain.count { r, _, _ -> r == 255 } > 500)
        val (samples, smooth) = slanted(4)
        assumeTrue("this PC smooths no edges", samples >= 4)
        assertTrue(smooth.count { r, _, _ -> r in 1..254 } > 30)
    }

    @Test
    fun aShaderThatDoesNotCompileFailsTheTest() {
        val text = complaint(
            Probe(created = {
                // what a renderer does that does not look at the result
                val shader = GLES30.glCreateShader(GLES30.GL_FRAGMENT_SHADER)
                GLES30.glShaderSource(shader, "#version 300 es\nprecision mediump float;\nout vec4 o_color;\nvoid main() { o_color = vec4(nothing); }")
                GLES30.glCompileShader(shader)
            }),
        )
        assertNotNull("the rig has not noticed the shader", text)
        assertTrue(text, text!!.contains("onSurfaceCreated") && text.contains("a shader does not compile") && text.contains("nothing"))
    }

    @Test
    fun aProgramThatDoesNotLinkFailsTheTest() {
        val text = complaint(
            Probe(created = {
                fun shader(type: Int, source: String): Int {
                    val shader = GLES30.glCreateShader(type)
                    GLES30.glShaderSource(shader, source)
                    GLES30.glCompileShader(shader)
                    return shader
                }
                val program = GLES30.glCreateProgram()
                GLES30.glAttachShader(program, shader(GLES30.GL_VERTEX_SHADER, "#version 300 es\nvoid main() { gl_Position = vec4(0.0); }"))
                // asks for something that the vertex shader does not hand over
                GLES30.glAttachShader(
                    program,
                    shader(GLES30.GL_FRAGMENT_SHADER, "#version 300 es\nprecision mediump float;\nin vec4 v_missing;\nout vec4 o_color;\nvoid main() { o_color = v_missing; }"),
                )
                GLES30.glLinkProgram(program)
            }),
        )
        assertNotNull("the rig has not noticed the program", text)
        assertTrue(text, text!!.contains("a program does not link"))
    }

    @Test
    fun theAppsOwnCheckOfAShaderIsNotEnoughToPass() {
        // the renderers of the app catch what goes wrong and tell the screen; in a test that is a failure all the same
        var told: String? = null
        val text = complaint(
            Probe(created = {
                try {
                    Program(Shaders.BODY_VERTEX, "#version 300 es\nprecision mediump float;\nout vec4 o_color;\nvoid main() { o_color = vec4(oops); }")
                } catch (e: IllegalStateException) {
                    told = e.message
                }
            }),
        )
        assertTrue(told, told!!.startsWith("Shader: "))
        assertNotNull(text)
        assertTrue(text, text!!.contains("a shader does not compile"))
    }

    @Test
    fun anErrorOfOpenGlFailsTheTest() {
        val text = complaint(Probe { _, _ -> GLES30.glEnable(0x1234) })
        assertNotNull("the rig has not noticed the error", text)
        assertTrue(text, text!!.contains("onDrawFrame") && text.contains("GL_INVALID_ENUM"))
    }

    @Test
    fun drawingIntoAnUnfinishedFramebufferFailsTheTest() {
        val text = complaint(
            Probe { _, _ ->
                val id = IntArray(1)
                GLES30.glGenFramebuffers(1, id, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, id[0])
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            },
        )
        assertNotNull("the rig has not noticed the framebuffer", text)
        assertTrue(text, text!!.contains("glClear into an incomplete framebuffer"))
    }

    @Test
    fun aRendererThatMakesNoMistakePasses() {
        assertNull(complaint(Probe { _, _ -> GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT) }))
        assertNull(complaint(plateRenderer(cubeOnThePlate()) {}))
        assertNull(complaint(JobRenderer()))
    }

    @Test
    fun withoutTheShadowsNothingIsDrawnAndTheRigSaysSo() {
        // on a thread of the rig the calls arrive; on this one they go nowhere, as in every other test
        assertEquals(0, GLES30.glCreateProgram())
        assertNull(GLES30.glGetString(GLES30.GL_VERSION))
        val version = GlRig.session(8, 8) { GLES30.glGetString(GLES30.GL_VERSION) }
        assertTrue(version, version.startsWith("OpenGL ES 3"))
    }

    @Test
    fun afterTheContextWasLostTheViewOfThePlateDrawsTheSameAgain() {
        val failures = ArrayList<String>()
        val input = cubeOnThePlate()
        val (before, after) = GlRig.session(540, 550) {
            val renderer = plateRenderer(input) { failures.add(it) }
            start(renderer)
            val first = frame()
            // Android takes the context away (the app was in the background for long): everything in OpenGL is gone
            loseContext()
            start(renderer)
            Pair(first, frame())
        }
        assertEquals(emptyList<String>(), failures)
        assertEquals(0f, before.difference(after, tolerance = 0), 0f)
        assertTrue(before.count { r, g, b -> b > 150 && b > r + 60 && b > g + 40 } > 800)
    }

    @Test
    fun afterTheContextWasLostTheViewOfAJobDrawsTheSameAgain() {
        val failures = ArrayList<String>()
        val fox = TestModels.fox(3, faceted = true)
        val geometry = JobGeometry(JobScene(bed = TestModels.squareBed(256.0), meshes = listOf(JobMesh(fox.positions, fox.indices, TestModels.placed(128f, 128f)))))
        val (before, after) = GlRig.session(540, 550) {
            val renderer = JobRenderer()
            renderer.onFailure = { failures.add(it) }
            renderer.geometry = geometry
            renderer.camera = Camera.frame(geometry.low, geometry.high, 540f / 550f, JobView.FILL)
            renderer.progress = JobProgress.height(50f)
            start(renderer)
            val first = frame()
            loseContext()
            start(renderer)
            Pair(first, frame())
        }
        assertEquals(emptyList<String>(), failures)
        assertEquals(0f, before.difference(after, tolerance = 0), 0f)
        assertTrue(before.count { r, g, b -> b > 150 && g > 150 && r < 140 } > 800)
    }

    @Test
    fun theOutlineOfAnObjectThatTheViewNoLongerKeepsLeavesTheGpu() {
        // two cubes, chosen one after the other
        val (scene, meshes) = TestModels.scene(
            TestModels.h2dBed,
            listOf(
                TestModels.cube(40f) to listOf(TestModels.Copy(TestModels.placed(100f, 140f))),
                TestModels.cube(30f) to listOf(TestModels.Copy(TestModels.placed(220f, 140f))),
            ),
        )
        val colors = intArrayOf(0xFF3D7BFF.toInt(), 0xFFFF7A1A.toInt())
        val lines = meshes.associate { it.id to MeshEdges.outline(it.data.positions, it.data.indices) }
        val failures = ArrayList<String>()
        val held = GlRig.session(270, 275) {
            val renderer = PlateRenderer()
            renderer.onFailure = { failures.add(it) }
            renderer.camera = Camera.fit(0f, 0f, 350f, 320f, 270f / 275f)
            renderer.density = 2.75f
            renderer.outlines = lines
            renderer.input = RenderInput(scene = scene, meshes = meshes, filamentColors = colors, selectedObject = 0)
            start(renderer)
            frame()
            val first = renderer.outlinesHeld
            renderer.input = RenderInput(scene = scene, meshes = meshes, filamentColors = colors, selectedObject = 1)
            frame()
            val both = renderer.outlinesHeld
            // the view lets go of the outline of the first cube (it keeps only those of the last objects chosen)
            renderer.outlines = mapOf(meshes[1].id to lines.getValue(meshes[1].id))
            frame()
            val second = renderer.outlinesHeld
            // and an outline worked out anew replaces the one before
            renderer.outlines = mapOf(meshes[1].id to MeshEdges.outline(meshes[1].data.positions, meshes[1].data.indices))
            frame()
            listOf(first, both, second, renderer.outlinesHeld)
        }
        assertEquals(emptyList<String>(), failures)
        assertEquals(listOf(1, 2, 1, 1), held)
    }

    @Test
    fun aSurfaceWithoutStencilShowsTheSelectionToo() {
        fun cyan(picture: GlPicture) = picture.count { r, g, b -> g > 170 && b > 170 && r < 120 }
        val failures = ArrayList<String>()
        var bits = -1
        val plain = GlRig.session(540, 550, stencil = false) {
            bits = stencilBits
            start(plateRenderer(cubeOnThePlate()) { failures.add(it) })
            frame()
        }
        assertEquals(emptyList<String>(), failures)
        assumeTrue("this PC has no surface without stencil ($bits bits)", bits == 0)
        val unselected = GlRig.session(540, 550, stencil = false) {
            start(plateRenderer(cubeOnThePlate(selected = false)) { failures.add(it) })
            frame()
        }
        val masked = GlRig.draw(540, 550) { plateRenderer(cubeOnThePlate()) { failures.add(it) } }
        assertEquals(emptyList<String>(), failures)
        GlRig.keep(plain, "plate-selection-without-stencil")
        // the line of light around the cube is there in both; without the stencil it also runs over the cube
        assertTrue("${cyan(plain)} / ${cyan(unselected)}", cyan(plain) > cyan(unselected) + 300)
        assertTrue("${cyan(masked)} / ${cyan(unselected)}", cyan(masked) > cyan(unselected) + 300)
    }
}
