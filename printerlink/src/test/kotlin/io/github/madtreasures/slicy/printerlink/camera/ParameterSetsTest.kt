package io.github.madtreasures.slicy.printerlink.camera

import java.util.Base64
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sequence parameter sets made with ffmpeg (libx264 / libx265, sizes and formats as named) and
 * checked with ffprobe; the clip sets are the ones of the test clips' session descriptions.
 */
class ParameterSetsTest {
    private fun b64(text: String) = Base64.getDecoder().decode(text)

    private val h264Samples = mapOf(
        "Z2QAFazZQeCP6wEQAAADABAAAAMDIPFi2WA=" to (480 to 270), // high, the clip
        "Z0LAH9kAUAW7/wAJABAQAAADABAAAAMDIPGDJIA=" to (1280 to 720), // baseline
        "Z2QAKKzZQHgCJ+X/wAJABAQAAAMABAAAAwDIPGDGWA==" to (1920 to 1080), // high, cropped from 1088
        "Z3oAHrzZQKAv+J/8ACQAQEAAAAMAQAAADIPFi2WA" to (640 to 360), // high 4:2:2
        "Z/QADZGbKCoQ88//gAyAEIgAAAMACAAAAwGQeKFMsA==" to (330 to 250), // high 4:4:4
        "Z2QAKKzZQHgET9/+ABIAICAAAAMAIAAABkPixbLA" to (1920 to 1080), // interlaced (field pictures)
        "Z2QADPNlDRXiYv/wADAARsgAAAMACAAAAwGQeKFMsA==" to (200 to 150), // monochrome
    )

    private val h265Samples = mapOf(
        "QgEBAWAAAAMAkAAAAwAAAwA8oAsIDJ9ZZWaSTK8BaAgAAAMACAAAAwDIQA==" to (352 to 198), // main, the clip
        "QgEBAWAAAAMAkAAAAwAAAwB4oAPAgBDlllZpJMr/8ACQAQaAgAAAAwCAAAAMhA==" to (1920 to 1080),
        "QgEBAWAAAAMAkAAAAwAAAwB4oAKsgDAdeWVmkkyv/wGAAqtoCAAAAwAIAAADAMhA" to (1366 to 768),
        "QgEBBAgAAAMAnQgAAAMAAD+wBQIBcfPllZpJMr/8AtQFAaAgAAADACAAAAMDIQ==" to (640 to 362), // 4:2:2
        "QgEBBAgAAAMAnggAAAMAADyQAVEAgOefLKzSSZX/4AMgBC0BAAADAAEAAAMAGQg=" to (330 to 250), // 4:4:4
    )

    @Test
    fun h264PictureSizes() {
        for ((sps, size) in h264Samples) assertEquals(sps, size, ParameterSets.h264Size(b64(sps)))
    }

    @Test
    fun h265PictureSizes() {
        for ((sps, size) in h265Samples) assertEquals(sps, size, ParameterSets.h265Size(b64(sps)))
    }

    @Test
    fun cutOffOrBrokenSetsGiveNoSizeAndNoException() {
        assertNull(ParameterSets.h264Size(ByteArray(0)))
        assertNull(ParameterSets.h264Size(byteArrayOf(0x67)))
        assertNull(ParameterSets.h265Size(byteArrayOf(0x42, 0x01)))
        for (sps in h264Samples.keys.map(::b64)) {
            // cut before the picture size has been read completely
            assertNull(ParameterSets.h264Size(sps.copyOf(5)))
            for (n in 0..sps.size) ParameterSets.h264Size(sps.copyOf(n))
        }
        for (sps in h265Samples.keys.map(::b64)) {
            assertNull(ParameterSets.h265Size(sps.copyOf(14)))
            for (n in 0..sps.size) ParameterSets.h265Size(sps.copyOf(n))
        }
        // all ones: endless Exp-Golomb prefixes are no problem, all zeros neither
        assertNull(ParameterSets.h264Size(byteArrayOf(0x67) + ByteArray(40) { 0 }))
        ParameterSets.h264Size(byteArrayOf(0x67) + ByteArray(40) { -1 })
        assertNull(ParameterSets.h265Size(byteArrayOf(0x42, 0x01) + ByteArray(40) { 0 }))
        ParameterSets.h265Size(byteArrayOf(0x42, 0x01) + ByteArray(40) { -1 })
    }

