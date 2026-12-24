package io.github.madtreasures.slicy.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Zooming into the picture of the camera: two fingers zoom around the place between them, a
 * finger moves the picture, a double tap zooms in and out. The picture never leaves an edge of
 * its space empty that it could cover.
 */
class CameraZoomTest {
    private val video = IntSize(1920, 1080)

    // a phone upright: the picture fills the width
    private val upright = Size(1080f, 2400f)
    private val uprightPicture = CameraZoom.fitted(upright, video)

    // a phone on its side: the picture fills the height and leaves a bar at each side
    private val sideways = Size(2400f, 1080f)
    private val sidewaysPicture = CameraZoom.fitted(sideways, video)

    private fun assertOffset(expected: Offset, actual: Offset) {
        assertEquals("x of $actual", expected.x, actual.x, 0.01f)
        assertEquals("y of $actual", expected.y, actual.y, 0.01f)
    }

    @Test
    fun thePictureIsFittedIntoItsSpace() {
        assertEquals(Size(1080f, 607.5f), uprightPicture)
        assertEquals(Size(1920f, 1080f), sidewaysPicture)
        // before the first picture nothing is known of its proportions: the space is taken
        assertEquals(upright, CameraZoom.fitted(upright, IntSize.Zero))
    }

    @Test
    fun atFirstTheWholePictureIsShown() {
        val zoom = CameraZoom()
        assertEquals(1f, zoom.scale)
        assertFalse(zoom.zoomed)
        assertOffset(Offset.Zero, zoom.shown(upright, uprightPicture))
    }

    @Test
    fun twoFingersInTheMiddleZoomAroundTheMiddle() {
        val zoom = CameraZoom()
        zoom.change(Offset(540f, 1200f), Offset.Zero, 2f, upright, uprightPicture)
        assertEquals(2f, zoom.scale)
        assertTrue(zoom.zoomed)
        assertOffset(Offset.Zero, zoom.shown(upright, uprightPicture))
    }

    @Test
    fun whatIsUnderTheFingersStaysUnderTheFingers() {
        val zoom = CameraZoom()
        // 100 px right of the middle of the picture, 50 px above it
        val fingers = Offset(540f + 100f, 1200f - 50f)
        zoom.change(fingers, Offset.Zero, 5f, upright, uprightPicture)
        // the middle of the picture has moved away from the fingers by four times as much
        assertOffset(Offset(-400f, 200f), zoom.shown(upright, uprightPicture))

        // and moving the fingers moves the picture with them
        zoom.change(fingers, Offset(50f, -30f), 1f, upright, uprightPicture)
        assertOffset(Offset(-350f, 170f), zoom.shown(upright, uprightPicture))

        // zooming out again around the same place brings the picture back to where it was
        zoom.change(fingers + Offset(50f, -30f), Offset(-50f, 30f), 0.2f, upright, uprightPicture)
        assertEquals(1f, zoom.scale, 0.001f)
        assertOffset(Offset.Zero, zoom.shown(upright, uprightPicture))
    }

    @Test
    fun thePictureIsNeverSmallerThanItsSpaceAllowsNorEndlesslyLarge() {
        val zoom = CameraZoom()
        zoom.change(Offset(540f, 1200f), Offset.Zero, 0.2f, upright, uprightPicture)
        assertEquals(1f, zoom.scale)
        repeat(10) { zoom.change(Offset(540f, 1200f), Offset.Zero, 3f, upright, uprightPicture) }
        assertEquals(CameraZoom.LARGEST, zoom.scale)
        // nonsense from a broken gesture changes nothing
        zoom.change(Offset(540f, 1200f), Offset.Zero, Float.NaN, upright, uprightPicture)
        zoom.change(Offset(540f, 1200f), Offset.Zero, 0f, upright, uprightPicture)
        zoom.change(Offset(540f, 1200f), Offset.Zero, 2f, Size.Zero, uprightPicture)
        assertEquals(CameraZoom.LARGEST, zoom.scale)
    }

    @Test
    fun thePictureCannotBeMovedOffItsSpace() {
        val zoom = CameraZoom()
        zoom.change(Offset(540f, 1200f), Offset.Zero, 2f, upright, uprightPicture)
        // twice as wide as the space: half a width of play to each side. Still less high than
        // the space: no play up and down, the picture stays in the middle.
        zoom.change(Offset(540f, 1200f), Offset(5000f, 5000f), 1f, upright, uprightPicture)
        assertOffset(Offset(540f, 0f), zoom.shown(upright, uprightPicture))
        zoom.change(Offset(540f, 1200f), Offset(-9000f, -9000f), 1f, upright, uprightPicture)
        assertOffset(Offset(-540f, 0f), zoom.shown(upright, uprightPicture))
    }

    @Test
    fun aPictureThatIsNotZoomedInCannotBeMoved() {
        val zoom = CameraZoom()
        zoom.change(Offset(540f, 1200f), Offset(300f, 300f), 1f, upright, uprightPicture)
        assertOffset(Offset.Zero, zoom.shown(upright, uprightPicture))
    }

    @Test
    fun turningThePhoneKeepsTheZoomAndLimitsThePlaceAnew() {
        val zoom = CameraZoom()
        zoom.change(Offset(540f, 1200f), Offset.Zero, 4f, upright, uprightPicture)
        zoom.change(Offset(540f, 1200f), Offset(-5000f, -5000f), 1f, upright, uprightPicture)
        assertOffset(Offset(-1620f, -15f), zoom.shown(upright, uprightPicture))
        // on its side the space is another one: the same zoom, and a place that fits it
        assertEquals(4f, zoom.scale)
        assertOffset(Offset(-1620f, -15f), zoom.shown(sideways, sidewaysPicture))
        val small = Size(600f, 300f)
        assertOffset(Offset(-766.67f, -15f), zoom.shown(small, CameraZoom.fitted(small, video)))
    }

    @Test
    fun aDoubleTapOnAPhoneOnItsSideFillsTheScreenAndTheNextShowsAllAgain() {
        val zoom = CameraZoom()
        zoom.toggle(Offset(1200f, 540f), sideways, sidewaysPicture)
        assertEquals(1.25f, zoom.scale, 0.001f)
        // as wide as the screen now: nothing of the width is cut off, a part above and below
        assertEquals(sideways.width, sidewaysPicture.width * zoom.scale, 0.01f)

        zoom.toggle(Offset(1200f, 540f), sideways, sidewaysPicture)
        assertEquals(1f, zoom.scale)
        assertOffset(Offset.Zero, zoom.shown(sideways, sidewaysPicture))
    }

    @Test
    fun aDoubleTapOnAnUprightPhoneZoomsInOnThePlaceOfTheTap() {
        val zoom = CameraZoom()
        // filling the height would show a narrow strip of the picture only
        val tap = Offset(540f + 300f, 1200f)
        zoom.toggle(tap, upright, uprightPicture)
        assertEquals(CameraZoom.CLOSER, zoom.scale)
        assertOffset(Offset(-450f, 0f), zoom.shown(upright, uprightPicture))

        zoom.toggle(tap, upright, uprightPicture)
        assertFalse(zoom.zoomed)
    }
}
