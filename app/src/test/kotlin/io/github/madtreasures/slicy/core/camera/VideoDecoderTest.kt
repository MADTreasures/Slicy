package io.github.madtreasures.slicy.core.camera

import android.app.Application
import android.graphics.SurfaceTexture
import android.media.MediaFormat
import android.view.Surface
import io.github.madtreasures.slicy.printerlink.camera.CameraCodec
import io.github.madtreasures.slicy.printerlink.camera.CameraStream
import io.github.madtreasures.slicy.printerlink.camera.VideoFormat
import io.github.madtreasures.slicy.printerlink.camera.VideoFrame
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real decoder worker and lifecycle, recording codecs instead of a phone's hardware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VideoDecoderTest {
    private val format = VideoFormat(CameraCodec.H264, 640, 360, listOf(byteArrayOf(0x67, 1), byteArrayOf(0x68, 2)))
    private val events = LinkedBlockingQueue<String>()
    private val textures = mutableListOf<SurfaceTexture>()
    private val surfaces = mutableListOf<Surface>()
    private val onSize = { w: Int, h: Int -> events.put("size $w $h") }
    private val onFailure = { events.put("failed") }
    private val opened = LinkedBlockingQueue<Recording>()

    private fun surface(): Surface {
        val texture = SurfaceTexture(false).also { textures.add(it) }
        return Surface(texture).also { surfaces.add(it) }
    }

    @After
    fun release() {
        surfaces.forEach { it.release() }
        textures.forEach { it.release() }
    }

    private fun frame(t: Long, key: Boolean = false, data: ByteArray = byteArrayOf(1)) =
        VideoFrame(format, data, key, t, 0)

    private fun expect(vararg expected: String) {
        for (event in expected) assertEquals(event, events.poll(10, TimeUnit.SECONDS))
    }

    private inner class Recording(
        val surface: Surface,
        val rendered: (Int, Int) -> Unit,
        val accept: (Long) -> Unit = {},
    ) : VideoCodec {
        override fun queue(data: ByteArray, presentationTimeUs: Long, flags: Int) {
            events.put("frame $presentationTimeUs")
            accept(presentationTimeUs)
        }

        override fun close() = events.put("closed")
    }

    private fun decoder() = VideoDecoder(onSize, onFailure) { _, surface, _, rendered ->
        Recording(surface, rendered).also { opened.put(it) }
    }

    @Test
    fun waitsForSurfaceKeepsTheNewestGroupAndInvalidatesDetachedCallbacks() {
        val one = surface()
        val two = surface()
        decoder().use { decoder ->
            decoder.frame(frame(0, true))
            decoder.frame(frame(1))
            decoder.frame(frame(2, true))
            decoder.frame(frame(3))
            decoder.surface(one)
            expect("frame 2", "frame 3")
            val initial = opened.remove()
            assertEquals(one, initial.surface)
            initial.rendered(640, 360)
            expect("size 640 360")

            decoder.surface(one)
            decoder.frame(frame(4))
            expect("frame 4")
            decoder.surface(null)
            initial.rendered(100, 100)
            expect("closed")
            decoder.surface(two)
            decoder.frame(frame(5))
            decoder.frame(frame(6, true))
            expect("frame 6")
            val next = opened.remove()
            assertEquals(two, next.surface)
            decoder.reset()
            next.rendered(100, 100)
            expect("closed")
            decoder.frame(frame(7))
            decoder.frame(frame(8, true))
            expect("frame 8")
        }
        expect("closed")
        assertNull(events.poll())
    }

    @Test
    fun neitherABurstNorLargePicturesCanOverflowTheQueueWhileWaitingForASurface() {
        decoder().use { decoder ->
            decoder.frame(frame(0, true))
            repeat(CameraStream.MAX_QUEUED_FRAMES) { decoder.frame(frame(1)) }
            decoder.surface(surface())
            decoder.frame(frame(2))
            decoder.frame(frame(3, true))
            expect("frame 3")
            decoder.surface(null)
            expect("closed")
            val large = ByteArray((CameraStream.MAX_QUEUED_BYTES / 2).toInt() + 1)
            decoder.frame(frame(4, true, large))
            decoder.frame(frame(5, false, large))
            decoder.surface(surface())
            decoder.frame(frame(6))
            decoder.frame(frame(7, true))
            expect("frame 7")
        }
        expect("closed")
    }

    @Test
    fun retriesTransientErrorsOnceUntilAnImageAndStopsOnUnsupportedCodecsUntilReset() {
        var unsupported = false
        VideoDecoder(onSize, onFailure) { _, surface, _, rendered ->
            if (unsupported) throw UnsupportedOperationException()
            Recording(surface, rendered) { if (it == 3L) rendered(640, 360) else error("decoder rejected input") }
        }.use { decoder ->
            decoder.surface(surface())
            decoder.frame(frame(1, true))
            decoder.frame(frame(2))
            decoder.frame(frame(3, true))
            expect("frame 1", "closed", "frame 3", "size 640 360")
            decoder.frame(frame(4))
            decoder.frame(frame(5, true))
            expect("frame 4", "closed", "frame 5", "closed", "failed")
            decoder.frame(frame(6, true))
            unsupported = true
            decoder.reset()
            decoder.frame(frame(7, true))
            expect("failed")
            unsupported = false
            decoder.reset()
            decoder.frame(frame(3, true))
            expect("frame 3", "size 640 360")
        }
        expect("closed")
    }

    @Test
    fun outputIsDrainedEvenWithoutAnotherFrame() {
        VideoDecoder(onSize, onFailure) { _, _, _, rendered ->
            object : VideoCodec {
                var polls = 0
                override fun queue(data: ByteArray, presentationTimeUs: Long, flags: Int) {}
                override fun drain() {
                    if (++polls == 2) rendered(480, 270)
                }
                override fun close() = events.put("closed")
            }
        }.use { decoder ->
            decoder.surface(surface())
            decoder.frame(frame(1, true))
            expect("size 480 270")
        }
        expect("closed")
    }

    @Test
    fun closingDoesNotWaitForABlockedCodecAndLateEventsAreIgnored() {
        val unblock = CountDownLatch(1)
        val decoder = VideoDecoder(onSize, onFailure) { _, surface, current, rendered ->
            Recording(surface, rendered) {
                if (unblock.await(10, TimeUnit.SECONDS) && !current()) events.put("invalidated")
                rendered(480, 270)
                throw UnsupportedOperationException()
            }
        }
        decoder.surface(surface())
        decoder.frame(frame(1, true))
        try {
            expect("frame 1")
            decoder.close()
        } finally {
            unblock.countDown()
        }
        expect("invalidated", "closed")
        decoder.frame(frame(2, true))
        decoder.close()
        assertNull(events.poll(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun sameDimensionsWithDifferentParameterSetsAlsoRequireAKeyFrameAndReconfiguration() {
        val other = VideoFormat(CameraCodec.H264, 640, 360, listOf(byteArrayOf(0x67, 2), byteArrayOf(0x68, 2)))
        val target = surface()
        VideoInput { Recording(target, onSize) }.use { input ->
            input.frame(frame(9, true))
            input.frame(VideoFrame(other, byteArrayOf(1), false, 10, 0))
            input.frame(VideoFrame(other, byteArrayOf(2), true, 11, 0))
        }
        expect("frame 9", "closed", "frame 11", "closed")
    }

    @Test
    fun atLocalHevcRestartSkipLeadingPicturesEvenWhenEveryTimestampIsZero() {
        val source = VideoFormat(CameraCodec.H265, 0, 0, emptyList())
        val seen = mutableListOf<Int>()
        VideoInput { config ->
            assertTrue(config.getInteger(MediaFormat.KEY_WIDTH) > 0 && config.getInteger(MediaFormat.KEY_HEIGHT) > 0)
            object : VideoCodec {
                override fun queue(data: ByteArray, presentationTimeUs: Long, flags: Int) {
                    assertEquals(0L, presentationTimeUs)
                    seen += data.last().toInt()
                }
                override fun close() {}
            }
        }.use { input ->
            fun send(type: Int) {
                val data = byteArrayOf(0, 0, 0, 1, 70, 1, 0, 0, 0, 1, (type * 2).toByte(), 1, type.toByte())
                input.frame(VideoFrame(source, data, type == 21, 0, 0))
            }
            listOf(21, 6, 7, 8, 9, 1, 21, 8, 1).forEach(::send)
            assertEquals(listOf(21, 1, 21, 8, 1), seen)
        }
    }

    @Test
    fun useVisibleSizeFromTheOutputFormat() {
        val output = MediaFormat.createVideoFormat("video/avc", 720, 416)
        assertEquals(720 to 416, output.videoSize())
        output.setInteger("crop-left", 8)
        output.setInteger("crop-right", 711)
        output.setInteger("crop-top", 0)
        output.setInteger("crop-bottom", 395)
        assertEquals(704 to 396, output.videoSize())
    }
}