    @Test
    fun randomSetsNeverBreakTheReader() {
        val r = Random(5)
        repeat(20_000) {
            val data = ByteArray(r.nextInt(60)).also { r.nextBytes(it) }
            for (size in listOf(ParameterSets.h264Size(data), ParameterSets.h265Size(data))) {
                if (size != null) assertTrue(size.first in 1..16384 && size.second in 1..16384)
            }
            ParameterSets.key(CameraCodec.H264, data)
            ParameterSets.key(CameraCodec.H265, data)
        }
    }

    @Test
    fun parameterSetKeys() {
        assertEquals(7 to 0, ParameterSets.key(CameraCodec.H264, b64("Z2QAFazZQeCP6wEQAAADABAAAAMDIPFi2WA=")))
        assertEquals(8 to 0, ParameterSets.key(CameraCodec.H264, b64("aO+DvLA=")))
        // pic_parameter_set_id 1 (ue "010"), seq_parameter_set_id 0 ("1"), stop bit
        assertEquals(8 to 1, ParameterSets.key(CameraCodec.H264, byteArrayOf(0x68, 0x58)))
        assertEquals(32 to 0, ParameterSets.key(CameraCodec.H265, b64("QAEMAf//AWAAAAMAkAAAAwAAAwA8lZgJ")))
        assertEquals(33 to 0, ParameterSets.key(CameraCodec.H265, b64("QgEBAWAAAAMAkAAAAwAAAwA8oAsIDJ9ZZWaSTK8BaAgAAAMACAAAAwDIQA==")))
        assertEquals(34 to 0, ParameterSets.key(CameraCodec.H265, b64("RAHBcrRiQA==")))
        // a set whose id cannot be read still is one
        assertEquals(7 to -1, ParameterSets.key(CameraCodec.H264, byteArrayOf(0x67)))
        assertNull(ParameterSets.key(CameraCodec.H264, byteArrayOf(0x65, 1, 2)))
        assertNull(ParameterSets.key(CameraCodec.H265, byteArrayOf(0x26, 1, 2)))
        assertNull(ParameterSets.key(CameraCodec.JPEG, byteArrayOf(0x67, 1, 2)))
        assertNull(ParameterSets.key(CameraCodec.H264, ByteArray(0)))
        assertNull(ParameterSets.key(CameraCodec.H264, byteArrayOf(0x67) + ByteArray(16384)))
    }

    @Test
    fun expGolombCodes() {
        // 1 | 010 | 011 | 00100 | 00101 | 0001000 -> ue 0, 1, 2, 3, 4, 7
        val r = BitReader(bits("1" + "010" + "011" + "00100" + "00101" + "0001000"))
        assertEquals(listOf(0, 1, 2, 3, 4, 7), List(6) { r.ue() })
        val s = BitReader(bits("1" + "010" + "011" + "00100" + "00101"))
        assertEquals(listOf(0, 1, -1, 2, -2), List(5) { s.se() })
        val t = BitReader(bits("10100001"))
        assertEquals(5, t.bits(3))
        assertEquals(1, t.bits(5))
        try {
            t.bit()
            throw AssertionError("read past the end")
        } catch (expected: BitReader.EndOfData) {
        }
        // 32 zeros: longer than any value this reader accepts
        try {
            BitReader(ByteArray(5)).ue()
            throw AssertionError("accepted")
        } catch (expected: BitReader.EndOfData) {
        }
    }

