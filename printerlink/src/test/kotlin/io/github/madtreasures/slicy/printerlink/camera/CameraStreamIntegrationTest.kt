package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.CameraInfo
import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.camera.standin.ChamberImageStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip
import io.github.madtreasures.slicy.printerlink.camera.standin.RtspStandIn
import io.github.madtreasures.slicy.printerlink.camera.standin.TlsStandIn
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * [CameraStream] against the stand-in camera services: the JPEG stream of port 6000 and the
 * RTSP server of port 322 (video made and packetized by ffmpeg, the received access units
 * decoded again by ffprobe). Every test runs with the JDK's TLS and with Conscrypt.
 */
@RunWith(Parameterized::class)
class CameraStreamIntegrationTest(tls: String) : CameraItBase(tls) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun implementations(): List<Array<String>> = listOf(arrayOf("platform"), arrayOf("conscrypt"))
    }

    private fun rtspCamera(path: String = "/streaming/live/1") =
        CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "rtsps://${config.host}:322$path")

    private val jpegCamera get() = CameraInfo(present = true, kind = CameraKind.JPEG_STREAM)

    private fun streaming(events: Events) = events.states.filterIsInstance<CameraState.Streaming>()

    // ------------------------------------------------------------ port 6000

    @Test
    fun jpegPicturesArriveAsTheyWereSentHoweverTheyAreCut() {
        for (chunking in ChamberImageStandIn.Chunking.values()) {
            val server = chamber().apply {
                this.chunking = chunking
                intervalMs = 5
            }
            val decoy = rtsp(kind = null)
            val events = Events()
            // no status yet: the model decides (P1P: the JPEG stream)
            val stream = stream(endpoint(server.port, decoy.port, model = "C11"), events)
            stream.start()
            waitFor("12 pictures ($chunking)") { events.jpegs.size >= 12 }
            closePromptly(stream, events)

            // the login, byte for byte as OpenBambuAPI video.md documents it
            val login = server.logins.first()
            val expected = ByteArray(80)
            byteArrayOf(0x40, 0, 0, 0, 0, 0x30, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0).copyInto(expected)
            "bblp".toByteArray().copyInto(expected, 16)
            CODE.toByteArray().copyInto(expected, 48)
            assertArrayEquals(expected, login)
            assertEquals(1, server.goodLogins.get())

            val pictures = PICTURES
            val received = events.jpegs
            for (frame in received) assertTrue(pictures.any { it.contentEquals(frame.data) })
            if (stream.framesDropped == 0L) {
                // nothing was dropped: the pictures came in the order they were sent
                val first = pictures.indexOfFirst { it.contentEquals(received[0].data) }
                received.forEachIndexed { i, frame -> assertArrayEquals("$chunking #$i", pictures[(first + i) % 3], frame.data) }
            }
            // decoded, they are the pictures that were sent
            for (i in 0 until 3) {
                val sent = ImageIO.read(ByteArrayInputStream(pictures[i]))
                val got = ImageIO.read(ByteArrayInputStream(received.first { it.data.contentEquals(pictures[i]) }.data))
                assertEquals(sent.width, got.width)
                for (y in 0 until sent.height step 7) for (x in 0 until sent.width step 7) assertEquals(sent.getRGB(x, y), got.getRGB(x, y))
            }
            assertEquals(listOf(CameraState.Connecting(CameraKind.JPEG_STREAM), CameraState.Streaming(CameraKind.JPEG_STREAM, CameraCodec.JPEG, 1280, 720)), events.states.dropLast(1))
            assertEquals(setOf("slicy-camera-delivery"), events.threads)
            assertEquals(0, decoy.connections.get())
        }
    }

    @Test
    fun jpegPictureSizeChangesAreReported() {
        val server = chamber().apply { pictures = listOf(picture(640, 360, 1), picture(320, 240, 2)) }
        val events = Events()
        val stream = stream(endpoint(server.port, closedPort()), events)
        stream.start(jpegCamera)
        waitFor("pictures of both sizes") { streaming(events).map { it.width }.toSet() == setOf(640, 320) }
        assertTrue(streaming(events).any { it.width == 320 && it.height == 240 })
        closePromptly(stream, events)
    }

    @Test
    fun jpegWrongAccessCodeIsRefusedAndRetried() {
        val server = chamber()
        val decoy = rtsp(kind = null)
        val events = Events()
        val stream = stream(endpoint(server.port, decoy.port, code = "Wrong123"), events)
        stream.start(jpegCamera)
        waitFor("Refused") { stream.state == CameraState.Refused }
        // the printer cannot say why it closed: retried with back-off
        waitFor("a second login") { server.badLogins.get() >= 2 }
        assertEquals(0, server.goodLogins.get())
        assertTrue(events.jpegs.isEmpty())
        // closed after the login is no refusal of the connection: no other kind is tried
        assertEquals(0, decoy.connections.get())
        closePromptly(stream, events)
    }

    @Test
    fun aCodeThatDoesNotFitTheLoginNeedsTheUser() {
        val server = chamber()
        val decoy = rtsp(kind = null)
        val events = Events()
        // 33 bytes: more than the login packet holds
        val stream = stream(endpoint(server.port, decoy.port, code = "Q".repeat(33)), events)
        stream.start(jpegCamera)
        waitFor("WrongAccessCode") { stream.state == CameraState.WrongAccessCode }
        // nothing was sent, and nothing is tried again or elsewhere until the user acts
        holds("no further attempt", 1_000) { server.connections.get() == 1 && stream.attempts.get() == 1 }
        assertTrue(server.logins.isEmpty())
        assertEquals(0, decoy.connections.get())
        closePromptly(stream, events)
    }

    @Test
    fun jpegConnectionLossIsFollowedByAReconnect() {
        val server = chamber().apply { closeAfterFrames = 4 }
        val events = Events()
        val stream = stream(endpoint(server.port, closedPort()), events)
        stream.start(jpegCamera)
        waitFor("pictures of three connections") { server.goodLogins.get() >= 3 && events.jpegs.size >= 10 }
        assertTrue(events.states.contains(CameraState.Unreachable(UnreachableCause.LOST)))
        // the printer dropping off without a word
        server.closeAfterFrames = -1
        waitFor("streaming") { stream.state is CameraState.Streaming }
        val logins = server.goodLogins.get()
        val frames = events.jpegs.size
        server.dropConnections()
        waitFor("a new connection after the drop") { server.goodLogins.get() > logins && events.jpegs.size > frames + 3 }
        closePromptly(stream, events)
    }

    @Test
    fun jpegGarbageOrSilenceEndsTheConnection() {
        val server = chamber().apply {
            afterLogin = { output ->
                // a header that announces 4 GB
                output.write(ByteArray(16) { if (it < 4) -1 else 0 })
                output.flush()
                Thread.sleep(2_000)
            }
        }
        val events = Events()
        val stream = stream(endpoint(server.port, closedPort()), events)
        stream.start(jpegCamera)
        waitFor("unexpected data") { events.states.contains(CameraState.Unreachable(UnreachableCause.UNEXPECTED_DATA)) }
        assertTrue(events.jpegs.isEmpty())
        closePromptly(stream, events)

        val silent = chamber().apply {
            afterLogin = { output ->
                output.write(ChamberImageStandIn.frame(PICTURES[0]))
                output.flush()
                Thread.sleep(8_000)
            }
        }
        val events2 = Events()
        val stream2 = stream(endpoint(silent.port, closedPort()), events2, fastTiming(backoffMs = 60_000, jpegStallMs = 1_000))
        stream2.start(jpegCamera)
        waitFor("one picture") { events2.jpegs.size == 1 }
        waitFor("the stall noticed") { stream2.state == CameraState.Unreachable(UnreachableCause.STOPPED_SENDING) }
        closePromptly(stream2, events2)
    }

    // ------------------------------------------------------------ RTSP

    private fun decodes(kind: RtpClip.Kind) {
        val clip = clip(kind)
        val server = rtsp(kind).apply { speed = 1.0 }
        val decoy = chamber()
        val events = Events()
        val stream = stream(endpoint(decoy.port, server.port), events)
        stream.start(rtspCamera())
        waitFor("${clip.frames} frames of $kind", 20_000) { events.videos.size >= clip.frames }
        closePromptly(stream, events)

        val frames = events.videos.take(clip.frames)
        val codec = if (kind.codec == "h264") CameraCodec.H264 else CameraCodec.H265
        assertTrue(frames.all { it.format.codec == codec })
        assertTrue(frames[0].keyFrame)
        // the clip has a key frame every 25 pictures
        val keys = frames.indices.filter { frames[it].keyFrame }
        println("$kind: key frames at $keys, presentation times ${frames.map { it.presentationTimeUs / 1000 }} ms")
        assertEquals(2, keys.size)
        val format = frames[0].format
        assertEquals(clip.width to clip.height, format.width to format.height)
        assertEquals(if (codec == CameraCodec.H264) 2 else 1, format.codecSpecificData().size)
        assertTrue(events.states.contains(CameraState.Streaming(CameraKind.RTSPS, codec, clip.width, clip.height)))
        // 25 pictures per second: presentation times 40 ms apart (B-frames come out of order)
        val times = frames.map { it.presentationTimeUs }.sorted()
        assertEquals(clip.frames, times.toSet().size)
        assertEquals((0 until clip.frames).map { times[0] + it * 40_000L }, times)

        val file = annexBFile(kind.name.lowercase(), frames)
        val probe = ffprobe(file, kind.codec)
        assertEquals(probe.toString(), kind.codec, probe.codec)
        assertEquals(probe.toString(), clip.width, probe.width)
        assertEquals(probe.toString(), clip.height, probe.height)
        assertEquals(probe.toString(), clip.frames, probe.frames)
        assertEquals(probe.toString(), "", probe.errors)

        waitFor("TEARDOWN") { server.teardowns.get() == 1 }
        assertEquals(listOf("OPTIONS", "DESCRIBE", "DESCRIBE", "SETUP", "PLAY", "TEARDOWN"), server.requests.map { it.method })
        assertEquals(1, server.connections.get())
        assertEquals(0, decoy.connections.get())
    }

    @Test
    fun h264FromTheSessionDescriptionDecodes() = decodes(RtpClip.Kind.H264)

    @Test
    fun h264WithParameterSetsInTheStreamDecodes() = decodes(RtpClip.Kind.H264_IN_BAND)

    @Test
    fun h265FromTheSessionDescriptionDecodes() = decodes(RtpClip.Kind.H265)

    @Test
    fun h265WithParameterSetsInTheStreamDecodes() = decodes(RtpClip.Kind.H265_IN_BAND)

    @Test
    fun parameterSetsOnlyInTheStreamAreFound() {
        val server = rtsp(RtpClip.Kind.H264_IN_BAND).apply {
            stripParameterSets = true
            speed = 1.0
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("50 frames", 20_000) { events.videos.size >= 50 }
        closePromptly(stream, events)
        assertFalse(server.description("x").contains("sprop"))
        val probe = ffprobe(annexBFile("in-band-only", events.videos.take(50)), "h264")
        assertEquals(probe.toString(), 50, probe.frames)
        assertEquals(probe.toString(), "", probe.errors)
    }

    @Test
    fun withoutParameterSetsNothingUndecodableIsDelivered() {
        val server = rtsp(RtpClip.Kind.H264).apply {
            stripParameterSets = true
            loop = true
            speed = 4.0
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("the clip sent") { server.packetsSent.get() >= clip(RtpClip.Kind.H264).packets.size }
        assertTrue(events.videos.isEmpty())
        // the packets go on, but no decoder could ever start: that ends, it does not stay Connecting
        waitFor("Unsupported", 10_000) { stream.state == CameraState.Unsupported(UnsupportedCause.NO_PARAMETER_SETS) }
        assertTrue(server.packetsSent.get() > clip(RtpClip.Kind.H264).packets.size)
        holds("no retry on its own", 600) { stream.attempts.get() == 1 }
        assertTrue(events.videos.isEmpty())
        assertTrue(streaming(events).isEmpty())
        closePromptly(stream, events)
    }

    @Test
    fun videoWithAnotherPayloadTypeThanDescribedEndsAsUnsupported() {
        val server = rtsp(RtpClip.Kind.H264).apply {
            loop = true
            speed = 4.0
        }
        // the description names payload type 97; the packets carry the clip's 96
        server.sdpOverride = server.description("rtsps://x/streaming/live/1").replace("RTP/AVP 96", "RTP/AVP 97")
            .replace("a=rtpmap:96 ", "a=rtpmap:97 ").replace("a=fmtp:96 ", "a=fmtp:97 ")
        assertTrue(server.sdpOverride!!.contains("a=rtpmap:97 H264/90000"))
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("Unsupported", 10_000) { stream.state == CameraState.Unsupported(UnsupportedCause.PAYLOAD_TYPE) }
        holds("no retry on its own", 600) { stream.attempts.get() == 1 }
        assertTrue(events.videos.isEmpty())
        closePromptly(stream, events)
    }

    /** An H.264 packet that carries (a part of) an IDR picture. */
    private fun carriesIdr(packet: ByteArray): Boolean {
        val rtp = RtpPacket.parse(packet) ?: return false
        val p = rtp.data
        val off = rtp.payloadOffset
        if (rtp.payloadLength < 2) return false
        return when (p[off].toInt() and 0x1F) {
            5 -> true
            28 -> p[off + 1].toInt() and 0x1F == 5 // FU-A
            24 -> { // STAP-A
                var pos = off + 1
                var idr = false
                while (pos + 2 < off + rtp.payloadLength) {
                    val size = ((p[pos].toInt() and 0xFF) shl 8) or (p[pos + 1].toInt() and 0xFF)
                    if (p[pos + 2].toInt() and 0x1F == 5) idr = true
                    pos += 2 + size
                }
                idr
            }
            else -> false
        }
    }

    @Test
    fun aStreamWithoutKeyFramesWaitsLongerAndThenEndsAsUnsupported() {
        val clip = clip(RtpClip.Kind.H264)
        val server = rtsp(RtpClip.Kind.H264).apply {
            loop = true
            speed = 2.0
        }
        // the IDR pictures left out, numbered without a gap: every other frame comes complete
        var next = -1
        var left = 0
        server.packetFilter = { _, packet ->
            if (carriesIdr(packet)) {
                left++
                null
            } else {
                if (next < 0) next = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
                packet[2] = (next shr 8).toByte()
                packet[3] = next.toByte()
                next = (next + 1) and 0xFFFF
                packet
            }
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("PLAY") { server.plays.get() >= 1 }
        val played = System.nanoTime()
        // longer than the 3 s for pictures: the key frames may only be far apart
        holds("still waiting for a key frame", 4_000) { stream.state == CameraState.Connecting(CameraKind.RTSPS) }
        waitFor("Unsupported", 10_000) { stream.state == CameraState.Unsupported(UnsupportedCause.NO_KEY_FRAME) }
        val waited = (System.nanoTime() - played) / 1_000_000
        assertTrue("ended after $waited ms", waited in 5_000..9_000)
        assertTrue("no IDR packet left out: $left", left > 0)
        assertTrue(server.packetsSent.get() > clip.packets.size)
        holds("no retry on its own", 600) { stream.attempts.get() == 1 }
        assertTrue(events.videos.isEmpty())
        closePromptly(stream, events)
    }

    /** A packet that carries (a part of) a key picture: H.264 IDR, H.265 IRAP. */
    private fun carriesKey(kind: RtpClip.Kind, packet: ByteArray): Boolean {
        if (kind.codec == "h264") return carriesIdr(packet)
        val rtp = RtpPacket.parse(packet) ?: return false
        val p = rtp.data
        val off = rtp.payloadOffset
        if (rtp.payloadLength < 3) return false
        fun irap(type: Int) = type in 16..23
        return when (val type = (p[off].toInt() shr 1) and 0x3F) {
            48 -> { // AP
                var pos = off + 2
                var key = false
                while (pos + 2 < off + rtp.payloadLength) {
                    val size = ((p[pos].toInt() and 0xFF) shl 8) or (p[pos + 1].toInt() and 0xFF)
                    if (irap((p[pos + 2].toInt() shr 1) and 0x3F)) key = true
                    pos += 2 + size
                }
                key
            }
            49 -> irap(p[off + 2].toInt() and 0x3F) // FU
            else -> irap(type)
        }
    }

    /** The packets of [clip] with the timestamp of a key picture: its slices, and the parameter sets and SEI sent with them. */
    private fun keyPackets(clip: RtpClip): Set<Int> {
        fun timestamp(packet: ByteArray) = RtpPacket.parse(packet)!!.timestamp
        val keys = clip.packets.filter { carriesKey(clip.kind, it.data) }.map { timestamp(it.data) }.toSet()
        return clip.packets.indices.filter { timestamp(clip.packets[it].data) in keys }.toSet()
    }

    /** A packet filter that leaves out the packets [drop] names and numbers the others without a gap. */
    private fun leavingOut(drop: (index: Int) -> Boolean): (Int, ByteArray) -> ByteArray? {
        var next = -1
        return { index, packet ->
            if (drop(index)) {
                null
            } else {
                if (next < 0) next = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
                packet[2] = (next shr 8).toByte()
                packet[3] = next.toByte()
                next = (next + 1) and 0xFFFF
                packet
            }
        }
    }

    private fun aLateFirstKeyFrameWithParameterSetsOnlyInTheStream(kind: RtpClip.Kind) {
        val clip = clip(kind)
        val keys = keyPackets(clip)
        assertTrue(keys.isNotEmpty() && keys.size < clip.packets.size)
        val server = rtsp(kind).apply {
            stripParameterSets = true
            loop = true
            speed = 1.0
        }
        // the key pictures of the first two rounds left out, and the parameter sets with them:
        // the first key frame comes 4 s after PLAY, later than the 3 s for pictures
        val withheld = 2 * clip.packets.size
        server.packetFilter = leavingOut { index -> index < withheld && index % clip.packets.size in keys }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("PLAY") { server.plays.get() >= 1 }
        val played = System.nanoTime()
        waitFor("pictures", 10_000) { events.videos.isNotEmpty() }
        val waited = (System.nanoTime() - played) / 1_000_000
        println("$kind: the first key frame, with the parameter sets, came $waited ms after PLAY")
        // within the 6 s allowed for a key frame
        assertTrue("first picture $waited ms after PLAY", waited in 3_500..5_500)
        waitFor("50 frames", 10_000) { events.videos.size >= 50 }
        closePromptly(stream, events)
        assertFalse(server.description("x").contains("sprop"))
        assertEquals(1, server.connections.get())
        assertTrue(events.states.none { it is CameraState.Unsupported || it is CameraState.Unreachable })
        val frames = events.videos.take(50)
        assertTrue(frames[0].keyFrame)
        val probe = ffprobe(annexBFile("late-key-${kind.name.lowercase()}", frames), kind.codec)
        assertEquals(probe.toString(), 50, probe.frames)
        assertEquals(probe.toString(), "", probe.errors)
    }

    @Test
    fun h264ALateFirstKeyFrameWithParameterSetsOnlyInTheStreamIsWaitedFor() =
        aLateFirstKeyFrameWithParameterSetsOnlyInTheStream(RtpClip.Kind.H264_IN_BAND)

    @Test
    fun h265ALateFirstKeyFrameWithParameterSetsOnlyInTheStreamIsWaitedFor() =
        aLateFirstKeyFrameWithParameterSetsOnlyInTheStream(RtpClip.Kind.H265_IN_BAND)

    @Test
    fun packetsWithoutPicturesAfterAWorkingStartAreAStall() {
        val clip = clip(RtpClip.Kind.H264)
        val server = rtsp(RtpClip.Kind.H264).apply {
            loop = true
            speed = 2.0
        }
        // first connection: from the middle of the clip on, another payload type (packets go on,
        // pictures stop); second connection: from its start
        server.packetFilter = { index, packet ->
            if (server.plays.get() >= 2 || index >= clip.packets.size / 2) packet.also { it[1] = ((it[1].toInt() and 0x80) or 97).toByte() } else packet
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("pictures") { events.videos.isNotEmpty() }
        waitFor("the stall noticed", 10_000) { events.states.contains(CameraState.Unreachable(UnreachableCause.STOPPED_SENDING)) }
        // the stream worked before: no picture on a new connection is a stall too, not "unsupported"
        waitFor("a third connection", 15_000) { server.plays.get() >= 3 }
        assertTrue(events.states.none { it is CameraState.Unsupported })
        val frames = events.videos.size
        server.packetFilter = null
        waitFor("pictures again", 15_000) { events.videos.size > frames + 10 }
        closePromptly(stream, events)
        assertTrue(events.states.count { it == CameraState.Unreachable(UnreachableCause.STOPPED_SENDING) } >= 2)
    }

    @Test
    fun everySignInMethodOfTheServerWorks() {
        for (auth in listOf(RtspStandIn.Auth.DIGEST, RtspStandIn.Auth.DIGEST_QOP, RtspStandIn.Auth.BASIC, RtspStandIn.Auth.BASIC_AND_DIGEST, RtspStandIn.Auth.NONE)) {
            val server = rtsp().apply {
                this.auth = auth
                speed = 4.0
            }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("frames with $auth") { events.videos.size >= 5 }
            closePromptly(stream, events)
            val requests = server.requests
            assertEquals(0, server.authFailures.get())
            // credentials only after the server asked for them
            assertEquals(null, requests[0].header("Authorization"))
            assertEquals(null, requests[1].header("Authorization"))
            val signed = requests.mapNotNull { it.header("Authorization") }
            when (auth) {
                RtspStandIn.Auth.NONE -> assertTrue(signed.isEmpty())
                RtspStandIn.Auth.BASIC -> assertTrue(signed.isNotEmpty() && signed.all { it.startsWith("Basic ") })
                // Digest is preferred when both are offered
                else -> assertTrue(signed.isNotEmpty() && signed.all { it.startsWith("Digest ") })
            }
            if (auth != RtspStandIn.Auth.BASIC) assertFalse(requests.any { it.text.contains(CODE) })
            if (auth == RtspStandIn.Auth.DIGEST_QOP) assertTrue(signed.all { it.contains("qop=auth") && it.contains("nc=") && it.contains("opaque=") })
        }
    }

    @Test
    fun rtspWrongAccessCodeNeedsTheUser() {
        val server = rtsp()
        val decoy = chamber()
        val events = Events()
        val stream = stream(endpoint(decoy.port, server.port, code = "Wrong123"), events)
        stream.start(rtspCamera())
        waitFor("WrongAccessCode") { stream.state == CameraState.WrongAccessCode }
        holds("no retry on its own", 800) { stream.attempts.get() == 1 }
        assertEquals(1, server.authFailures.get())
        assertEquals(0, decoy.connections.get())
        stream.retryNow()
        waitFor("a second attempt") { stream.attempts.get() == 2 && server.authFailures.get() == 2 }
        waitFor("WrongAccessCode again") { stream.state == CameraState.WrongAccessCode }
        assertTrue(events.videos.isEmpty())
        closePromptly(stream, events)
    }

    @Test
    fun theControlAddressesOfTheServerAreFollowedOnTheSameConnection() {
        for (control in RtspStandIn.Control.values()) {
            val server = rtsp().apply {
                this.control = control
                speed = 4.0
            }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("frames with $control") { events.videos.size >= 3 }
            closePromptly(stream, events)
            val base = "rtsps://${config.host}:${server.port}/streaming/live/1"
            val setup = server.requests.first { it.method == "SETUP" }.uri
            val play = server.requests.first { it.method == "PLAY" }.uri
            when (control) {
                RtspStandIn.Control.RELATIVE, RtspStandIn.Control.ABSOLUTE -> {
                    assertEquals("$base/trackID=0", setup)
                    assertEquals("$base/", play)
                }
                RtspStandIn.Control.NONE -> {
                    assertEquals("$base/", setup)
                    assertEquals("$base/", play)
                }
                // names another host: used only as text on this connection, never connected to
                RtspStandIn.Control.FOREIGN -> {
                    assertEquals(server.foreignBase + "trackID=0", setup)
                    assertEquals(server.foreignBase, play)
                }
            }
            assertEquals(1, server.connections.get())
        }
    }

    @Test
    fun requestsOfTheServerAreAnsweredAndRedirectsNotFollowed() {
        val server = rtsp().apply {
            loop = true
            afterPlay = "OPTIONS * RTSP/1.0\r\nCSeq: 7\r\n\r\n" +
                "REDIRECT rtsps://203.0.113.9:322/elsewhere RTSP/1.0\r\nCSeq: 8\r\nLocation: rtsps://203.0.113.9:322/elsewhere\r\n\r\n"
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("both answers") { server.clientResponses.size >= 2 }
        assertEquals("RTSP/1.0 200 OK\r\nCSeq: 7", server.clientResponses[0])
        assertEquals("RTSP/1.0 501 Not Implemented\r\nCSeq: 8", server.clientResponses[1])
        val before = events.videos.size
        waitFor("more frames") { events.videos.size > before + 10 }
        assertEquals(1, server.connections.get())
        closePromptly(stream, events)
    }

    @Test
    fun theSessionIsKeptAliveAndTornDown() {
        val server = rtsp().apply {
            loop = true
            sessionTimeout = 2
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("two keep-alives", 6_000) { server.keepAlives.get() >= 2 }
        val keepAlive = server.requests.first { it.method == "GET_PARAMETER" }
        assertNotNull(keepAlive.header("Session"))
        assertNotNull(keepAlive.header("Authorization"))
        assertTrue(stream.state is CameraState.Streaming)
        closePromptly(stream, events)
        waitFor("TEARDOWN") { server.teardowns.get() == 1 }
        assertEquals(1, server.connections.get())
    }

    @Test
    fun theKeepAliveIsOptionsWhenTheServerOffersNoGetParameter() {
        val server = rtsp().apply {
            loop = true
            sessionTimeout = 2
            publicMethods = "OPTIONS, DESCRIBE, SETUP, TEARDOWN, PLAY, PAUSE"
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("two keep-alives", 6_000) { server.keepAlives.get() >= 2 }
        assertTrue(server.requests.count { it.method == "OPTIONS" && it.header("Session") != null } >= 2)
        assertFalse(server.requests.any { it.method == "GET_PARAMETER" })
        assertTrue(stream.state is CameraState.Streaming)
        closePromptly(stream, events)
        assertEquals(1, server.connections.get())
    }

    @Test
    fun aRefusedKeepAliveNeitherEndsTheStreamNorIsRepeated() {
        for (refusal in listOf("451 Parameter Not Understood", "400 Bad Request")) {
            val server = rtsp().apply {
                loop = true
                sessionTimeout = 2
                getParameterStatus = refusal
            }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("a refused keep-alive, then two with OPTIONS ($refusal)", 8_000) { server.keepAliveRefusals.get() == 1 && server.keepAlives.get() >= 2 }
            val frames = events.videos.size
            waitFor("more frames") { events.videos.size > frames + 5 }
            assertTrue(stream.state is CameraState.Streaming)
            assertEquals(1, server.requests.count { it.method == "GET_PARAMETER" })
            assertTrue(events.states.none { it is CameraState.Unreachable })
            closePromptly(stream, events)
            assertEquals(1, server.connections.get())
        }
    }

    @Test
    fun anOutdatedNonceIsRenewedWithoutSigningInAgain() {
        // during the set-up: SETUP was signed with a nonce that had just become outdated
        run {
            val server = rtsp().apply {
                loop = true
                staleNonceAfter = 1
            }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("frames") { events.videos.size >= 5 }
            closePromptly(stream, events)
            assertEquals(1, server.staleRefusals.get())
            assertEquals(0, server.authFailures.get())
            assertEquals(2, server.requests.count { it.method == "SETUP" })
            assertEquals(1, server.connections.get())
        }
        // during the session: the keep-alive gets the new nonce and is sent again at once
        run {
            val server = rtsp().apply {
                loop = true
                sessionTimeout = 2
                staleNonceAfter = 3
            }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("the outdated nonce, then a keep-alive with the new one", 6_000) { server.staleRefusals.get() == 1 && server.keepAlives.get() >= 1 }
            // signed again right away, not one interval (1 s) later
            val keepAlives = server.requests.filter { it.method == "GET_PARAMETER" }
            assertEquals(2, keepAlives.size)
            val ms = (keepAlives[1].receivedNanos - keepAlives[0].receivedNanos) / 1_000_000
            assertTrue("$ms ms between the refused keep-alive and the next", ms < 500)
            val frames = events.videos.size
            waitFor("more frames") { events.videos.size > frames + 5 }
            assertTrue(stream.state is CameraState.Streaming)
            closePromptly(stream, events)
            assertEquals(0, server.authFailures.get())
            assertEquals(1, server.connections.get())
        }
    }

    @Test
    fun anotherCodecIsUnsupportedAndNotRetried() {
        val server = rtsp().apply {
            sdpOverride = "v=0\r\no=- 0 0 IN IP4 0.0.0.0\r\ns=x\r\nt=0 0\r\na=control:*\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 MP4V-ES/90000\r\na=control:trackID=0\r\n"
        }
        val decoy = chamber()
        val events = Events()
        val stream = stream(endpoint(decoy.port, server.port), events)
        stream.start(rtspCamera())
        waitFor("Unsupported") { stream.state == CameraState.Unsupported(UnsupportedCause.CODEC) }
        holds("no retry", 600) { stream.attempts.get() == 1 }
        assertEquals(0, decoy.connections.get())
        assertFalse(server.requests.any { it.method == "SETUP" })
        closePromptly(stream, events)
    }

    @Test
    fun rtspConnectionLossIsFollowedByAReconnect() {
        val server = rtsp().apply {
            closeAfterPackets = 20
            speed = 2.0
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("three connections", 15_000) { server.plays.get() >= 3 }
        assertTrue(events.states.contains(CameraState.Unreachable(UnreachableCause.LOST)))
        assertTrue(events.videos.isNotEmpty())
        // every connection starts with a key frame
        assertTrue(events.videos.first().keyFrame)
        closePromptly(stream, events)
    }

    @Test
    fun picturesWithOneTimestampDecodeWithAndWithoutMarkerBits() {
        // Some firmware gives every picture the same RTP timestamp (bambuddy camera_profiles.py,
        // P2S). With marker bits pictures end there; without them where the next one starts.
        val kinds = listOf(RtpClip.Kind.H264, RtpClip.Kind.H265, RtpClip.Kind.H264_SLICES, RtpClip.Kind.H265_SLICES)
        for (kind in kinds) for (markers in listOf(true, false)) {
            val name = "$kind, marker bits " + if (markers) "kept" else "cleared"
            val clip = clip(kind)
            val server = rtsp(kind).apply {
                loop = true
                speed = 4.0
            }
            server.packetFilter = { _, packet ->
                for (i in 4..7) packet[i] = 0x5A
                if (!markers) packet[1] = (packet[1].toInt() and 0x7F).toByte()
                packet
            }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("${clip.frames} frames, $name", 15_000) { events.videos.size >= clip.frames }
            closePromptly(stream, events)
            val frames = events.videos.take(clip.frames)
            assertTrue(name, frames[0].keyFrame)
            assertEquals(name, 2, frames.count { it.keyFrame })
            assertTrue(name, frames.all { it.presentationTimeUs == 0L })
            val probe = ffprobe(annexBFile("one-timestamp-${kind.name.lowercase()}-$markers", frames), kind.codec)
            assertEquals("$name: $probe", clip.frames, probe.frames)
            assertEquals("$name: $probe", "", probe.errors)
            assertEquals(name, 1, server.connections.get())
        }
    }

    // ------------------------------------------------------------ TLS renegotiation

    @Test
    fun aRenegotiationOfThePrinterAtAQuietMomentIsCarriedOut() {
        val clip = clip(RtpClip.Kind.H264)
        val server = rtsp().apply {
            loop = true
            speed = 2.0
            renegotiation = TlsStandIn.Renegotiation.QUIET
            // twice a round, which lasts 1 s at this speed
            renegotiateEveryPackets = clip.packets.size / 2
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        waitFor("three renegotiations", 15_000) { server.renegotiationsCompleted.get() >= 3 }
        val frames = events.videos.size
        waitFor("pictures after them") { events.videos.size >= frames + 25 }
        closePromptly(stream, events)
        // the same connection all the time, with both TLS implementations
        assertEquals(1, server.connections.get())
        assertTrue(events.states.none { it is CameraState.Unreachable })
        val decoded = events.videos.take(2 * clip.frames)
        val probe = ffprobe(annexBFile("renegotiated-quiet", decoded), "h264")
        assertEquals(probe.toString(), decoded.size, probe.frames)
        assertEquals(probe.toString(), "", probe.errors)
    }

    @Test
    fun aRenegotiationWhileThePrinterGoesOnSendingIsCarriedOutOrEndsAShortSession() {
        // The JDK's TLS carries it out. Conscrypt (BoringSSL, the TLS of Android) refuses it:
        // application data between the HelloRequest and the end of the new handshake is an
        // UNEXPECTED_RECORD. The stream then connects again at once, as after an ordinary
        // short session, not after the waits of one (2 s here).
        val clip = clip(RtpClip.Kind.H264)
        val server = rtsp().apply {
            loop = true
            speed = 1.0
            renegotiation = TlsStandIn.Renegotiation.INTERLEAVED
            // early in the second round of every connection (2 s), and then every round or so
            renegotiateEveryPackets = clip.packets.size + 10
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events, fastTiming(backoffMs = 2_000))
        stream.start(rtspCamera())
        if (tls == "platform") {
            waitFor("two renegotiations", 15_000) { server.renegotiationsCompleted.get() >= 2 }
            val frames = events.videos.size
            waitFor("pictures after them") { events.videos.size >= frames + 25 }
            closePromptly(stream, events)
            assertEquals(1, server.connections.get())
            assertTrue(events.states.none { it is CameraState.Unreachable })
        } else {
            waitFor("pictures on a third connection", 15_000) { sessions(events).let { it.size >= 3 && it[2].firstPicture != null } }
            closePromptly(stream, events)
            assertEquals(0, server.renegotiationsCompleted.get())
            assertTrue(server.renegotiationsStarted.get() >= 2)
            val sessions = sessions(events)
            val ended = sessions.filter { it.ended != null }
            val waits = waits(sessions)
            println("Conscrypt, renegotiations refused: pictures for ${ended.map { it.picturesMs }} ms, waits $waits ms")
            assertTrue(ended.size >= 2)
            for (session in ended) {
                assertEquals(CameraState.Unreachable(UnreachableCause.LOST), session.end)
                assertTrue("pictures for ${session.picturesMs} ms", session.picturesMs >= 1_500)
            }
            // the sessions lasted longer than 1 s: no wait at all
            assertTrue("waits $waits ms", waits.size >= 2 && waits.all { it < 100 })
            assertTrue(events.states.none { it === CameraState.Refused || it is CameraState.CertificateProblem || it is CameraState.Unsupported })
        }
    }

    @Test
    fun aRefusedRenegotiationOfAStreamThatCountsAsWorkingIsFollowedByAConnectionAtOnceToo() {
        // A stream counts as working once it delivered pictures for 10 s (1 s here). What
        // follows a renegotiation that this side refused is the same for such a stream: the next
        // connection at once, not after the wait that follows a working stream that ended
        // for another reason (2 s here).
        val clip = clip(RtpClip.Kind.H264)
        val server = rtsp().apply {
            loop = true
            speed = 1.0
            renegotiation = TlsStandIn.Renegotiation.INTERLEAVED
            // early in the second round of every connection (2 s), and then every round or so
            renegotiateEveryPackets = clip.packets.size + 10
        }
        val events = Events()
        val stream = stream(endpoint(closedPort(), server.port), events, fastTiming(backoffMs = 2_000, stableStreamMs = 1_000))
        stream.start(rtspCamera())
        if (tls == "platform") {
            // the JDK's TLS carries the renegotiation out: the same connection all the time
            waitFor("two renegotiations", 15_000) { server.renegotiationsCompleted.get() >= 2 }
            val frames = events.videos.size
            waitFor("pictures after them") { events.videos.size >= frames + 25 }
            closePromptly(stream, events)
            assertEquals(1, server.connections.get())
            assertTrue(events.states.none { it is CameraState.Unreachable })
        } else {
            waitFor("pictures on a third connection", 20_000) { sessions(events).let { it.size >= 3 && it[2].firstPicture != null } }
            closePromptly(stream, events)
            assertEquals(0, server.renegotiationsCompleted.get())
            val sessions = sessions(events)
            val ended = sessions.filter { it.ended != null }
            val waits = waits(sessions)
            println("Conscrypt, renegotiations refused on streams that count as working: pictures for ${ended.map { it.picturesMs }} ms, waits $waits ms")
            assertTrue(ended.size >= 2)
            for (session in ended) {
                assertEquals(CameraState.Unreachable(UnreachableCause.LOST), session.end)
                // longer than a stream has to run here to count as working
                assertTrue("pictures for ${session.picturesMs} ms", session.picturesMs >= 1_500)
            }
            assertTrue("waits $waits ms", waits.size >= 2 && waits.all { it < 100 })
        }
    }

    @Test
    fun jpegARenegotiationOfThePrinterIsNoRefusal() {
        for (afterFrames in listOf(10, 0)) {
            val server = chamber().apply { renegotiateAfterFrames = afterFrames }
            val events = Events()
            val stream = stream(endpoint(server.port, closedPort()), events, fastTiming(backoffMs = 2_000))
            stream.start(jpegCamera)
            if (tls == "platform") {
                waitFor("the renegotiation") { server.renegotiationsCompleted.get() == 1 }
                val pictures = events.jpegs.size
                waitFor("pictures after it") { events.jpegs.size >= pictures + 10 }
                closePromptly(stream, events)
                assertEquals(1, server.connections.get())
                assertTrue(events.states.none { it is CameraState.Unreachable })
            } else {
                // Conscrypt refuses it: the connection is lost, it is not refused by the printer
                waitFor("a second connection", 10_000) { server.goodLogins.get() >= 2 }
                closePromptly(stream, events)
                assertEquals(0, server.renegotiationsCompleted.get())
                assertFalse(events.states.contains(CameraState.Refused))
                val sessions = sessions(events)
                assertEquals(CameraState.Unreachable(UnreachableCause.LOST), sessions[0].end)
                val interval = (sessions[1].connecting - sessions[0].connecting) / 1_000_000
                println("Conscrypt, port 6000, renegotiation after $afterFrames pictures: next connection $interval ms after the first")
                if (afterFrames > 0) {
                    // pictures came: at once, but not sooner than 1 s after the start of the one before
                    assertTrue(sessions[0].firstPicture != null)
                    assertTrue("$interval ms", interval in 950..1_500)
                } else {
                    // no picture: the wait after a connection without pictures (2 s here)
                    assertTrue(sessions[0].firstPicture == null)
                    assertTrue("$interval ms", interval in 1_950..3_000)
                }
            }
        }
    }

    // ------------------------------------------------------------ kind selection and fallback

    @Test
    fun theStatusDecidesTheKind() {
        val jpeg = chamber()
        val video = rtsp().apply { loop = true }
        val events = Events()
        // the model says RTSP (X1C), the status says JPEG stream: the status wins
        val stream = stream(endpoint(jpeg.port, video.port, model = "BL-P001"), events)
        stream.start(jpegCamera)
        waitFor("pictures") { events.jpegs.isNotEmpty() }
        assertEquals(0, video.connections.get())
        // a new status with an RTSP address: the stream changes over
        stream.update(rtspCamera())
        waitFor("video") { events.videos.isNotEmpty() }
        assertTrue(streaming(events).any { it.kind == CameraKind.RTSPS && it.codec == CameraCodec.H264 })
        // the same status again changes nothing
        val attempts = stream.attempts.get()
        repeat(20) { stream.update(rtspCamera()) }
        holds("no new connection", 500) { stream.attempts.get() == attempts && video.connections.get() == 1 }
        closePromptly(stream, events)
        assertEquals(1, jpeg.connections.get())
    }

    @Test
    fun anRtspPrinterNeverGetsACameraLoginOnPort6000() {
        // On the H2 series, P2S and X2D port 6000 can be a file transfer service (OpenBambuAPI
        // lan-file-tunnel.md). The H2D's RTSP is off by default and its port then closes: the
        // stream retries RTSP and never sends the camera login to port 6000.
        val cases = listOf("O1D" to null, "BL-P001" to null, "O1D" to rtspCamera())
        for ((model, status) in cases) for (mode in listOf("refused", "closed at once")) {
            val tunnel = chamber()
            val refusing: RtspStandIn? = if (mode == "closed at once") rtsp(kind = null).apply { acceptMode = TlsStandIn.AcceptMode.CLOSE_AT_ONCE } else null
            val events = Events()
            val stream = stream(endpoint(tunnel.port, refusing?.port ?: closedPort(), model = model), events)
            stream.start(status)
            waitFor("three rounds ($model, $mode)") { stream.attempts.get() >= 3 && events.states.count { it is CameraState.Unreachable } >= 3 }
            closePromptly(stream, events)
            assertEquals("$model, $mode", 0, tunnel.connections.get())
            assertFalse(events.states.contains(CameraState.Connecting(CameraKind.JPEG_STREAM)))
            val expected = if (mode == "refused") UnreachableCause.REFUSED else UnreachableCause.CLOSED
            assertTrue(events.states.filterIsInstance<CameraState.Unreachable>().all { it.cause == expected })
            refusing?.let { assertTrue(it.connections.get() >= 3) }
        }
    }

    @Test
    fun aRefusedJpegPortFallsBackToRtsp() {
        val video = rtsp().apply { loop = true }
        val events = Events()
        val stream = stream(endpoint(closedPort(), video.port, model = "C11"), events)
        stream.start()
        waitFor("video") { events.videos.size >= 3 }
        assertEquals(CameraState.Connecting(CameraKind.JPEG_STREAM), events.states[0])
        assertEquals(CameraState.Connecting(CameraKind.RTSPS), events.states[1])
        closePromptly(stream, events)
    }

    @Test
    fun whenBothKindsAreRefusedTheFirstFailureIsShownAndOnlyTheFirstKindRetried() {
        val video = rtsp(kind = null).apply { acceptMode = TlsStandIn.AcceptMode.CLOSE_AT_ONCE }
        val events = Events()
        // P1P: the JPEG stream first, RTSP as the other kind
        val stream = stream(endpoint(closedPort(), video.port, model = "C11"), events)
        stream.start()
        waitFor("four rounds") { stream.attempts.get() >= 5 }
        closePromptly(stream, events)
        val failures = events.states.filterIsInstance<CameraState.Unreachable>()
        assertTrue(failures.size >= 3)
        assertTrue(failures.all { it.cause == UnreachableCause.REFUSED && it.detail == "the printer refused the connection" })
        // the other kind once per plan, not in every round
        assertEquals(1, video.connections.get())
        assertEquals(1, events.states.count { it == CameraState.Connecting(CameraKind.RTSPS) })
    }

    @Test
    fun liveViewSwitchedOffContactsNothingUntilItIsOn() {
        val video = rtsp().apply { loop = true }
        val jpeg = chamber()
        val events = Events()
        val stream = stream(endpoint(jpeg.port, video.port), events)
        val off = CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "disable", liveViewDisabled = true)
        stream.start(off)
        waitFor("DisabledOnPrinter") { stream.state == CameraState.DisabledOnPrinter }
        holds("nothing contacted", 500) { video.connections.get() == 0 && jpeg.connections.get() == 0 }
        stream.update(rtspCamera())
        waitFor("video") { events.videos.isNotEmpty() }
        stream.update(off)
        waitFor("DisabledOnPrinter again") { stream.state == CameraState.DisabledOnPrinter }
        waitFor("TEARDOWN") { video.teardowns.get() == 1 }
        stream.update(CameraInfo(present = false, kind = CameraKind.RTSPS, rtspUrl = "rtsps://${config.host}:322/streaming/live/1"))
        waitFor("NoCamera") { stream.state == CameraState.NoCamera }
        stream.update(CameraInfo(present = true, kind = CameraKind.RTSP, rtspUrl = "rtsp://${config.host}:554/streaming/live/1"))
        waitFor("Unsupported") { stream.state is CameraState.Unsupported }
        assertEquals(1, video.connections.get())
        assertEquals(0, jpeg.connections.get())
        closePromptly(stream, events)
    }

    @Test
    fun aChangedStatusIsNeverTakenForARefusal() {
        // A new status ends the running connection. That must not look like a failure, nor like
        // a refusal of the port, which would make the stream try (and keep) the other kind.
        run {
            val video = rtsp().apply { loop = true }
            val jpeg = chamber()
            val events = Events()
            val stream = stream(endpoint(jpeg.port, video.port), events)
            stream.start(rtspCamera("/streaming/live/1"))
            repeat(80) { i ->
                stream.update(rtspCamera(if (i % 2 == 0) "/streaming/live/2" else "/streaming/live/1"))
                Thread.sleep((i % 9).toLong() * 2)
            }
            waitFor("video") { events.videos.isNotEmpty() && stream.state is CameraState.Streaming }
            closePromptly(stream, events)
            assertEquals(0, jpeg.connections.get())
            assertFalse(events.states.contains(CameraState.Connecting(CameraKind.JPEG_STREAM)))
            assertTrue(events.states.none { it is CameraState.Unreachable })
        }
        // the JPEG stream, under plans that differ only in the path of the other kind
        run {
            val video = rtsp().apply { loop = true }
            val jpeg = chamber()
            val events = Events()
            val stream = stream(endpoint(jpeg.port, video.port), events)
            fun status(i: Int) = CameraInfo(present = true, kind = CameraKind.JPEG_STREAM, rtspUrl = "rtsps://${config.host}:322/streaming/live/${1 + i % 2}")
            stream.start(status(1))
            repeat(80) { i ->
                stream.update(status(i))
                Thread.sleep((i % 9).toLong() * 2)
            }
            waitFor("pictures") { events.jpegs.isNotEmpty() && stream.state is CameraState.Streaming }
            closePromptly(stream, events)
            assertEquals(0, video.connections.get())
            assertFalse(events.states.contains(CameraState.Connecting(CameraKind.RTSPS)))
            assertTrue(events.states.none { it is CameraState.Unreachable || it === CameraState.Refused })
        }
    }

    // ------------------------------------------------------------ one viewer at a time

    /**
     * The production waits, scaled down: 100 ms doubling up to 1.6 s, after a connection that
     * showed pictures at most 500 ms; working after 2 s of pictures.
     */
    private fun scaledTiming() = CameraStream.Timing(
        connectTimeoutMs = 3_000, handshakeTimeoutMs = 5_000, pollMs = 50, responseTimeoutMs = 5_000,
        rtspStallMs = 3_000, jpegStallMs = 3_000, rtspPictureMs = 3_000,
        backoffMs = { failures -> minOf(1_600L, 100L shl minOf(failures, 4)) }, stableStreamMs = 2_000,
        shortSessionBackoffMaxMs = 500,
    )

    @Test
    fun twoViewersThatTakeTheCameraFromEachOtherWaitLongerUpToTheLimit() {
        // A printer that serves one viewer: a new one takes the camera from the one before.
        val server = chamber().apply { viewerLimit = TlsStandIn.ViewerLimit.DROP_OLDEST }
        val first = Events()
        val second = Events()
        val a = stream(endpoint(server.port, closedPort()), first, scaledTiming())
        val b = stream(endpoint(server.port, closedPort()), second, scaledTiming())
        a.start(jpegCamera)
        waitFor("the first viewer") { a.state is CameraState.Streaming }
        val before = server.goodLogins.get()
        b.start(jpegCamera)
        Thread.sleep(8_000)
        val logins = server.goodLogins.get() - before
        b.close()
        assertSame(CameraState.Closed, second.log.last())
        closePromptly(a, first)
        val waitsA = waits(sessions(first))
        val waitsB = waits(sessions(second))
        println("two viewers, 8 s: $logins logins, ${server.droppedViewers.get()} taken over, waits $waitsA and $waitsB ms")
        // Each one waits 100, 200, 400 ms, then 500 ms (in production 1, 2, 4, then 5 s): about
        // 19 logins in 8 s. Starting over after 100 ms whenever a picture had come would log in
        // about 50 times.
        assertTrue("$logins logins in 8 s", logins <= 25)
        for (waits in listOf(waitsA, waitsB)) {
            assertTrue("waits $waits ms", waits.size >= 5)
            assertTrue("waits $waits ms", waits.first() < 300)
            // they grow up to the limit, not further (with no limit the fourth would be 800 ms)
            assertTrue("waits $waits ms", waits.all { it <= 750 })
            assertTrue("waits $waits ms", waits.takeLast(2).all { it >= 450 })
        }
        assertTrue(server.droppedViewers.get() >= 2)
        assertTrue(first.states.contains(CameraState.Unreachable(UnreachableCause.LOST)))
    }

    @Test
    fun aViewerThatThePrinterRefusesDoesNotDisturbTheOtherOne() {
        val server = rtsp().apply {
            loop = true
            viewerLimit = TlsStandIn.ViewerLimit.REFUSE_NEW
        }
        val first = Events()
        val second = Events()
        val a = stream(endpoint(closedPort(), server.port), first, scaledTiming())
        a.start(rtspCamera())
        waitFor("the first viewer") { a.state is CameraState.Streaming }
        val b = stream(endpoint(closedPort(), server.port), second, scaledTiming())
        b.start(rtspCamera())
        Thread.sleep(3_000)
        assertTrue(a.state is CameraState.Streaming)
        assertEquals(1, server.handshakes.get())
        assertTrue(server.refusedViewers.get() >= 3)
        assertTrue(second.videos.isEmpty())
        // 100, 200, 400, 800 ms between the attempts of the refused one: it never showed a picture
        assertTrue("${b.attempts.get()} attempts", b.attempts.get() in 3..7)
        b.close()
        assertSame(CameraState.Closed, second.log.last())
        closePromptly(a, first)
    }

    // ------------------------------------------------------------ slow listener

    @Test
    fun aSlowListenerGetsTheNewestPicture() {
        val server = chamber().apply { intervalMs = 5 }
        val events = Events(frameDelayMs = 150)
        val stream = stream(endpoint(server.port, closedPort()), events)
        stream.start(jpegCamera)
        waitFor("pictures dropped for the slow listener") { stream.framesDropped > 50 }
        val delivered = events.jpegs.size
        assertTrue("$delivered delivered, ${stream.framesDropped} dropped", delivered in 2..(stream.framesDropped / 3).toInt())
        for (frame in events.jpegs) assertTrue(PICTURES.any { it.contentEquals(frame.data) })
        closePromptly(stream, events, limitMs = 2_500)
    }

    @Test
    fun aSlowListenerGetsDecodableVideo() {
        val server = rtsp().apply {
            loop = true
            speed = 1.0
        }
        val events = Events(frameDelayMs = 120)
        val stream = stream(endpoint(closedPort(), server.port), events)
        stream.start(rtspCamera())
        // 25 frames per second, about 8 taken per second: the queue (30 frames) fills up
        waitFor("frames dropped", 20_000) { stream.framesDropped > 0 }
        waitFor("a key frame after the drop", 10_000) { events.videos.count { it.keyFrame } >= 3 }
        closePromptly(stream, events, limitMs = 2_500)
        val frames = events.videos
        assertTrue(frames.first().keyFrame)
        val probe = ffprobe(annexBFile("slow-listener", frames), "h264")
        // video resumes with a key frame: everything delivered can be decoded
        assertEquals(probe.toString(), frames.size, probe.frames)
        assertEquals(probe.toString(), "", probe.errors)
    }

    @Test
    fun aFailingListenerDoesNotStopTheStream() {
        val server = chamber().apply { intervalMs = 5 }
        val events = Events(failing = true)
        val stream = stream(endpoint(server.port, closedPort()), events)
        stream.start(jpegCamera)
        waitFor("pictures") { events.jpegs.size >= 10 }
        closePromptly(stream, events)
    }

    // ------------------------------------------------------------ close

    @Test
    fun closeEndsTheStreamAtOnceInEveryState() {
        val times = LinkedHashMap<String, Long>()

        // never started
        run {
            val events = Events()
            val stream = stream(endpoint(closedPort(), closedPort()), events)
            times["not started"] = closePromptly(stream, events)
            assertEquals(listOf<Any>(CameraState.Closed), events.log.toList())
        }
        // TLS handshake that the server never answers
        run {
            val server = rtsp(kind = null).apply { acceptMode = TlsStandIn.AcceptMode.HOLD }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("connected") { server.connections.get() == 1 }
            Thread.sleep(200)
            times["handshake"] = closePromptly(stream, events)
            waitFor("the connection closed") { server.disconnects.get() == 1 }
        }
        // waiting for an RTSP answer
        run {
            val server = rtsp().apply { answer = false }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events)
            stream.start(rtspCamera())
            waitFor("a request") { server.requests.isNotEmpty() }
            Thread.sleep(200)
            times["waiting for an answer"] = closePromptly(stream, events)
        }
        // waiting for a picture
        run {
            val server = chamber().apply { pictures = emptyList() }
            val events = Events()
            val stream = stream(endpoint(server.port, closedPort()), events)
            stream.start(jpegCamera)
            waitFor("logged in") { server.goodLogins.get() == 1 }
            Thread.sleep(200)
            times["waiting for a picture"] = closePromptly(stream, events)
        }
        // streaming video, with the real timing of the app
        run {
            val server = rtsp().apply { loop = true }
            val events = Events()
            val stream = stream(endpoint(closedPort(), server.port), events, CameraStream.Timing())
            stream.start(rtspCamera())
            waitFor("video") { events.videos.size >= 5 }
            times["streaming video"] = closePromptly(stream, events)
            waitFor("TEARDOWN") { server.teardowns.get() == 1 }
        }
        // streaming pictures, with the real timing of the app
        run {
            val server = chamber()
            val events = Events()
            val stream = stream(endpoint(server.port, closedPort()), events, CameraStream.Timing())
            stream.start(jpegCamera)
            waitFor("pictures") { events.jpegs.size >= 3 }
            times["streaming pictures"] = closePromptly(stream, events)
            waitFor("the connection closed") { server.disconnects.get() >= 1 }
        }
        // waiting before the next attempt
        run {
            val events = Events()
            val stream = stream(endpoint(closedPort(), closedPort()), events, fastTiming(backoffMs = 60_000))
            stream.start(jpegCamera)
            waitFor("Unreachable") { stream.state is CameraState.Unreachable }
            times["back-off"] = closePromptly(stream, events)
        }
        // a certificate the user has to decide on
        run {
            val server = chamber(context = otherTls)
            val events = Events()
            val stream = stream(endpoint(server.port, closedPort()), events)
            stream.start(jpegCamera)
            waitFor("CertificateProblem") { stream.state is CameraState.CertificateProblem }
            times["certificate problem"] = closePromptly(stream, events)
        }
        // switched off on the printer, and not a local address
        run {
            val events = Events()
            val stream = stream(endpoint(closedPort(), closedPort()), events)
            stream.start(CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "disable", liveViewDisabled = true))
            waitFor("DisabledOnPrinter") { stream.state == CameraState.DisabledOnPrinter }
            times["disabled"] = closePromptly(stream, events)
            val events2 = Events()
            val stream2 = stream(endpoint(closedPort(), closedPort(), ip = "203.0.113.5"), events2)
            stream2.start()
            waitFor("NotLocal") { stream2.state == CameraState.NotLocal }
            times["not local"] = closePromptly(stream2, events2)
            assertEquals(0, stream2.attempts.get())
        }
        // from the listener itself
        run {
            val server = chamber()
            val events = Events()
            val stream = stream(endpoint(server.port, closedPort()), events)
            val returned = CountDownLatch(1)
            events.onStateHook = { state ->
                if (state is CameraState.Streaming) {
                    stream.close()
                    returned.countDown()
                }
            }
            stream.start(jpegCamera)
            assertTrue("close() from the listener returned", returned.await(5, TimeUnit.SECONDS))
            waitFor("Closed delivered") { events.log.lastOrNull() === CameraState.Closed }
            waitFor("the camera threads to end", 3_000) { cameraThreads().isEmpty() }
        }
        println("close() took (ms): $times")
    }

    @Test
    fun closeDropsWhatWaitsForASlowListenerAndNothingFollowsClosed() {
        val server = rtsp().apply {
            loop = true
            speed = 1.0
        }
        val log = CopyOnWriteArrayList<Any>()
        val firstFrame = CountDownLatch(1)
        val release = CountDownLatch(1)
        val returned = AtomicBoolean()
        val framesAfterReturn = AtomicInteger()
        val listener = object : CameraListener {
            override fun onState(state: CameraState) {
                log.add(state)
            }

            override fun onFrame(frame: CameraFrame) {
                if (returned.get()) framesAfterReturn.incrementAndGet()
                log.add(frame)
                firstFrame.countDown()
                // a listener that is slow: the first call waits, every call takes 300 ms
                release.await(10, TimeUnit.SECONDS)
                Thread.sleep(300)
            }
        }
        val stream = streamTo(endpoint(closedPort(), server.port), listener)
        stream.start(rtspCamera())
        assertTrue(firstFrame.await(10, TimeUnit.SECONDS))
        // 25 frames per second: the queue for the listener fills up (it holds 30 at most)
        waitFor("frames waiting") { stream.framesWaiting in 5..20 }
        val dropped = stream.framesDropped
        val started = System.nanoTime()
        val closer = Thread {
            stream.close()
            returned.set(true)
        }.apply { start() }
        Thread.sleep(50)
        release.countDown()
        closer.join(5_000)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(returned.get())
        // the call that was running, then Closed: not the frames that waited
        assertTrue("close() took $ms ms", ms < 1_000)
        assertSame(CameraState.Closed, log.last())
        assertEquals(1, log.count { it is CameraFrame })
        assertTrue("the waiting frames count as dropped", stream.framesDropped >= dropped + 5)
        assertEquals(0, stream.framesWaiting)
        Thread.sleep(700)
        assertEquals(0, framesAfterReturn.get())
        assertSame(CameraState.Closed, log.last())
        assertEquals(1, log.count { it === CameraState.Closed })
        waitFor("the camera threads to end", 3_000) { cameraThreads().isEmpty() }
    }

    @Test
    fun aListenerThatThrowsErrorsDoesNotEndTheDelivery() {
        val server = chamber().apply { intervalMs = 20 }
        val throwables = ArrayDeque(listOf<Throwable>(NotImplementedError("a listener"), AssertionError("a listener"), OutOfMemoryError("a listener"), StackOverflowError(), IllegalStateException("a listener")))
        val log = CopyOnWriteArrayList<Any>()
        val listener = object : CameraListener {
            override fun onState(state: CameraState) {
                log.add(state)
            }

            override fun onFrame(frame: CameraFrame) {
                log.add(frame)
                synchronized(throwables) { throwables.removeFirstOrNull() }?.let { throw it }
            }
        }
        val stream = streamTo(endpoint(server.port, closedPort()), listener)
        stream.start(jpegCamera)
        waitFor("pictures after every failure") { log.count { it is CameraFrame } >= 10 }
        val started = System.nanoTime()
        stream.close()
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("close() took $ms ms", ms < 1_000)
        assertSame(CameraState.Closed, log.last())
        waitFor("the camera threads to end", 3_000) { cameraThreads().isEmpty() }
    }

    @Test
    fun callsFromManyThreadsAtOnceAreSafe() {
        val jpeg = chamber().apply { intervalMs = 5 }
        val video = rtsp().apply { loop = true }
        val events = Events()
        val stream = stream(endpoint(jpeg.port, video.port), events)
        stream.start(jpegCamera)
        waitFor("pictures") { events.jpegs.isNotEmpty() }
        val statuses = listOf(jpegCamera, rtspCamera(), CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "disable", liveViewDisabled = true), null)
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val threads = List(4) { n ->
            Thread {
                try {
                    val random = java.util.Random(n.toLong())
                    repeat(150) {
                        when (random.nextInt(3)) {
                            0 -> statuses[random.nextInt(4)]?.let { stream.update(it) }
                            1 -> stream.retryNow()
                            else -> stream.state.toString()
                        }
                        if (random.nextInt(10) == 0) Thread.sleep(5)
                    }
                } catch (e: Throwable) {
                    errors.add(e)
                }
            }.apply { start() }
        }
        threads.forEach { it.join(30_000) }
        assertTrue(errors.toString(), errors.isEmpty())
        closePromptly(stream, events, limitMs = 2_500)
    }
}
