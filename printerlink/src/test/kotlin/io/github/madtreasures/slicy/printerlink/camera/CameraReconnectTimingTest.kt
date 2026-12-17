package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraReconnectTimingTest : CameraItBase("platform") {
    @Test
    fun shortStreamsKeepShowingPicturesInsteadOfWaitingForThirtySeconds() {
        val clip = clip(RtpClip.Kind.H264)
        val server = rtsp().apply {
            loop = true
            closeAfterPackets = 2 * clip.packets.size
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events, CameraStream.Timing())
        stream.start(CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "rtsps://${config.host}:322/streaming/live/1"))
        waitFor("six short streams", 45_000) { sessions(events).count { it.firstPicture != null } >= 6 }
        closePromptly(stream, events)
        val connections = sessions(events).take(6)
        val delays = waits(connections)
        val elapsed = (connections.last().connecting - connections.first().connecting) / 1_000_000
        val playing = connections.take(5).sumOf { it.picturesMs }
        println("Short RTSP sessions: waits $delays ms, pictures $playing of $elapsed ms")
        assertEquals(5, delays.size)
        for ((actual, expected) in delays.zip(listOf(1000L, 2000L, 4000L, 5000L, 5000L))) {
            assertTrue("waits $delays", actual in (expected - 100)..(expected + 800))
        }
        assertTrue("picture share $playing / $elapsed", playing > elapsed * 0.40)
    }

    @Test
    fun noPictureKeepsTheLongBackoff() {
        val timing = CameraStream.Timing()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), (0..6).map(timing.backoffMs))
    }
}
