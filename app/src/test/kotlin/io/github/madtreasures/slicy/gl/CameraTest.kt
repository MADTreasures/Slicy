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

    // --- the view of a print job ----------------------------------------------------------------

    /** Where the eight corners of a box appear: least and greatest x and y, from -1 to 1. */
    private fun pictureOf(camera: Camera, low: FloatArray, high: FloatArray, shape: Float): FloatArray {
        val matrix = Mat4.multiply(camera.projection(shape), camera.view())
        val out = floatArrayOf(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (i in 0 until 8) {
            val p = Mat4.transform(matrix, if (i and 1 == 0) low[0] else high[0], if (i and 2 == 0) low[1] else high[1], if (i and 4 == 0) low[2] else high[2])
            assertTrue("the corner is in front of the viewer", p[3] > 0f)
            out[0] = minOf(out[0], p[0] / p[3])
            out[1] = maxOf(out[1], p[0] / p[3])
            out[2] = minOf(out[2], p[1] / p[3])
            out[3] = maxOf(out[3], p[1] / p[3])
        }
        return out
    }

    private val boxes = listOf(
        // a tall figure, a flat part, a long one, a small one in a corner, an empty plate
        floatArrayOf(72f, 78f, 0f) to floatArrayOf(184f, 178f, 187f),
        floatArrayOf(50f, 50f, 0f) to floatArrayOf(150f, 150f, 2f),
        floatArrayOf(10f, 100f, 0f) to floatArrayOf(310f, 120f, 20f),
        floatArrayOf(2f, 3f, 0f) to floatArrayOf(7f, 9f, 4f),
        floatArrayOf(0f, 0f, 0f) to floatArrayOf(256f, 256f, 51.2f),
    )

    @Test
    fun aJobIsShownCompletelyAndInTheMiddle() {
        for ((low, high) in boxes) {
            for (shape in floatArrayOf(1080f / 1100f, 0.45f, 2.3f)) {
                val camera = Camera.frame(low, high, shape, fill = 0.74f)
                val p = pictureOf(camera, low, high, shape)
                val name = "${high.toList()} in a view of shape $shape: ${p.toList()}"
                // inside the part of the picture that it may take up
                assertTrue(name, p[0] >= -0.745f && p[1] <= 0.745f && p[2] >= -0.745f && p[3] <= 0.745f)
                // as large as that allows, in one direction at least (the viewer does not come closer than 15 mm)
                if (camera.distance > Camera.MIN_DISTANCE) assertTrue(name, maxOf(p[1] - p[0], p[3] - p[2]) > 2f * 0.74f - 0.02f)
                // and in the middle
                assertEquals(name, 0f, (p[0] + p[1]) / 2f, 0.02f)
                assertEquals(name, 0f, (p[2] + p[3]) / 2f, 0.02f)
                assertEquals(Camera.JOB_YAW, camera.yaw, 0f)
            }
        }
    }

    @Test
    fun thePlateUnderAJobIsSeenFromTheSameAngleHoweverTallTheJobIs() {
        for ((low, high) in boxes) {
            val camera = Camera.frame(low, high, 1080f / 1100f, fill = 0.74f)
            // the viewer looks at a point at half the height of the box, and from there down to the plate under it
            assertEquals((low[2] + high[2]) / 2f, camera.targetZ, 0.001f)
            val eye = camera.eye()
            val away = sqrt((eye[0] - camera.targetX) * (eye[0] - camera.targetX) + (eye[1] - camera.targetY) * (eye[1] - camera.targetY))
            val slope = Math.toDegrees(kotlin.math.atan2((eye[2] - low[2]).toDouble(), away.toDouble())).toFloat()
            assertEquals("${high.toList()}", Camera.JOB_SLOPE, slope, 0.3f)
            // so a tall job is looked at more from its side than a flat one
            assertTrue(camera.pitch <= Camera.JOB_SLOPE + 0.01f && camera.pitch >= Camera.MIN_PITCH)
        }
        val tall = Camera.frame(boxes[0].first, boxes[0].second, 1f)
        val flat = Camera.frame(boxes[1].first, boxes[1].second, 1f)
        assertTrue(tall.pitch < flat.pitch - 5f)
    }

    @Test
    fun aJobTurnsAroundItsMiddle() {
        val (low, high) = boxes[0]
        val shape = 1080f / 1100f
        val framed = Camera.frame(low, high, shape, fill = 0.74f)
        val middle = FloatArray(3) { (low[it] + high[it]) / 2f }
        val pivoted = framed.pivotAt(middle[0], middle[1], middle[2])
        // the same picture: the viewer stands where he stood and looks where he looked
        assertArrayEquals(framed.eye(), pivoted.eye(), 0.01f)
        assertEquals(framed.yaw, pivoted.yaw, 0f)
        assertEquals(framed.pitch, pivoted.pitch, 0f)
        assertArrayEquals(pictureOf(framed, low, high, shape), pictureOf(pivoted, low, high, shape), 0.0001f)
        // Turned by a quarter, the middle of the job stays in the middle of the picture. Around the point that the
        // framed view looks at (in front of the job) it swings aside.
        fun seen(camera: Camera): FloatArray {
            val p = Mat4.transform(Mat4.multiply(camera.projection(shape), camera.view()), middle[0], middle[1], middle[2])
            return floatArrayOf(p[0] / p[3], p[1] / p[3])
        }
        val turned = seen(pivoted.orbit(90f, 0f))
        val swung = seen(framed.orbit(90f, 0f))
        assertTrue("${turned.toList()}", abs(turned[0]) < 0.05f && abs(turned[1]) < 0.05f)
        assertTrue("${swung.toList()}", abs(swung[0]) > 0.2f)
        // coming closer, too
        val closer = seen(pivoted.zoom(2f))
        assertTrue("${closer.toList()}", abs(closer[0]) < 0.08f && abs(closer[1]) < 0.08f)
        // a point behind the viewer, or nearer to him than he may come, changes nothing
        val eye = framed.eye()
        val f = framed.forward()
        assertEquals(framed, framed.pivotAt(eye[0] - f[0] * 50f, eye[1] - f[1] * 50f, eye[2] - f[2] * 50f))
        assertEquals(framed, framed.pivotAt(eye[0] + f[0] * 5f, eye[1] + f[1] * 5f, eye[2] + f[2] * 5f))
        assertEquals(framed, framed.pivotAt(Float.NaN, 0f, 0f))
    }

    @Test
    fun aTowerDoesNotTurnTheViewUnderThePlate() {
        // a tower that fills the whole height of the picture: its middle lies as high as the viewer may go
        val low = floatArrayOf(100f, 100f, 0f)
        val high = floatArrayOf(110f, 110f, 340f)
        val camera = Camera.frame(low, high, 0.5f, fill = 1f)
        assertEquals(Camera.MIN_PITCH, camera.pitch, 0f)
        val p = pictureOf(camera, low, high, 0.5f)
        assertTrue(p.toList().toString(), p[0] >= -1.001f && p[1] <= 1.001f && p[2] >= -1.001f && p[3] <= 1.001f)
        assertTrue(camera.eye()[2] > 0f)
    }

    @Test
    fun strangeBoxesGiveAViewAllTheSame() {
        // no size at all, and numbers out of every range
        val point = Camera.frame(floatArrayOf(5f, 5f, 0f), floatArrayOf(5f, 5f, 0f), 1f)
        assertEquals(Camera.MIN_DISTANCE, point.distance, 0f)
        val huge = Camera.frame(floatArrayOf(-1e7f, -1e7f, 0f), floatArrayOf(1e7f, 1e7f, 1e7f), 1f)
        assertEquals(Camera.MAX_DISTANCE, huge.distance, 0f)
        val flatView = Camera.frame(floatArrayOf(0f, 0f, 0f), floatArrayOf(100f, 100f, 100f), 0f)
        val broken = Camera.frame(floatArrayOf(Float.NaN, 0f, Float.NEGATIVE_INFINITY), floatArrayOf(100f, Float.POSITIVE_INFINITY, 100f), Float.NaN)
        val upsideDown = Camera.frame(floatArrayOf(100f, 100f, 50f), floatArrayOf(0f, 0f, 0f), 1f)
        for (camera in listOf(point, huge, flatView, broken, upsideDown)) {
            for (value in listOf(camera.targetX, camera.targetY, camera.targetZ, camera.distance, camera.yaw, camera.pitch)) assertTrue("$camera", value.isFinite())
            assertTrue("$camera", camera.distance in Camera.MIN_DISTANCE..Camera.MAX_DISTANCE && camera.pitch in Camera.MIN_PITCH..Camera.MAX_PITCH)
        }
        assertEquals(Camera.frame(floatArrayOf(0f, 0f, 0f), floatArrayOf(100f, 100f, 50f), 1f), upsideDown)
    }

    @Test
    fun aMatrixAndItsInverseCancelEachOther() {
        val matrices = listOf(
            Mat4.translation(3f, -4f, 5f),
            Mat4.box(1f, 2f, 3f, 4f, 5f, 6f),
            TestModels.placed(128f, 64f, turn = 33f, scale = 1.7f),
            Mat4.multiply(Camera(10f, 20f, 30f, 400f, 40f, 17f).projection(0.8f), Camera(10f, 20f, 30f, 400f, 40f, 17f).view()),
        )
        for (m in matrices) {
            val back = Mat4.invert(m)
            assertNotNull(back)
            val product = Mat4.multiply(back!!, m)
            for (i in 0 until 16) assertEquals(if (i % 5 == 0) 1f else 0f, product[i], 0.001f)
        }
        // a body squeezed flat cannot be brought back
        assertNull(Mat4.invert(Mat4.box(0f, 0f, 0f, 1f, 1f, 0f)))
        assertNull(Mat4.invert(FloatArray(16)))
    }

    @Test
    fun aMirroredBodyIsToldFromATurnedOne() {
        assertTrue(!Mat4.mirrors(Mat4.identity()))
        assertTrue(!Mat4.mirrors(TestModels.placed(5f, 5f, turn = 120f, scale = 2f)))
        assertTrue(Mat4.mirrors(Mat4.box(0f, 0f, 0f, -1f, 1f, 1f)))
        assertTrue(Mat4.mirrors(Mat4.multiply(TestModels.placed(5f, 5f, turn = 120f), Mat4.box(0f, 0f, 0f, 1f, 1f, -2f))))
        // mirrored twice is turned
        assertTrue(!Mat4.mirrors(Mat4.box(0f, 0f, 0f, -1f, -1f, 1f)))
    }
}
