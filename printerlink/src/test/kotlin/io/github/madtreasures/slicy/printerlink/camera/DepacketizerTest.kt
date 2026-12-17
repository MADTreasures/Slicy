package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.camera.standin.RtpClip
import java.io.File
import java.util.Base64
import java.util.Random
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

class DepacketizerTest {
    private fun b64(text: String) = Base64.getDecoder().decode(text)

    // parameter sets of the ffmpeg test clips (480x270 H.264, 352x198 H.265)
    private val sps264 = b64("Z2QAFazZQeCP6wEQAAADABAAAAMDIPFi2WA=")
    private val pps264 = b64("aO+DvLA=")
    private val vps265 = b64("QAEMAf//AWAAAAMAkAAAAwAAAwA8lZgJ")
    private val sps265 = b64("QgEBAWAAAAMAkAAAAwAAAwA8oAsIDJ9ZZWaSTK8BaAgAAAMACAAAAwDIQA==")
    private val pps265 = b64("RAHBcrRiQA==")

    private val random = Random(42)

    private fun nal(header: ByteArray, size: Int): ByteArray = header + ByteArray(size).also { random.nextBytes(it) }

    private fun idr264(size: Int = 3000) = nal(byteArrayOf(0x65), size)
    private fun p264(size: Int = 200) = nal(byteArrayOf(0x41), size)
    private fun idr265(size: Int = 3000) = nal(byteArrayOf(0x26, 0x01), size)
    private fun cra265(size: Int = 3000) = nal(byteArrayOf(0x2A, 0x01), size)
    private fun trail265(size: Int = 200) = nal(byteArrayOf(0x02, 0x01), size)
    private fun rasl265(size: Int = 200) = nal(byteArrayOf(0x10, 0x01), size) // type 8, RASL_N
    private fun radl265(size: Int = 200) = nal(byteArrayOf(0x0C, 0x01), size) // type 6, RADL_N
    private fun idrNoLeading265(size: Int = 3000) = nal(byteArrayOf(0x28, 0x01), size) // type 20, IDR_N_LP

    /** The NAL unit with the type BLA_N_LP (18) instead of its own. */
    private fun asBla(nal: ByteArray) = nal.copyOf().also { it[0] = ((it[0].toInt() and 0x81) or (18 shl 1)).toByte() }

    // --- packetization by hand (RFC 6184 / RFC 7798) ---

    private fun stapA(vararg nals: ByteArray): ByteArray {
        val nri = nals.maxOf { it[0].toInt() and 0x60 }
        val out = java.io.ByteArrayOutputStream()
        out.write(nri or 24)
        for (n in nals) {
            out.write(n.size shr 8)
            out.write(n.size and 0xFF)
            out.write(n)
        }
        return out.toByteArray()
    }

    /** [data] from [from] on in pieces of at most [piece] bytes. */
    private fun pieces(data: ByteArray, from: Int, piece: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = from
        while (i < data.size) {
            out.add(data.copyOfRange(i, minOf(data.size, i + piece)))
            i += piece
        }
        return out
    }

    private fun fuA(nal: ByteArray, piece: Int): List<ByteArray> {
        val chunks = pieces(nal, 1, piece)
        return chunks.mapIndexed { i, chunk ->
            val start = if (i == 0) 0x80 else 0
            val end = if (i == chunks.size - 1) 0x40 else 0
            byteArrayOf(((nal[0].toInt() and 0xE0) or 28).toByte(), (start or end or (nal[0].toInt() and 0x1F)).toByte()) + chunk
        }
    }

    private fun ap(donl: Boolean, vararg nals: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(48 shl 1)
        out.write(1)
        nals.forEachIndexed { i, n ->
            if (donl) {
                if (i == 0) {
                    out.write(0)
                    out.write(7)
                } else {
                    out.write(0)
                }
            }
            out.write(n.size shr 8)
            out.write(n.size and 0xFF)
            out.write(n)
        }
        return out.toByteArray()
    }

    private fun fu265(nal: ByteArray, piece: Int, donl: Boolean = false): List<ByteArray> {
        val type = (nal[0].toInt() shr 1) and 0x3F
        val chunks = pieces(nal, 2, piece)
        return chunks.mapIndexed { i, chunk ->
            val start = if (i == 0) 0x80 else 0
            val end = if (i == chunks.size - 1) 0x40 else 0
            val head = byteArrayOf(((nal[0].toInt() and 0x81) or (49 shl 1)).toByte(), nal[1], (start or end or type).toByte())
            if (i == 0 && donl) head + byteArrayOf(0, 9) + chunk else head + chunk
        }
    }

    private fun single265(nal: ByteArray, donl: Boolean) = if (donl) byteArrayOf(nal[0], nal[1], 0, 5) + nal.copyOfRange(2, nal.size) else nal

    /** Sends payloads as packets with consecutive sequence numbers; the last of each access unit gets the marker. */
    private class Sender(val depacketizer: VideoDepacketizer, var sequence: Int = 1000, var ssrc: Long = 0x1234) {
        fun accessUnit(timestamp: Long, payloads: List<ByteArray>, marker: Boolean = true, skip: Set<Int> = emptySet()) {
            payloads.forEachIndexed { i, payload ->
                val seq = sequence
                sequence = (sequence + 1) and 0xFFFF
                if (i in skip) return@forEachIndexed
                depacketizer.push(RtpPacket.parse(Rtp.packet(seq, timestamp, payload, marker = marker && i == payloads.size - 1, ssrc = ssrc))!!)
            }
        }

        fun raw(sequence: Int, timestamp: Long, payload: ByteArray, marker: Boolean = true, payloadType: Int = 96) {
            depacketizer.push(RtpPacket.parse(Rtp.packet(sequence, timestamp, payload, marker = marker, payloadType = payloadType, ssrc = ssrc))!!)
        }
    }

    private fun h264(sets: List<ByteArray> = listOf(sps264, pps264), frames: MutableList<VideoFrame>) =
        VideoDepacketizer(CameraCodec.H264, 96, 90000, sets, donl = false, emit = { frames.add(it) }, clock = { 77L })

    private fun h265(sets: List<ByteArray> = listOf(vps265, sps265, pps265), donl: Boolean = false, frames: MutableList<VideoFrame>) =
        VideoDepacketizer(CameraCodec.H265, 96, 90000, sets, donl = donl, emit = { frames.add(it) })