    private fun bits(text: String): ByteArray {
        val padded = text.padEnd((text.length + 7) / 8 * 8, '0')
        return ByteArray(padded.length / 8) { padded.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
    }

    @Test
    fun emulationPreventionBytesAreRemoved() {
        assertArrayEquals(byteArrayOf(0, 0, 1), BitReader.rbsp(byteArrayOf(0x67, 0, 0, 3, 1), 1))
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), BitReader.rbsp(byteArrayOf(0x67, 0, 0, 3, 0, 0, 3), 1))
        assertArrayEquals(byteArrayOf(0, 3, 0, 0, 3), BitReader.rbsp(byteArrayOf(0x42, 1, 0, 3, 0, 0, 3, 3), 2))
    }

    @Test
    fun annexBJoinAndSplit() {
        val nals = listOf(byteArrayOf(0x67, 1, 2), byteArrayOf(0x68, 5), byteArrayOf(0x65, 9, 9, 9))
        val stream = AnnexB.join(nals)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 0, 0, 0, 1, 0x68, 5, 0, 0, 0, 1, 0x65, 9, 9, 9), stream)
        assertEquals(nals.map { it.toList() }, AnnexB.split(stream).map { it.toList() })
        // three-byte start codes as encoders write them inside a frame
        val mixed = byteArrayOf(0, 0, 0, 1, 0x67, 1, 0, 0, 1, 0x68, 2)
        assertEquals(listOf(listOf<Byte>(0x67, 1), listOf<Byte>(0x68, 2)), AnnexB.split(mixed).map { it.toList() })
        assertTrue(AnnexB.split(ByteArray(0)).isEmpty())
    }

    @Test
    fun videoFormatCodecSpecificData() {
        val sps = b64("Z2QAFazZQeCP6wEQAAADABAAAAMDIPFi2WA=")
        val pps = b64("aO+DvLA=")
        val h264 = VideoFormat(CameraCodec.H264, 480, 270, listOf(sps, pps))
        val csd = h264.codecSpecificData()
        assertEquals(2, csd.size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + sps, csd[0])
        assertArrayEquals(byteArrayOf(0, 0, 0, 1) + pps, csd[1])

        val vps = b64("QAEMAf//AWAAAAMAkAAAAwAAAwA8lZgJ")
        val sps5 = b64("QgEBAWAAAAMAkAAAAwAAAwA8oAsIDJ9ZZWaSTK8BaAgAAAMACAAAAwDIQA==")
        val pps5 = b64("RAHBcrRiQA==")
        val h265 = VideoFormat(CameraCodec.H265, 352, 198, listOf(vps, sps5, pps5))
        assertEquals(1, h265.codecSpecificData().size)
        assertArrayEquals(AnnexB.join(listOf(vps, sps5, pps5)), h265.codecSpecificData()[0])
        assertTrue(VideoFormat(CameraCodec.JPEG, 0, 0, emptyList()).codecSpecificData().isEmpty())
    }

    @Test
    fun videoFormatKeepsItsOwnCopies() {
        val sps = b64("Z2QAFazZQeCP6wEQAAADABAAAAMDIPFi2WA=")
        val pps = b64("aO+DvLA=")
        val format = VideoFormat(CameraCodec.H264, 480, 270, listOf(sps, pps))
        val same = VideoFormat(CameraCodec.H264, 480, 270, listOf(sps.copyOf(), pps.copyOf()))
        assertEquals(format, same)
        assertEquals(format.hashCode(), same.hashCode())
        sps[3] = 0x55
        format.parameterSets[1][0] = 0
        assertEquals(format, same)
        assertNotEquals(format, VideoFormat(CameraCodec.H264, 480, 270, listOf(sps, pps)))
        assertFalse(format.toString().contains("Z2Q"))
        assertEquals("VideoFormat(H264, 480x270, 2 parameter sets)", format.toString())
    }
}
