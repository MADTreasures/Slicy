package io.github.madtreasures.slicy.printerlink.camera

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SdpTest {
    // What ffmpeg 6.1.1's RTP muxer wrote for the test clips of RtpClip (H.264 480x270, H.265 352x198)
    private val ffmpegH264 = """
        v=0
        o=- 0 0 IN IP4 127.0.0.1
        s=No Name
        c=IN IP4 127.0.0.1
        t=0 0
        a=tool:libavformat 60.16.100
        m=video 56135 RTP/AVP 96
        b=AS:116
        a=rtpmap:96 H264/90000
        a=fmtp:96 packetization-mode=1; sprop-parameter-sets=Z2QAFazZQeCP6wEQAAADABAAAAMDIPFi2WA=,aO+DvLA=; profile-level-id=640015
    """.trimIndent()

    private val ffmpegH265 = """
        v=0
        o=- 0 0 IN IP4 127.0.0.1
        s=No Name
        c=IN IP4 127.0.0.1
        t=0 0
        a=tool:libavformat 60.16.100
        m=video 51135 RTP/AVP 96
        b=AS:74
        a=rtpmap:96 H265/90000
        a=fmtp:96 sprop-vps=QAEMAf//AWAAAAMAkAAAAwAAAwA8lZgJ; sprop-sps=QgEBAWAAAAMAkAAAAwAAAwA8oAsIDJ9ZZWaSTK8BaAgAAAMACAAAAwDIQA==; sprop-pps=RAHBcrRiQA==
    """.trimIndent()

    // Written here in the form live555's RTSP server produces (not captured from a printer): CRLF
    // line ends, session control "*", track control "track1", an audio track before the video.
    private val live555Style = "v=0\r\n" +
        "o=- 1700000000000000 1 IN IP4 192.168.1.5\r\n" +
        "s=Session streamed by \"preview\"\r\n" +
        "t=0 0\r\n" +
        "a=control:*\r\n" +
        "a=range:npt=0-\r\n" +
        "m=audio 0 RTP/AVP 97\r\n" +
        "a=rtpmap:97 MPEG4-GENERIC/48000/2\r\n" +
        "a=control:track0\r\n" +
        "m=video 0 RTP/AVP 96\r\n" +
        "c=IN IP4 0.0.0.0\r\n" +
        "b=AS:500\r\n" +
        "a=rtpmap:96 H264/90000\r\n" +
        "a=fmtp:96 packetization-mode=1;profile-level-id=640028;sprop-parameter-sets=Z2QAKKzZQHgCJ+X/wAJABAQAAAMABAAAAwDIPGDGWA==,aO+DvLA=\r\n" +
        "a=control:track1\r\n"

    @Test
    fun ffmpegH264() {
        val description = SessionDescription.parse(ffmpegH264)
        assertNull(description.control)
        val track = VideoTrack.choose(description)
        assertEquals(CameraCodec.H264, track.codec)
        assertEquals(96, track.payloadType)
        assertEquals(90000, track.clockRate)
        assertNull(track.control)
        assertFalse(track.donl)
        assertEquals(listOf(H264Nal.SPS, H264Nal.PPS), track.parameterSets.map { H264Nal.type(it) })
        assertEquals(480 to 270, ParameterSets.h264Size(track.parameterSets[0]))
    }

    @Test
    fun ffmpegH265() {
        val track = VideoTrack.choose(SessionDescription.parse(ffmpegH265))
        assertEquals(CameraCodec.H265, track.codec)
        assertEquals(listOf(H265Nal.VPS, H265Nal.SPS, H265Nal.PPS), track.parameterSets.map { H265Nal.type(it) })
        assertEquals(352 to 198, ParameterSets.h265Size(track.parameterSets[1]))
        assertFalse(track.donl)
        val withDon = VideoTrack.choose(SessionDescription.parse(ffmpegH265.replace("sprop-pps=", "sprop-max-don-diff=2; sprop-pps=")))
        assertTrue(withDon.donl)
    }

    @Test
    fun live555StyleWithAudioFirst() {
        val description = SessionDescription.parse(live555Style)
        assertEquals("*", description.control)
        assertEquals(2, description.media.size)
        val track = VideoTrack.choose(description)
        assertEquals("track1", track.control)
        assertEquals(1920 to 1080, ParameterSets.h264Size(track.parameterSets[0]))
        assertEquals("rtsps://192.168.1.5:322/streaming/live/1/track1", RtspUrls.resolve("rtsps://192.168.1.5:322/streaming/live/1/", track.control))
    }

    private fun unsupported(sdp: String): String = try {
        VideoTrack.choose(SessionDescription.parse(sdp))
        fail("accepted")
        ""
    } catch (e: UnsupportedStreamException) {
        e.reason
    }

    @Test
    fun whatCannotBePlayedIsSaidSo() {
        assertTrue(unsupported("v=0\r\nm=audio 0 RTP/AVP 0\r\n").contains("no video"))
        assertTrue(unsupported("v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 MP4V-ES/90000\r\n").contains("neither H.264 nor H.265"))
        assertTrue(unsupported("v=0\r\nm=video 0 RTP/AVP 26\r\n").contains("neither"))
        assertTrue(unsupported(ffmpegH264.replace("packetization-mode=1", "packetization-mode=2")).contains("interleaved"))
        // SRTP needs keys from somewhere: not this module's business
        unsupported(ffmpegH264.replace("RTP/AVP", "RTP/SAVP"))
        // a reason never quotes the description
        assertFalse(unsupported("v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 SECRET123/90000\r\n").contains("SECRET123"))
    }

    @Test
    fun theSecondVideoTrackIsTakenIfTheFirstIsNotPlayable() {
        val sdp = "v=0\r\nm=video 0 RTP/AVP 98\r\na=rtpmap:98 JPEG/90000\r\nm=video 0 RTP/AVP 97 96\r\na=rtpmap:96 H265/90000\r\na=rtpmap:97 VP8/90000\r\na=control:t2\r\n"
        val track = VideoTrack.choose(SessionDescription.parse(sdp))
        assertEquals(CameraCodec.H265, track.codec)
        assertEquals(96, track.payloadType)
        assertEquals("t2", track.control)
        assertTrue(track.parameterSets.isEmpty())
    }

    @Test
    fun brokenParameterSetsAreLeftOut() {
        val track = VideoTrack.choose(SessionDescription.parse(ffmpegH264.replace("aO+DvLA=", "%%%not base64")))
        assertEquals(1, track.parameterSets.size)
    }

    @Test
    fun randomTextNeverBreaksTheParser() {
        val random = Random(9)
        val alphabet = "vmacbt=: /;,\r\n0123456789H264H265RTP/AVPrtpmapfmtpcontrol"
        repeat(2000) {
            val text = buildString { repeat(random.nextInt(400)) { append(alphabet[random.nextInt(alphabet.length)]) } }
            val description = SessionDescription.parse(text)
            try {
                VideoTrack.choose(description)
            } catch (e: UnsupportedStreamException) {
                // fine
            }
        }
        // very many lines and media sections are cut off, not kept
        val many = SessionDescription.parse("m=video 0 RTP/AVP 96\n".repeat(10_000))
        assertTrue(many.media.size <= 32)
    }
}