    @Test
    fun h264SingleNalUnitsWithParameterSetsFromTheDescription() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(frames = frames)
        assertEquals(480, d.format!!.width)
        val sender = Sender(d)
        val idr = idr264(500)
        val p = p264()
        sender.accessUnit(1000, listOf(idr))
        sender.accessUnit(4600, listOf(p))
        assertEquals(2, frames.size)
        assertTrue(frames[0].keyFrame)
        assertArrayEquals(AnnexB.join(listOf(sps264, pps264, idr)), frames[0].data)
        assertEquals(0L, frames[0].presentationTimeUs)
        assertEquals(77L, frames[0].receivedNanos)
        assertFalse(frames[1].keyFrame)
        assertArrayEquals(AnnexB.join(listOf(p)), frames[1].data)
        assertEquals(40_000L, frames[1].presentationTimeUs)
        assertEquals(480 to 270, frames[1].format.width to frames[1].format.height)
        assertEquals(2, frames[0].format.codecSpecificData().size)
    }

    @Test
    fun h264ParameterSetsOnlyInTheStreamStapAAndFuA() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(sets = emptyList(), frames = frames)
        assertNull(d.format)
        val sender = Sender(d)
        // a frame before any parameter set cannot be decoded
        sender.accessUnit(0, fuA(idr264(), 1000))
        assertEquals(0, frames.size)
        val sei = nal(byteArrayOf(0x06), 20)
        val idr = idr264(5000)
        sender.accessUnit(3600, listOf(stapA(sps264, pps264, sei)) + fuA(idr, 1400))
        assertEquals(1, frames.size)
        assertTrue(frames[0].keyFrame)
        assertArrayEquals(AnnexB.join(listOf(sps264, pps264, sei, idr)), frames[0].data)
        assertEquals(480, frames[0].format.width)
        assertEquals(270, frames[0].format.height)
    }

    @Test
    fun fragmentedUnitsAreReassembledExactly() {
        for (size in listOf(1, 2, 100, 1399, 1400, 1401, 20_000)) for (piece in listOf(1, 7, 1400)) {
            val frames = ArrayList<VideoFrame>()
            val idr = idr264(size)
            Sender(h264(frames = frames)).accessUnit(0, fuA(idr, piece))
            assertEquals("$size/$piece", 1, frames.size)
            assertArrayEquals(AnnexB.join(listOf(sps264, pps264, idr)), frames[0].data)
        }
    }

    @Test
    fun aLostPacketDropsItsFrameAndEverythingUpToTheNextKeyFrame() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(frames = frames)
        val sender = Sender(d)
        sender.accessUnit(0, fuA(idr264(5000), 1000), skip = setOf(2))
        sender.accessUnit(3600, listOf(p264()))
        sender.accessUnit(7200, listOf(p264()))
        assertEquals(0, frames.size)
        assertEquals(1L, d.packetsLost)
        val idr = idr264(5000)
        sender.accessUnit(10800, fuA(idr, 1000))
        val p = p264()
        sender.accessUnit(14400, listOf(p))
        assertEquals(2, frames.size)
        assertTrue(frames[0].keyFrame)
        assertArrayEquals(AnnexB.join(listOf(sps264, pps264, idr)), frames[0].data)
        assertArrayEquals(AnnexB.join(listOf(p)), frames[1].data)
        assertEquals(3L, d.framesDropped)
    }

    @Test
    fun whyNoFrameCameOutIsTold() {
        // only packets of another payload type
        run {
            val d = h264(frames = ArrayList())
            Sender(d).raw(1, 0, idr264(10), payloadType = 97)
            assertEquals(UnsupportedCause.PAYLOAD_TYPE, d.undecodableCause())
            assertFalse(d.waitsForKeyFrame(0))
        }
        // packets, but never a complete frame (fragments without their start)
        run {
            val d = h264(frames = ArrayList())
            val sender = Sender(d)
            sender.accessUnit(0, fuA(idr264(5000), 1000), skip = setOf(0))
            sender.accessUnit(3600, fuA(p264(3000), 1000), skip = setOf(0))
            assertEquals(UnsupportedCause.UNREADABLE, d.undecodableCause())
            assertFalse(d.waitsForKeyFrame(0))
        }
        // complete frames, key frames among them, but no parameter sets
        run {
            val frames = ArrayList<VideoFrame>()
            val d = h264(sets = emptyList(), frames = frames)
            val sender = Sender(d)
            sender.accessUnit(0, listOf(idr264()))
            sender.accessUnit(3600, listOf(p264()))
            assertEquals(0, frames.size)
            assertEquals(UnsupportedCause.NO_PARAMETER_SETS, d.undecodableCause())
            assertFalse(d.waitsForKeyFrame(0))
        }
        // complete frames with parameter sets, but no key frame yet: that may still come
        run {
            val frames = ArrayList<VideoFrame>()
            val d = h264(frames = frames)
            val sender = Sender(d)
            sender.accessUnit(0, listOf(p264()))
            sender.accessUnit(3600, listOf(p264()))
            assertEquals(0, frames.size)
            assertEquals(UnsupportedCause.NO_KEY_FRAME, d.undecodableCause())
            assertTrue(d.waitsForKeyFrame(0))
            sender.accessUnit(7200, listOf(idr264()))
            assertEquals(1, frames.size)
            assertFalse(d.waitsForKeyFrame(d.framesComplete))
            // after a loss, the complete frames that follow wait for the next key frame
            val complete = d.framesComplete
            sender.accessUnit(10800, fuA(p264(3000), 1000), skip = setOf(1))
            assertFalse(d.waitsForKeyFrame(complete))
            sender.accessUnit(14400, listOf(p264()))
            assertTrue(d.waitsForKeyFrame(complete))
            sender.accessUnit(18000, listOf(idr264()))
            assertEquals(2, frames.size)
            assertFalse(d.waitsForKeyFrame(complete))
        }
    }

    @Test
    fun beforeTheFirstKeyFrameItIsWaitedForAlsoWithoutParameterSets() {
        // parameter sets only in the stream, in front of the key frames: before the first one
        // they are unknown, and they come with it
        for (codec in listOf(CameraCodec.H264, CameraCodec.H265)) {
            val frames = ArrayList<VideoFrame>()
            val d = if (codec == CameraCodec.H264) h264(sets = emptyList(), frames = frames) else h265(sets = emptyList(), frames = frames)
            val sender = Sender(d)
            val picture = if (codec == CameraCodec.H264) p264() else trail265()
            sender.accessUnit(0, listOf(picture))
            sender.accessUnit(3600, listOf(picture))
            assertEquals(0, frames.size)
            assertTrue(codec.name, d.waitsForKeyFrame(0))
            // what is told when the wait for a key frame is over: the parameter sets never came
            assertEquals(UnsupportedCause.NO_PARAMETER_SETS, d.undecodableCause())
            val key = if (codec == CameraCodec.H264) listOf(sps264, pps264, idr264()) else listOf(vps265, sps265, pps265, idr265())
            sender.accessUnit(7200, key)
            assertEquals(codec.name, 1, frames.size)
            assertTrue(frames[0].keyFrame)
            assertFalse(d.waitsForKeyFrame(d.framesComplete))
        }
        // a key frame without them ends the wait: nothing could ever be decoded
        val d = h264(sets = emptyList(), frames = ArrayList())
        val sender = Sender(d)
        sender.accessUnit(0, listOf(p264()))
        assertTrue(d.waitsForKeyFrame(0))
        sender.accessUnit(3600, listOf(idr264()))
        sender.accessUnit(7200, listOf(p264()))
        assertFalse(d.waitsForKeyFrame(0))
        assertEquals(UnsupportedCause.NO_PARAMETER_SETS, d.undecodableCause())
    }

    @Test
    fun aLostLastPacketDamagesTheFrameEvenWithoutAMarker() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h264(frames = frames))
        sender.accessUnit(0, listOf(idr264(100)))
        // the end of this frame (and its marker) is lost; the next frame shows the gap
        sender.accessUnit(3600, fuA(p264(3000), 1000), skip = setOf(2))
        sender.accessUnit(7200, listOf(p264()))
        assertEquals(1, frames.size)
    }

    @Test
    fun packetsOutOfOrderCountAsLostAndLateOnesAreIgnored() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(frames = frames)
        val sender = Sender(d)
        val idr = idr264(3000)
        val fragments = fuA(idr, 1000)
        // 1000, 1002, 1001: the second arrives late
        sender.raw(1000, 0, fragments[0], marker = false)
        sender.raw(1002, 0, fragments[2], marker = true)
        sender.raw(1001, 0, fragments[1], marker = false)
        assertEquals(0, frames.size)
        assertEquals(1L, d.packetsLost)
        assertEquals(1L, d.packetsLate)
        // a duplicate is ignored without damage
        val next = idr264(100)
        sender.raw(1003, 3600, next, marker = true)
        sender.raw(1003, 3600, next, marker = true)
        assertEquals(1, frames.size)
        assertEquals(2L, d.packetsLate)
    }

    @Test
    fun aFrameEndsWhenTheTimestampChangesIfTheMarkerIsMissing() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h264(frames = frames))
        val idr = idr264(100)
        sender.accessUnit(0, listOf(idr), marker = false)
        assertEquals(0, frames.size)
        sender.accessUnit(3600, listOf(p264()), marker = false)
        assertEquals(1, frames.size)
        assertArrayEquals(AnnexB.join(listOf(sps264, pps264, idr)), frames[0].data)
    }

    @Test
    fun sequenceNumbersAndTimestampsWrapAround() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(frames = frames)
        val sender = Sender(d, sequence = 65533)
        var timestamp = 0xFFFFFFFFL - 3600
        sender.accessUnit(timestamp, fuA(idr264(3000), 1000))
        repeat(5) {
            timestamp = (timestamp + 3600) and 0xFFFFFFFFL
            sender.accessUnit(timestamp, listOf(p264()))
        }
        assertEquals(6, frames.size)
        assertEquals(0L, d.packetsLost)
        assertEquals((0 until 6).map { it * 40_000L }, frames.map { it.presentationTimeUs })
    }

    @Test
    fun anotherSourceStartsOverAtAKeyFrame() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h264(frames = frames))
        sender.accessUnit(0, listOf(idr264(100)))
        sender.ssrc = 0x9999
        sender.sequence = 5
        sender.accessUnit(500_000, listOf(p264()))
        assertEquals(1, frames.size)
        sender.accessUnit(503_600, listOf(idr264(100)))
        assertEquals(2, frames.size)
        assertTrue(frames[1].keyFrame)
    }

    @Test
    fun otherPayloadTypesAndUnknownPacketsAreIgnored() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(frames = frames)
        val sender = Sender(d)
        sender.raw(1, 0, idr264(10), payloadType = 97)
        sender.raw(2, 0, byteArrayOf(0x1E, 1, 2)) // type 30: undefined
        assertEquals(0, frames.size)
        assertEquals(2L, d.packetsIgnored)
    }

    @Test
    fun theDelimiterStaysFirst() {
        val frames = ArrayList<VideoFrame>()
        val aud = byteArrayOf(0x09, 0xF0.toByte())
        val idr = idr264(50)
        Sender(h264(frames = frames)).accessUnit(0, listOf(stapA(aud, idr)))
        assertArrayEquals(AnnexB.join(listOf(aud, sps264, pps264, idr)), frames[0].data)
    }

    @Test
    fun malformedOrUnsupportedPacketsDamageTheirFrame() {
        val broken = listOf(
            byteArrayOf(24, 0, 50, 1, 2), // STAP-A unit longer than the packet
            byteArrayOf(24, 0, 0), // STAP-A unit of size 0
            byteArrayOf(24), // STAP-A without units
            byteArrayOf(25, 0, 0, 0, 1, 0x65), // STAP-B
            byteArrayOf(29, 0x85.toByte(), 0, 0, 1), // FU-B
            byteArrayOf(28), // FU-A without its header
            byteArrayOf(28, 0x05, 1, 2), // FU-A continuation without a start
            ByteArray(0),
        )
        for (payload in broken) {
            val frames = ArrayList<VideoFrame>()
            val sender = Sender(h264(frames = frames))
            sender.accessUnit(0, listOf(idr264(10), payload))
            sender.accessUnit(3600, listOf(p264()))
            assertEquals(payload.toList().toString(), 0, frames.size)
        }
    }

    @Test
    fun aFrameTooLargeIsDropped() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h264(frames = frames))
        val huge = idr264(VideoDepacketizer.MAX_ACCESS_UNIT_BYTES + 10)
        sender.accessUnit(0, fuA(huge, 60_000))
        assertEquals(0, frames.size)
        sender.accessUnit(3600, listOf(idr264(100)))
        assertEquals(1, frames.size)
    }

    @Test
    fun h265SingleApAndFu() {
        val frames = ArrayList<VideoFrame>()
        val d = h265(sets = emptyList(), frames = frames)
        val sender = Sender(d)
        val idr = idr265(4000)
        sender.accessUnit(0, listOf(ap(false, vps265, sps265, pps265)) + fu265(idr, 1400))
        val trail = trail265()
        sender.accessUnit(3600, listOf(trail))
        val cra = cra265(500)
        sender.accessUnit(7200, listOf(cra))
        assertEquals(3, frames.size)
        assertTrue(frames[0].keyFrame)
        assertArrayEquals(AnnexB.join(listOf(vps265, sps265, pps265, idr)), frames[0].data)
        assertEquals(352 to 198, frames[0].format.width to frames[0].format.height)
        assertArrayEquals(AnnexB.join(listOf(trail)), frames[1].data)
        assertTrue(frames[2].keyFrame) // CRA is a random access point
        assertArrayEquals(AnnexB.join(listOf(vps265, sps265, pps265, cra)), frames[2].data)
        assertEquals(1, frames[0].format.codecSpecificData().size)
    }

    @Test
    fun h265WithDecodingOrderNumbers() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h265(sets = emptyList(), donl = true, frames = frames))
        val idr = idr265(4000)
        val trail = trail265()
        sender.accessUnit(0, listOf(ap(true, vps265, sps265, pps265)) + fu265(idr, 1400, donl = true))
        sender.accessUnit(3600, listOf(single265(trail, donl = true)))
        assertEquals(2, frames.size)
        assertArrayEquals(AnnexB.join(listOf(vps265, sps265, pps265, idr)), frames[0].data)
        assertArrayEquals(AnnexB.join(listOf(trail)), frames[1].data)
    }

    @Test
    fun h265LossWaitsForTheNextRandomAccessPoint() {
        val frames = ArrayList<VideoFrame>()
        val d = h265(frames = frames)
        val sender = Sender(d)
        sender.accessUnit(0, fu265(idr265(4000), 1000), skip = setOf(1))
        sender.accessUnit(3600, listOf(trail265()))
        assertEquals(0, frames.size)
        sender.accessUnit(7200, listOf(idr265(100)))
        assertEquals(1, frames.size)
    }

    @Test
    fun aJumpInTheSequenceNumbersStartsOverAtTheNextKeyFrame() {
        // the sender starts its numbering over within the same source (its encoder restarted):
        // far ahead (beyond half the number range, so it looks like "behind"), behind, or ahead
        for (jump in listOf(40_000, -20_000, 5_000)) {
            val frames = ArrayList<VideoFrame>()
            val d = h264(frames = frames)
            val sender = Sender(d, sequence = 100)
            var timestamp = 0L
            fun pictures(count: Int, keyEvery: Int = 25) = repeat(count) { i ->
                sender.accessUnit(timestamp, if (i % keyEvery == 0) fuA(idr264(3000), 1000) else listOf(p264()))
                timestamp += 3600
            }
            pictures(50)
            assertEquals(50, frames.size)
            frames.clear()
            sender.sequence = (sender.sequence + jump) and 0xFFFF
            // 10 pictures that refer to earlier ones, then 20 groups that start with a key frame
            repeat(10) {
                sender.accessUnit(timestamp, listOf(p264()))
                timestamp += 3600
            }
            pictures(500)
            assertEquals("jump $jump", 500, frames.size)
            assertTrue(frames[0].keyFrame)
            assertEquals(1L, d.discontinuities)
            assertEquals(0L, d.packetsLate)
            assertEquals(0L, d.packetsLost)
            // presentation times start over with the first key frame after the jump
            assertEquals((0 until 500).map { it * 40_000L }, frames.map { it.presentationTimeUs })
        }
    }

    @Test
    fun aKeyFrameWhereDecodingStartsOrResumesComesWithoutItsLeadingPictures() {
        val t = 3600L
        // starts at a CRA: its RASL pictures refer to pictures before it, its RADL ones are shown before it
        run {
            val frames = ArrayList<VideoFrame>()
            val sender = Sender(h265(frames = frames))
            val cra = cra265(500)
            val trail = trail265()
            sender.accessUnit(10 * t, listOf(cra))
            sender.accessUnit(8 * t, listOf(rasl265()))
            sender.accessUnit(7 * t, listOf(rasl265()))
            sender.accessUnit(9 * t, listOf(radl265()))
            sender.accessUnit(11 * t, listOf(trail))
            sender.accessUnit(12 * t, listOf(trail265()))
            assertEquals(3, frames.size)
            assertArrayEquals(AnnexB.join(listOf(vps265, sps265, pps265, cra)), frames[0].data)
            assertArrayEquals(AnnexB.join(listOf(trail)), frames[1].data)
            assertEquals(listOf(0L, 40_000L, 80_000L), frames.map { it.presentationTimeUs })
            assertTrue(frames.none { it.leading })
        }
        // decoding goes on through a CRA: its leading pictures are decodable and delivered
        run {
            val frames = ArrayList<VideoFrame>()
            val sender = Sender(h265(frames = frames))
            sender.accessUnit(0, listOf(idrNoLeading265()))
            sender.accessUnit(1 * t, listOf(trail265()))
            sender.accessUnit(4 * t, listOf(cra265(500)))
            sender.accessUnit(2 * t, listOf(rasl265()))
            sender.accessUnit(3 * t, listOf(radl265()))
            sender.accessUnit(5 * t, listOf(trail265()))
            assertEquals(6, frames.size)
            assertEquals(listOf(false, false, false, true, true, false), frames.map { it.leading })
            assertEquals(listOf(0L, 40_000L, 160_000L, 80_000L, 120_000L, 200_000L), frames.map { it.presentationTimeUs })
        }
        // decoding resumes at a CRA after a loss: its leading pictures are dropped, and it comes
        // as BLA_N_LP (a new coded video sequence for the decoder)
        run {
            val frames = ArrayList<VideoFrame>()
            val d = h265(frames = frames)
            val sender = Sender(d)
            sender.accessUnit(0, listOf(idrNoLeading265()))
            sender.accessUnit(1 * t, fu265(trail265(3000), 1000), skip = setOf(1))
            sender.accessUnit(2 * t, listOf(trail265()))
            val cra = cra265(500)
            sender.accessUnit(5 * t, listOf(cra))
            sender.accessUnit(3 * t, listOf(rasl265()))
            sender.accessUnit(4 * t, listOf(radl265()))
            val trail = trail265()
            sender.accessUnit(6 * t, listOf(trail))
            assertEquals(3, frames.size)
            assertArrayEquals(AnnexB.join(listOf(vps265, sps265, pps265, asBla(cra))), frames[1].data)
            assertArrayEquals(AnnexB.join(listOf(trail)), frames[2].data)
            assertEquals(listOf(0L, 200_000L, 240_000L), frames.map { it.presentationTimeUs })
        }
        // starts at an IDR with decodable leading pictures (RADL): shown before it, so not delivered
        run {
            val frames = ArrayList<VideoFrame>()
            val sender = Sender(h265(frames = frames))
            sender.accessUnit(2 * t, listOf(idr265(500)))
            sender.accessUnit(0, listOf(radl265()))
            sender.accessUnit(1 * t, listOf(radl265()))
            sender.accessUnit(3 * t, listOf(trail265()))
            assertEquals(listOf(0L, 40_000L), frames.map { it.presentationTimeUs })
        }
    }

    /** The first picture NAL unit type of an access unit in Annex-B format. */
    private fun pictureType(accessUnit: ByteArray): Int = AnnexB.split(accessUnit).map { H265Nal.type(it) }.first { it in 0..31 }

    /** Feeds the H.265 clip (an open GOP from ffmpeg: IDR, then a CRA with RASL pictures) and decodes the output with ffmpeg. */
    private fun clipThrough(name: String, leaveOut: (accessUnit: Int) -> Boolean): Pair<List<VideoFrame>, String> {
        Assume.assumeTrue("needs ffmpeg and ffprobe", RtpClip.ffmpegAvailable())
        val clip = RtpClip.of(RtpClip.Kind.H265, File("build/camera-it/clips"))
        val track = VideoTrack.choose(SessionDescription.parse(clip.sdp))
        val frames = ArrayList<VideoFrame>()
        val d = VideoDepacketizer(CameraCodec.H265, track.payloadType, track.clockRate, track.parameterSets, track.donl, emit = { frames.add(it) })
        var timestamp = -1L
        var accessUnit = -1
        for (packet in clip.packets) {
            val parsed = RtpPacket.parse(packet.data.copyOf())!!
            if (parsed.timestamp != timestamp) {
                accessUnit++
                timestamp = parsed.timestamp
            }
            if (!leaveOut(accessUnit)) d.push(parsed)
        }
        val directory = File("build/camera-it/out").apply { mkdirs() }
        val file = File(directory, "$name.h265")
        file.outputStream().use { out -> for (frame in frames) out.write(frame.data) }
        val md5 = File(directory, "$name.md5")
        val process = ProcessBuilder("ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "hevc", "-i", file.path, "-f", "framemd5", md5.path)
            .redirectErrorStream(true).start()
        val errors = process.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        assertTrue("ffmpeg did not finish", process.waitFor(60, TimeUnit.SECONDS))
        val decoded = md5.readLines().count { it.isNotBlank() && !it.startsWith("#") }
        assertEquals("$name: every delivered picture decodes ($errors)", frames.size, decoded)
        return frames to errors
    }

    @Test
    fun theH265ClipDecodesCompletelyWhereverDecodingStarts() {
        // everything: the RASL pictures after the CRA are delivered and decode
        val (all, allErrors) = clipThrough("h265-all") { false }
        assertEquals(50, all.size)
        assertEquals("", allErrors)
        assertEquals(3, all.count { it.leading && pictureType(it.data) in 8..9 })
        // a loss in the first group: decoding resumes at the CRA, without its RASL pictures,
        // whose references the decoder never got ("Could not find ref" in ffmpeg otherwise)
        val (resumed, resumedErrors) = clipThrough("h265-loss") { it == 5 }
        assertEquals("", resumedErrors)
        assertTrue(resumed.none { pictureType(it.data) in 8..9 })
        assertTrue(resumed.all { it.presentationTimeUs >= 0 })
        // starting at the CRA: the same, and the presentation times start at 0
        val (fromCra, fromCraErrors) = clipThrough("h265-from-cra") { it < 22 }
        assertEquals("", fromCraErrors)
        assertEquals(21, pictureType(fromCra[0].data))
        assertEquals(0L, fromCra[0].presentationTimeUs)
        assertTrue(fromCra.none { pictureType(it.data) in 8..9 })
        assertTrue(fromCra.all { it.presentationTimeUs >= 0 })
    }

    // ------------------------------------------------------------ picture boundaries without marker bits

    /** An H.264 slice of [type] (1 or 5); [first]: first_mb_in_slice 0, else 1. */
    private fun slice264(type: Int, first: Boolean, size: Int = 300) =
        nal(byteArrayOf((0x60 or type).toByte(), if (first) 0x88.toByte() else 0x44), size)

    /** An H.265 slice segment of [type] in [layer]; [first]: first_slice_segment_in_pic_flag. */
    private fun slice265(type: Int, first: Boolean, layer: Int = 0, size: Int = 300) =
        nal(byteArrayOf(((type shl 1) or (layer shr 5)).toByte(), (((layer and 31) shl 3) or 1).toByte(), if (first) 0xC0.toByte() else 0x40), size)

    @Test
    fun h264PicturesEndWhereTheNextOneStartsWithoutMarkerOrNewTimestamp() {
        val aud = byteArrayOf(0x09, 0xF0.toByte())
        val starters = listOf(
            "delimiter" to listOf(aud),
            "SPS" to listOf(sps264, pps264),
            "PPS" to listOf(pps264),
            "SEI" to listOf(nal(byteArrayOf(0x06), 20)),
            "type 14" to listOf(nal(byteArrayOf(0x0E), 10)),
            "first slice" to emptyList(),
        )
        for ((name, before) in starters) {
            val frames = ArrayList<VideoFrame>()
            val sender = Sender(h264(frames = frames))
            // a key picture in three slices, then the next picture: one timestamp, no marker bit
            val key = listOf(slice264(5, true), slice264(5, false), slice264(5, false))
            val next = before + listOf(slice264(1, true), slice264(1, false))
            sender.accessUnit(0, key, marker = false)
            assertEquals(name, 0, frames.size)
            sender.accessUnit(0, next, marker = false)
            assertEquals(name, 1, frames.size)
            assertArrayEquals(name, AnnexB.join(listOf(sps264, pps264) + key), frames[0].data)
            // the second picture is handed on when a third one starts
            sender.accessUnit(0, listOf(aud, slice264(1, true)), marker = false)
            assertEquals(name, 2, frames.size)
            assertArrayEquals(name, AnnexB.join(next), frames[1].data)
            assertFalse(frames[1].keyFrame)
            assertEquals(listOf(0L, 0L), frames.map { it.presentationTimeUs })
        }
    }

    @Test
    fun h264NalUnitsOfThePictureItselfDoNotEndIt() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h264(frames = frames))
        val filler = nal(byteArrayOf(0x0C), 30) // type 12
        val partitionB = nal(byteArrayOf(0x23), 40) // type 3: no first_mb_in_slice
        val picture = listOf(slice264(5, true), slice264(5, false), filler, partitionB, slice264(5, false))
        sender.accessUnit(0, picture, marker = false)
        assertEquals(0, frames.size)
        // a STAP-A with the last slice of this picture and the first one of the next
        val last = slice264(5, false)
        val next = slice264(1, true)
        sender.accessUnit(0, listOf(stapA(last, next)), marker = true)
        assertEquals(2, frames.size)
        assertArrayEquals(AnnexB.join(listOf(sps264, pps264) + picture + listOf(last)), frames[0].data)
        assertArrayEquals(AnnexB.join(listOf(next)), frames[1].data)
    }

    @Test
    fun h265PicturesEndWhereTheNextOneStartsWithoutMarkerOrNewTimestamp() {
        val aud = byteArrayOf(0x46, 0x01, 0x50)
        val starters = listOf(
            "delimiter" to listOf(aud),
            "VPS" to listOf(vps265, sps265, pps265),
            "SPS" to listOf(sps265),
            "PPS" to listOf(pps265),
            "prefix SEI" to listOf(nal(byteArrayOf(0x4E, 0x01), 20)),
            "type 41" to listOf(nal(byteArrayOf(0x52, 0x01), 10)),
            "first slice segment" to emptyList(),
        )
        for ((name, before) in starters) {
            val frames = ArrayList<VideoFrame>()
            val sender = Sender(h265(frames = frames))
            val key = listOf(slice265(19, true), slice265(19, false), slice265(19, false))
            val next = before + listOf(slice265(1, true), slice265(1, false))
            sender.accessUnit(0, key, marker = false)
            assertEquals(name, 0, frames.size)
            sender.accessUnit(0, next, marker = false)
            assertEquals(name, 1, frames.size)
            assertArrayEquals(name, AnnexB.join(listOf(vps265, sps265, pps265) + key), frames[0].data)
            sender.accessUnit(0, listOf(aud), marker = false)
            assertEquals(name, 2, frames.size)
            assertArrayEquals(name, AnnexB.join(next), frames[1].data)
            assertEquals(listOf(0L, 0L), frames.map { it.presentationTimeUs })
        }
        // NAL unit types 48 to 55 can only come in an aggregation packet
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h265(frames = frames))
        val key = slice265(19, true)
        val unspecified = nal(byteArrayOf((51 shl 1).toByte(), 0x01), 10)
        val next = slice265(1, true)
        sender.accessUnit(0, listOf(key), marker = false)
        sender.accessUnit(0, listOf(ap(false, unspecified, next)), marker = true)
        assertEquals(2, frames.size)
        assertArrayEquals(AnnexB.join(listOf(unspecified, next)), frames[1].data)
    }

    @Test
    fun h265NalUnitsOfThePictureItselfDoNotEndIt() {
        val frames = ArrayList<VideoFrame>()
        val sender = Sender(h265(frames = frames))
        val suffixSei = nal(byteArrayOf(0x50, 0x01), 20) // type 40
        val layer1Sei = nal(byteArrayOf(0x4E, 0x09), 20) // prefix SEI of layer 1
        val layer1Slice = slice265(1, true, layer = 1)
        val picture = listOf(slice265(19, true), slice265(19, false), suffixSei, layer1Sei, layer1Slice, slice265(19, false))
        sender.accessUnit(0, picture, marker = false)
        assertEquals(0, frames.size)
        val next = slice265(1, true)
        sender.accessUnit(0, listOf(next), marker = true)
        assertEquals(2, frames.size)
        assertArrayEquals(AnnexB.join(listOf(vps265, sps265, pps265) + picture), frames[0].data)
        assertArrayEquals(AnnexB.join(listOf(next)), frames[1].data)
    }

    @Test
    fun nalUnitsWithoutAPictureGoInFrontOfTheNextOne() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(sets = emptyList(), frames = frames)
        val sender = Sender(d)
        // parameter sets in packets of their own, with a timestamp and marker bit of their own
        sender.accessUnit(0, listOf(stapA(sps264, pps264)))
        assertEquals(0, frames.size)
        assertEquals(0L, d.framesComplete)
        val idr = slice264(5, true)
        sender.accessUnit(3600, listOf(idr))
        assertEquals(1, frames.size)
        assertArrayEquals(AnnexB.join(listOf(sps264, pps264, idr)), frames[0].data)
        // an SEI message alone in an access unit: it goes with the next picture
        val sei = nal(byteArrayOf(0x06), 20)
        sender.accessUnit(7200, listOf(sei))
        val p = slice264(1, true)
        sender.accessUnit(10800, listOf(p))
        assertEquals(2, frames.size)
        assertArrayEquals(AnnexB.join(listOf(sei, p)), frames[1].data)
        assertEquals(2L, d.framesComplete)
    }

    @Test
    fun aLossRightBeforeTheStartOfAPictureDamagesThatPictureToo() {
        val frames = ArrayList<VideoFrame>()
        val d = h264(frames = frames)
        val sender = Sender(d)
        val aud = byteArrayOf(0x09, 0xF0.toByte())
        sender.accessUnit(0, listOf(aud, slice264(5, true)), marker = false)
        // lost: the delimiter and new parameter sets of the next key picture; its slice comes
        sender.accessUnit(0, listOf(stapA(aud, sps264, pps264), slice264(5, true)), marker = false, skip = setOf(0))
        // the key picture after that is complete
        val idr = slice264(5, true)
        sender.accessUnit(0, listOf(aud, idr), marker = false)
        sender.accessUnit(0, listOf(aud), marker = false)
        assertEquals(1L, d.packetsLost)
        assertEquals(1, frames.size)
        assertArrayEquals(AnnexB.join(listOf(aud, sps264, pps264, idr)), frames[0].data)
    }

    /** The access units that the depacketizer makes of [packets] of a clip of [kind]. */
    private fun depacketize(kind: RtpClip.Kind, clip: RtpClip, packets: List<ByteArray>): List<VideoFrame> {
        val track = VideoTrack.choose(SessionDescription.parse(clip.sdp))
        val frames = ArrayList<VideoFrame>()
        val codec = if (kind.codec == "h264") CameraCodec.H264 else CameraCodec.H265
        val d = VideoDepacketizer(codec, track.payloadType, track.clockRate, track.parameterSets, track.donl, emit = { frames.add(it) })
        for (packet in packets) d.push(RtpPacket.parse(packet)!!)
        assertEquals(0L, d.packetsLost)
        return frames
    }

    private fun clip(kind: RtpClip.Kind): RtpClip {
        Assume.assumeTrue("needs ffmpeg and ffprobe", RtpClip.ffmpegAvailable())
        return RtpClip.of(kind, File("build/camera-it/clips"))
    }

    /** Counts the pictures that ffprobe decodes from [frames] written one after the other; also gives its error output. */
    private fun ffprobe(name: String, format: String, frames: List<VideoFrame>): Pair<Int, String> {
        val directory = File("build/camera-it/out").apply { mkdirs() }
        val file = File(directory, name)
        file.outputStream().use { out -> for (frame in frames) out.write(frame.data) }
        val errors = File(directory, "$name.errors")
        val process = ProcessBuilder(
            "ffprobe", "-v", "error", "-count_frames", "-select_streams", "v:0",
            "-show_entries", "stream=nb_read_frames", "-of", "default=noprint_wrappers=1:nokey=1", "-f", format, file.path,
        ).redirectError(errors).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        assertTrue("ffprobe did not finish", process.waitFor(60, TimeUnit.SECONDS))
        return (output.toIntOrNull() ?: -1) to errors.readText().trim()
    }

    @Test
    fun picturesWithOneTimestampAreSeparatedAsTheEncoderMadeThem() {
        for (kind in RtpClip.Kind.values()) {
            val clip = clip(kind)
            val reference = depacketize(kind, clip, clip.rounds(1))
            assertEquals("$kind", clip.frames, reference.size)
            // the clips with slices give what the rules have to tell apart
            val units = reference.map { frame -> AnnexB.split(frame.data) }
            val vcl: (ByteArray) -> Boolean = if (kind.codec == "h264") { n -> H264Nal.type(n) in 1..5 } else { n -> H265Nal.type(n) in 0..31 }
            val delimiter = if (kind.codec == "h264") H264Nal.AUD else H265Nal.AUD
            if (kind.slices) {
                assertTrue("$kind: several slices per picture", units.all { u -> u.count(vcl) == 4 })
                // (ffmpeg puts the encoder's SEI message in front of the first picture's delimiter)
                val delimiterFirst = units.drop(1).all { u -> (if (kind.codec == "h264") H264Nal.type(u[0]) else H265Nal.type(u[0])) == delimiter }
                assertTrue("$kind: a delimiter first", delimiterFirst)
            } else {
                assertTrue("$kind: one slice per picture", units.all { u -> u.count(vcl) == 1 })
            }
            val first = clip.rounds(1)[0].let { (it[4].toLong() and 0xFF shl 24) or (it[5].toLong() and 0xFF shl 16) or (it[6].toLong() and 0xFF shl 8) or (it[7].toLong() and 0xFF) }
            for (markers in listOf(true, false)) {
                // every packet with the timestamp of the first one, with or without marker bits;
                // two plays: the last picture without a marker bit waits for the next one to start
                val packets = clip.rounds(2).map { packet ->
                    packet.copyOf().also {
                        for (i in 0..3) it[7 - i] = (first shr (8 * i)).toByte()
                        if (!markers) it[1] = (it[1].toInt() and 0x7F).toByte()
                    }
                }
                val all = depacketize(kind, clip, packets)
                assertEquals("$kind markers=$markers", 2 * clip.frames - (if (markers) 0 else 1), all.size)
                val frames = all.take(clip.frames)
                for (i in frames.indices) {
                    assertArrayEquals("$kind markers=$markers picture $i", reference[i].data, frames[i].data)
                    assertEquals(reference[i].keyFrame, frames[i].keyFrame)
                }
                assertTrue(all.all { it.presentationTimeUs == 0L })
                val (decoded, errors) = ffprobe("${kind.name.lowercase()}-one-timestamp-$markers", kind.codec, frames)
                assertEquals("$kind markers=$markers: $errors", clip.frames, decoded)
                assertEquals("$kind markers=$markers", "", errors)
            }
        }
    }

    // ------------------------------------------------------------ H.265: resuming at a CRA

    /**
     * Decodes [frames] (H.265, written one after the other) with ffmpeg; asserts that every frame
     * gives a picture and returns ffmpeg's error output.
     */
    private fun decodeH265(name: String, frames: List<VideoFrame>): String {
        val directory = File("build/camera-it/out").apply { mkdirs() }
        val file = File(directory, "$name.h265")
        file.outputStream().use { out -> for (frame in frames) out.write(frame.data) }
        val md5 = File(directory, "$name.md5")
        val process = ProcessBuilder("ffmpeg", "-hide_banner", "-v", "error", "-y", "-f", "hevc", "-i", file.path, "-f", "framemd5", md5.path)
            .redirectErrorStream(true).start()
        val errors = process.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        assertTrue("ffmpeg did not finish", process.waitFor(60, TimeUnit.SECONDS))
        val decoded = md5.readLines().count { it.isNotBlank() && !it.startsWith("#") }
        assertEquals("$name: every delivered picture decodes ($errors)", frames.size, decoded)
        return errors
    }

    /** Where the CRA of the H.265 clip is, and how many leading pictures follow it, in decoding order. */
    private fun craOf(reference: List<VideoFrame>): Pair<Int, Int> {
        val cra = reference.indexOfFirst { it.keyFrame && pictureType(it.data) == H265Nal.CRA }
        assertTrue(cra > 0)
        var leading = 0
        while (reference[cra + 1 + leading].leading) leading++
        assertTrue(leading > 0)
        return cra to leading
    }

    @Test
    fun anH265LossThatSpansAKeyFrameResumesAtTheNextCraAsANewSequence() {
        val clip = clip(RtpClip.Kind.H265)
        val reference = depacketize(RtpClip.Kind.H265, clip, clip.rounds(1))
        val (cra, leading) = craOf(reference)
        // three plays (an IDR starts each); the pictures from 45 of the first to 10 of the second are lost
        val track = VideoTrack.choose(SessionDescription.parse(clip.sdp))
        val frames = ArrayList<VideoFrame>()
        val d = VideoDepacketizer(CameraCodec.H265, track.payloadType, track.clockRate, track.parameterSets, track.donl, emit = { frames.add(it) })
        var timestamp = -1L
        var accessUnit = -1
        for (packet in clip.rounds(3)) {
            val parsed = RtpPacket.parse(packet)!!
            if (parsed.timestamp != timestamp) {
                accessUnit++
                timestamp = parsed.timestamp
            }
            if (accessUnit !in 45..60) d.push(parsed)
        }
        assertTrue(d.packetsLost > 0)
        // the first play up to the loss, the second from its CRA without the leading pictures, the third
        assertEquals(45 + (clip.frames - cra - leading) + clip.frames, frames.size)
        assertEquals(H265Nal.BLA_N_LP, pictureType(frames[45].data))
        assertTrue(frames[45].keyFrame)
        // the CRA of the third play is no resume: it stays one
        assertEquals(H265Nal.CRA, pictureType(frames[45 + clip.frames - cra - leading + cra].data))
        assertEquals("", decodeH265("h265-loss-over-a-key-frame", frames))
    }

    @Test
    fun anH265DropForASlowListenerThatSpansAKeyFrameResumesAtTheNextCraAsANewSequence() {
        val clip = clip(RtpClip.Kind.H265)
        val reference = depacketize(RtpClip.Kind.H265, clip, clip.rounds(1))
        val (cra, leading) = craOf(reference)
        val all = depacketize(RtpClip.Kind.H265, clip, clip.rounds(3))
        assertEquals(3 * clip.frames, all.size)
        // the listener holds picture 35 of the first play until the CRA of the second has come
        val delivered = java.util.concurrent.CopyOnWriteArrayList<VideoFrame>()
        val holding = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val delivery = FrameDelivery(
            object : CameraListener {
                override fun onFrame(frame: CameraFrame) {
                    delivered.add(frame as VideoFrame)
                    if (delivered.size == 36) {
                        holding.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                }
            },
            maxFrames = 30, maxBytes = 1L shl 30, maxStates = 16,
        )
        delivery.start()
        fun drained() {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (delivery.waiting() > 0 && System.nanoTime() < deadline) Thread.sleep(1)
            assertEquals(0, delivery.waiting())
        }
        for (i in 0..35) {
            delivery.video(all[i])
            if (i < 35) drained()
        }
        assertTrue(holding.await(10, TimeUnit.SECONDS))
        // 36 to 65 wait (the IDR of the second play, 50, among them); 66 overflows: all are dropped,
        // and video resumes with the next key frame, the CRA of the second play
        for (i in 36..clip.frames + cra) delivery.video(all[i])
        assertEquals(1, delivery.waiting())
        release.countDown()
        drained()
        for (i in clip.frames + cra + 1 until all.size) {
            delivery.video(all[i])
            drained()
        }
        delivery.finish()
        assertTrue(delivery.awaitEnd(5_000))
        assertEquals(36 + (clip.frames - cra - leading) + clip.frames, delivered.size)
        assertEquals(H265Nal.BLA_N_LP, pictureType(delivered[36].data))
        // the frame itself is not changed: the delivery hands on a copy
        assertEquals(H265Nal.CRA, pictureType(all[clip.frames + cra].data))
        assertEquals("", decodeH265("h265-drop-over-a-key-frame", delivered))
    }

    @Test
    fun randomPacketsNeverBreakTheDepacketizer() {
        val r = Random(3)
        for (codec in listOf(CameraCodec.H264, CameraCodec.H265)) for (donl in listOf(false, true)) {
            val frames = ArrayList<VideoFrame>()
            val d = if (codec == CameraCodec.H264) h264(frames = frames) else h265(donl = donl, frames = frames)
            var sequence = 0
            var timestamp = 0L
            repeat(20_000) {
                val payload = ByteArray(r.nextInt(40)).also { r.nextBytes(it) }
                // mostly the packet types that matter
                if (payload.isNotEmpty()) {
                    if (codec == CameraCodec.H264) payload[0] = listOf(24, 28, 5, 1, 7, 8, 25, 29, 0, 31)[r.nextInt(10)].toByte()
                    else payload[0] = (listOf(48, 49, 19, 1, 32, 33, 34, 50, 63)[r.nextInt(9)] shl 1).toByte()
                }
                if (r.nextInt(10) == 0) timestamp += 3600
                sequence = (sequence + if (r.nextInt(20) == 0) r.nextInt(5) - 2 else 1) and 0xFFFF
                d.push(RtpPacket.parse(Rtp.packet(sequence, timestamp, payload, marker = r.nextInt(8) == 0))!!)
            }
            for (frame in frames) {
                val units = AnnexB.split(frame.data)
                assertTrue(units.isNotEmpty())
            }
        }
    }
}
