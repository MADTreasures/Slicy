package io.github.madtreasures.slicy.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Looper
import androidx.compose.ui.unit.IntSize
import io.github.madtreasures.slicy.core.camera.decodeCameraJpeg
import io.github.madtreasures.slicy.printerlink.camera.CameraCodec
import io.github.madtreasures.slicy.printerlink.camera.JpegFrame
import io.github.madtreasures.slicy.printerlink.camera.VideoFormat
import io.github.madtreasures.slicy.printerlink.camera.VideoFrame
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28, 36], application = Application::class)
class CameraPictureTest {
    private val worker = Executors.newSingleThreadExecutor()
    private val pictures = CameraPictures()

    private fun publish() = shadowOf(Looper.getMainLooper()).idle()

    @After
    fun finish() {
        worker.shutdownNow()
        pictures.close()
        publish()
    }

    private fun jpeg(color: Int, width: Int = 96, height: Int = 48): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val output = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output))
        return output.toByteArray()
    }

    private fun send(vararg frames: ByteArray) {
        worker.submit {
            for (frame in frames) pictures.frame(JpegFrame(frame, System.nanoTime()))
        }.get(15, TimeUnit.SECONDS)
    }

    private fun draw(): Bitmap {
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        pictures.draw(Canvas(image), RectF(0f, 0f, 100f, 100f), Paint())
        return image
    }

    @Test
    fun newestPictureWinsEvenIfTheUiHasNotRunAndTheImageSizeChanges() {
        val red = jpeg(Color.RED)
        val green = jpeg(Color.GREEN)
        val blue = jpeg(Color.BLUE)
        send(red, green, red, blue)
        assertFalse(pictures.ready)
        publish()
        assertTrue(pictures.ready)
        assertFalse(pictures.failed)
        assertEquals(1, pictures.revision)
        assertEquals(IntSize(96, 48), pictures.shown.size)
        val landscape = draw()
        assertEquals(Color.BLACK, landscape.getPixel(50, 23))
        assertTrue(Color.blue(landscape.getPixel(50, 26)) > 240)
        assertTrue(Color.blue(landscape.getPixel(98, 50)) > 240)

        send(red, green, jpeg(Color.GREEN, 48, 96))
        publish()
        assertEquals(2, pictures.revision)
        assertEquals(IntSize(48, 96), pictures.shown.size)
        val portrait = draw()
        assertEquals(Color.BLACK, portrait.getPixel(23, 50))
        assertTrue(Color.green(portrait.getPixel(26, 50)) > 240)
        assertTrue(Color.green(portrait.getPixel(50, 98)) > 240)
        assertTrue(Color.blue(landscape.getPixel(50, 50)) > 240)
    }

    @Test
    fun theDecoderCanFillTheSpareAgainAndLimitsLargeImagesBeforeAllocating() {
        val spare = checkNotNull(decodeCameraJpeg(jpeg(Color.WHITE), null))
        assertTrue(spare.isMutable)
        val reused = checkNotNull(decodeCameraJpeg(jpeg(Color.RED), spare))
        assertSame(spare, reused)
        assertTrue(Color.red(reused.getPixel(12, 12)) > 240)
        assertTrue(Color.blue(reused.getPixel(12, 12)) < 15)
        val large = checkNotNull(decodeCameraJpeg(jpeg(Color.GREEN, 2048, 1280), spare))
        assertEquals(1024, large.width)
        assertEquals(640, large.height)
        assertNull(decodeCameraJpeg(jpeg(Color.WHITE, 4097, 8), null))
        assertNull(decodeCameraJpeg(byteArrayOf(-1, -40, -1, -39), null))
        assertNull(decodeCameraJpeg(byteArrayOf(), null))
    }

    @Test
    fun resetAndCloseDiscardUnpublishedFramesAndCorruptionCanRecover() {
        val red = jpeg(Color.RED)
        send(red)
        pictures.reset()
        publish()
        assertFalse(pictures.ready)
        assertEquals(Color.BLACK, draw().getPixel(50, 50))
        send(byteArrayOf(0))
        publish()
        assertTrue(pictures.failed)
        assertFalse(pictures.ready)
        send(red)
        publish()
        assertFalse(pictures.failed)
        assertTrue(pictures.ready)
        send(jpeg(Color.BLUE))
        pictures.close()
        pictures.reset()
        send(red)
        publish()
        assertFalse(pictures.ready)
        assertFalse(pictures.failed)
        assertEquals(Color.BLACK, draw().getPixel(50, 50))
    }

    @Test
    fun videoRequestsASurfaceBeforeReportingReadyAndReleasesThePreviousPicture() {
        send(jpeg(Color.BLUE))
        publish()
        val format = VideoFormat(CameraCodec.H264, 640, 480, emptyList())
        val frame = VideoFrame(format, byteArrayOf(0, 0, 0, 1, 0x65), true, 0, 0)
        worker.submit { pictures.frame(frame) }.get(10, TimeUnit.SECONDS)
        publish()
        assertNotNull(pictures.shown.video)
        assertFalse(pictures.ready)
        assertEquals(Color.BLACK, draw().getPixel(50, 50))
        pictures.reset()
        send(jpeg(Color.GREEN))
        publish()
        assertNull(pictures.shown.video)
        assertTrue(pictures.ready)
        assertTrue(Color.green(draw().getPixel(50, 50)) > 240)
    }
}
