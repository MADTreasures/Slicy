package io.github.madtreasures.slicy.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A device whose OpenGL gives nothing: the renderers must not crash, and they tell the screen
 * once that the view cannot be drawn. Here it is Robolectric's own stand-in for OpenGL, which
 * hands out shaders that do nothing and no buffers at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NoOpenGlTest {
    @Test
    fun theViewOfThePlateReportsThatItCannotDraw() {
        val failures = ArrayList<String>()
        val renderer = PlateRenderer()
        renderer.onFailure = { failures.add(it) }
        renderer.onSurfaceCreated(null, null)
        renderer.onSurfaceChanged(null, 300, 400)
        repeat(3) { renderer.onDrawFrame(null) }
        assertEquals(listOf("glGenBuffers failed"), failures)
    }

    @Test
    fun aPcWithoutOpenGlSkipsThePicturesUnlessTheyAreRequired() {
        // a PC that can draw: nothing happens either way
        GlRig.assumeAvailable(null, required = false)
        GlRig.assumeAvailable(null, required = true)
        val skipped = assertThrows(AssumptionViolatedException::class.java) { GlRig.assumeAvailable("no libEGL", required = false) }
        assertTrue(skipped.message!!, skipped.message!!.contains("no libEGL") && skipped.message!!.contains("apt-get install"))
        // SLICY_GL_RIG=required: the run that must show the pictures fails instead of going green without them
        val failed = assertThrows(AssertionError::class.java) { GlRig.assumeAvailable("no libEGL", required = true) }
        assertTrue(failed.message!!, failed.message!!.contains("no libEGL") && failed.message!!.contains("SLICY_GL_RIG=required"))
    }

    @Test
    fun theViewOfAJobReportsThatItCannotDraw() {
        val failures = ArrayList<String>()
        var moving = 0
        val renderer = JobRenderer()
        renderer.onFailure = { failures.add(it) }
        renderer.onMoving = { moving++ }
        renderer.progress = JobProgress.height(10f)
        renderer.onSurfaceCreated(null, null)
        renderer.onSurfaceChanged(null, 300, 400)
        repeat(3) { renderer.onDrawFrame(null) }
        assertEquals(listOf("glGenBuffers failed"), failures)
        // and it does not ask for frame after frame
        assertEquals(0, moving)
    }
}
