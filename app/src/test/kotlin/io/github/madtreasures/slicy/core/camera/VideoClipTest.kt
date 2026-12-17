package io.github.madtreasures.slicy.core.camera

import android.app.Application
import android.media.MediaCodec
import android.media.MediaFormat
import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.LanGuard
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.camera.CameraCodec
import io.github.madtreasures.slicy.printerlink.camera.CameraFrame
import io.github.madtreasures.slicy.printerlink.camera.CameraListener
import io.github.madtreasures.slicy.printerlink.camera.CameraStream
import io.github.madtreasures.slicy.printerlink.camera.VideoFormat
import io.github.madtreasures.slicy.printerlink.camera.VideoFrame
import io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip
import io.github.madtreasures.slicy.printerlink.camera.standin.RtspStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.StandInTls
import java.io.File
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Only the hardware codec is replaced. The clips and certificates are from the local test rig. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VideoClipTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun avc() = play(RtpClip.Kind.H264)
    @Test fun hevc() = play(RtpClip.Kind.H265)

    private fun play(kind: RtpClip.Kind) {
        val path = System.getProperty("slicy.lan")
        assumeTrue("needs the LAN stand-in", !path.isNullOrEmpty())
        assumeTrue("needs ffmpeg and ffprobe", RtpClip.ffmpegAvailable())
        val lan = Properties().apply { File(checkNotNull(path)).inputStream().use { load(it) } }
        val clip = RtpClip.of(kind, temp.root)
        val frames = receive(lan, clip)
        assertEquals(clip.frames, frames.size)
        val format = frames.first().format
        assertEquals(clip.width to clip.height, format.width to format.height)
        assertTrue(frames.first().keyFrame)
        assertTrue(frames.count { it.keyFrame } >= 2)

        val sessions = mutableListOf<Recording>()
        VideoInput { Recording(it).also(sessions::add) }.use { input ->
            frames.forEach(input::frame)
            input.reset()
            assertTrue(sessions.single().closed)

            // Miss the initial key frame after a reset. Ignore the orphaned pictures until a
            // complete group arrives. Exercise the same codec with a resolution change mid-stream.
            val orphans = frames.drop(1).takeWhile { !it.keyFrame }
            assertTrue(orphans.isNotEmpty())
            orphans.forEach(input::frame)
            assertEquals(1, sessions.size)
            val remaining = frames.drop(1 + orphans.size)
            assertTrue(remaining.first().keyFrame)
            remaining.forEach(input::frame)
            val resized = smallPicture(format.codec, kind.codec)
            input.frame(resized)
            assertEquals(3, sessions.size)
            assertTrue(sessions[1].closed)
            // Pictures leading the HEVC random access point would need the previous group.
            val recovered = remaining.filter { format.codec != CameraCodec.H265 || it.presentationTimeUs >= remaining.first().presentationTimeUs }
            sessions[1].verify(recovered, kind.codec)
            sessions[2].verify(listOf(resized), kind.codec)
        }
        assertTrue(sessions.all { it.closed })
        sessions.first().verify(frames, kind.codec)
    }

    private fun receive(lan: Properties, clip: RtpClip): List<VideoFrame> {
        val certs = File(lan.getProperty("caPem")).absoluteFile.parentFile
        val tls = StandInTls.serverContext(File(certs, "printer.crt"), File(certs, "printer.key"))
        val host = lan.getProperty("host")
        val frames = mutableListOf<VideoFrame>()
        val done = CountDownLatch(clip.frames)
        RtspStandIn(tls, "test", LanGuard.resolve(host)).use { camera ->
            camera.clip = clip
            val endpoint = PrinterEndpoint(host, lan.getProperty("serial"), "test", lan.getProperty("certSha256"), rtspPort = camera.port)
            val listener = object : CameraListener {
                override fun onFrame(frame: CameraFrame) {
                    if (frame is VideoFrame && done.count > 0) {
                        frames += frame
                        done.countDown()
                    }
                }
            }
            CameraStream(endpoint, listener).use { stream ->
                stream.start(CameraInfo(true, CameraKind.RTSPS, "rtsps://$host:322/streaming/live/1"))
                val complete = done.await(30, TimeUnit.SECONDS)
                assertTrue("Missing " + done.count + " pictures, " + stream.state, complete)
            }
        }
        return frames
    }

    private class UnitBuffer(val data: ByteArray, val time: Long, val flags: Int)

    private inner class Recording(val format: MediaFormat) : VideoCodec {
        val buffers = mutableListOf<UnitBuffer>()
        var closed = false

        override fun queue(data: ByteArray, presentationTimeUs: Long, flags: Int) {
            check(!closed)
            buffers += UnitBuffer(data.copyOf(), presentationTimeUs, flags)
        }

        override fun close() {
            closed = true
        }

        fun verify(expected: List<VideoFrame>, codec: String) {
            val spec = expected.first().format
            assertEquals(spec.codec.mimeType, format.getString(MediaFormat.KEY_MIME))
            assertEquals(spec.width, format.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(spec.height, format.getInteger(MediaFormat.KEY_HEIGHT))
            val configuration = spec.codecSpecificData()
            assertEquals(if (codec == "h264") 2 else 1, configuration.size)
            for ((index, bytes) in configuration.withIndex()) {
                val csd = checkNotNull(format.getByteBuffer("csd-$index")).duplicate()
                assertArrayEquals(bytes, ByteArray(csd.remaining()).also { csd.get(it) })
            }
            assertTrue(!format.containsKey("csd-" + configuration.size))
            assertEquals(expected.size, buffers.size)
            val file = temp.newFile()
            file.outputStream().use { output ->
                for ((i, buffer) in buffers.withIndex()) {
                    assertEquals(expected[i].presentationTimeUs, buffer.time)
                    assertEquals(if (expected[i].keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0, buffer.flags)
                    assertArrayEquals(expected[i].data, buffer.data)
                    output.write(buffer.data)
                }
            }
            // Decode the exact input, including any B-frames with non-monotonic timestamps.
            val output = runTool("ffmpeg", "-v", "error", "-xerror", "-f", codec, "-i", file.path, "-f", "framemd5", "-")
            assertTrue(output, output.lines().any { it.startsWith("#dimensions") && it.endsWith(" " + spec.width + "x" + spec.height) })
            assertEquals(expected.size, output.lines().count { it.startsWith("0,") })
            println("Camera input $codec " + spec.width + "x" + spec.height + " decoded " + buffers.size + " frames")
        }
    }

    /** An independent IDR with new VPS/SPS/PPS as a printer might send after a settings change. */
    private fun smallPicture(codec: CameraCodec, elementary: String): VideoFrame {
        val avc = codec == CameraCodec.H264
        val file = temp.newFile()
        runTool(
            "ffmpeg", "-y", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=320x240", "-frames:v", "1",
            "-c:v", if (avc) "libx264" else "libx265", "-preset", "ultrafast", "-f", elementary, file.path,
        )
        val bytes = file.readBytes()
        val units = bytes.toString(Charsets.ISO_8859_1).split(Regex("\\x00{2,3}\\x01")).filter { it.isNotEmpty() }
        val sets = units.map { it.toByteArray(Charsets.ISO_8859_1) }.filter {
            val byte = it[0].toInt()
            if (avc) (byte and 31) in 7..8 else ((byte shr 1) and 63) in 32..34
        }
        assertEquals(if (avc) 2 else 3, sets.size)
        return VideoFrame(VideoFormat(codec, 320, 240, sets), bytes, true, 3_000_000L, System.nanoTime())
    }

    private fun runTool(vararg args: String): String {
        val log = temp.newFile()
        val process = ProcessBuilder(*args).redirectErrorStream(true).redirectOutput(log).start()
        try {
            assertTrue("ffmpeg timed out", process.waitFor(60, TimeUnit.SECONDS))
            val output = log.readText()
            assertEquals(output, 0, process.exitValue())
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
