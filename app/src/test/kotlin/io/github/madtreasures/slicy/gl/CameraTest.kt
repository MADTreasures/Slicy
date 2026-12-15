package io.github.madtreasures.slicy.gl

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraTest {
    private val width = 1080
    private val height = 1500
    private val aspect = width.toFloat() / height

    /** Where a point of the scene appears in the view, in pixels from the top left corner. */
    private fun toPixels(camera: Camera, x: Float, y: Float, z: Float): FloatArray {
        val p = Mat4.transform(Mat4.multiply(camera.projection(aspect), camera.view()), x, y, z)
        assertTrue("the point is in front of the viewer", p[3] > 0f)
        return floatArrayOf((p[0] / p[3] + 1f) / 2f * width, (1f - p[1] / p[3]) / 2f * height)
    }

    @Test
    fun matricesApplyTheRightOneFirst() {
        val move = Mat4.translation(10f, 0f, 0f)
        val scale = Mat4.box(0f, 0f, 0f, 2f, 2f, 2f)
        assertArrayEquals(floatArrayOf(12f, 2f, 2f, 1f), Mat4.transform(Mat4.multiply(move, scale), 1f, 1f, 1f), 0f)
        assertArrayEquals(floatArrayOf(22f, 2f, 2f, 1f), Mat4.transform(Mat4.multiply(scale, move), 1f, 1f, 1f), 0f)
        assertArrayEquals(floatArrayOf(15f, 26f, 37f, 1f), Mat4.transform(Mat4.box(5f, 6f, 7f, 10f, 20f, 30f), 1f, 1f, 1f), 0f)
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 1f), Mat4.transform(Mat4.identity(), 3f, 4f, 5f), 0f)
    }

    @Test
    fun theTargetIsInTheMiddleOfThePicture() {
        val camera = Camera(175f, 160f, 20f, 600f, 20f, 38f)
        val p = toPixels(camera, 175f, 160f, 20f)
        assertEquals(width / 2f, p[0], 0.5f)
        assertEquals(height / 2f, p[1], 0.5f)
    }

    @Test
    fun rightIsRightAndUpIsUp() {
        // seen from the front of the printer: x grows to the right, z and y grow upwards in the picture
        val camera = Camera(175f, 160f, 0f, 700f, 0f, 38f)
        val middle = toPixels(camera, 175f, 160f, 0f)
        assertTrue(toPixels(camera, 275f, 160f, 0f)[0] > middle[0] + 10f)
        assertTrue(toPixels(camera, 175f, 160f, 100f)[1] < middle[1] - 10f)
        assertTrue(toPixels(camera, 175f, 260f, 0f)[1] < middle[1] - 10f)
    }

    @Test
    fun aRayLeadsBackToThePointThatIsDrawnThere() {
        val cameras = listOf(
            Camera(175f, 160f, 0f, 700f, 20f, 38f),
            Camera(40f, 300f, 55f, 250f, 215f, 12f),
            Camera(0f, 0f, 0f, 900f, 90f, 89f),
        )
        for (camera in cameras) {
            for ((x, y) in listOf(0f to 0f, 350f to 320f, 120f to 40f, 175f to 160f)) {
                val p = toPixels(camera, x, y, 0f)
                val hit = camera.ray(p[0], p[1], width, height).hitPlane(0f)
                assertNotNull(hit)
                assertEquals(x, hit!![0], 0.1f)
                assertEquals(y, hit[1], 0.1f)
            }
        }
    }

    @Test
    fun fitShowsTheWholePlate() {
        for (shape in listOf(0.45f, 0.6f, 0.72f, 1f, 1.5f, 1.8f, 2.4f)) {
            val camera = Camera.fit(0f, 0f, 350f, 320f, shape)
            val matrix = Mat4.multiply(camera.projection(shape), camera.view())
            for ((x, y) in listOf(0f to 0f, 350f to 0f, 350f to 320f, 0f to 320f)) {
                val p = Mat4.transform(matrix, x, y, 0f)
                assertTrue(p[3] > 0f)
                assertTrue(
                    "corner $x/$y in a view of shape $shape: ${p[0] / p[3]} / ${p[1] / p[3]}",
                    abs(p[0] / p[3]) <= 1f && abs(p[1] / p[3]) <= 1f,
                )
            }
        }
    }

    @Test
    fun turningStaysAboveThePlate() {
        var camera = Camera(0f, 0f, 0f, 500f, 350f, 38f)
        camera = camera.orbit(20f, 80f)
        assertEquals(10f, camera.yaw, 0.001f)
        assertEquals(Camera.MAX_PITCH, camera.pitch, 0f)
        camera = camera.orbit(-30f, -500f)
        assertEquals(340f, camera.yaw, 0.001f)
        assertEquals(Camera.MIN_PITCH, camera.pitch, 0f)
    }

    @Test
    fun zoomingHasLimits() {
        val camera = Camera(0f, 0f, 0f, 500f, 0f, 45f)
        assertEquals(250f, camera.zoom(2f).distance, 0.001f)
        assertEquals(Camera.MIN_DISTANCE, camera.zoom(1e6f).distance, 0f)
        assertEquals(Camera.MAX_DISTANCE, camera.zoom(1e-6f).distance, 0f)
        assertEquals(camera, camera.zoom(0f))
        assertEquals(camera, camera.zoom(-1f))
        assertEquals(camera, camera.zoom(Float.NaN))
    }

    @Test
    fun panningMovesThePictureWithTheFinger() {
        val camera = Camera(175f, 160f, 0f, 600f, 20f, 38f)
        val moved = camera.pan(120f, -80f, height)
        // what was in the middle is now 120 pixels further right and 80 pixels higher
        val p = toPixels(moved, 175f, 160f, 0f)
        assertEquals(width / 2f + 120f, p[0], 0.5f)
        assertEquals(height / 2f - 80f, p[1], 0.5f)
    }

    @Test
    fun raysHitBoxesAndPlanes() {
        val down = Ray(floatArrayOf(5f, 5f, 100f), floatArrayOf(0f, 0f, -1f))
        assertEquals(90f, down.hitBox(0f, 0f, 0f, 10f, 10f, 10f)!!, 0.001f)
        assertNull(down.hitBox(20f, 0f, 0f, 30f, 10f, 10f))
        assertArrayEquals(floatArrayOf(5f, 5f), down.hitPlane(0f), 0.001f)

        val inside = Ray(floatArrayOf(5f, 5f, 5f), Mat4.normalize(floatArrayOf(1f, 1f, 0f)))
        assertEquals(0f, inside.hitBox(0f, 0f, 0f, 10f, 10f, 10f)!!, 0f)
        assertNull("a ray along the plate never meets it", inside.hitPlane(0f))

        val away = Ray(floatArrayOf(5f, 5f, 100f), floatArrayOf(0f, 0f, 1f))
        assertNull(away.hitBox(0f, 0f, 0f, 10f, 10f, 10f))
        assertNull(away.hitPlane(0f))

        val slanted = Ray(floatArrayOf(0f, 0f, 10f), Mat4.normalize(floatArrayOf(1f, 0f, -1f)))
        assertArrayEquals(floatArrayOf(10f, 0f), slanted.hitPlane(0f), 0.001f)
        assertArrayEquals(floatArrayOf(10f, 0f, 0f), slanted.at(sqrt(200f)), 0.001f)
        assertEquals(sqrt(2f) * 4f, slanted.hitBox(4f, -1f, 0f, 20f, 1f, 20f)!!, 0.001f)
    }
}
