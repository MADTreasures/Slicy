package io.github.madtreasures.slicy.printerlink.camera

import java.io.ByteArrayOutputStream

/** Annex-B byte stream format (H.264 / H.265 Annex B): every NAL unit after 00 00 00 01. */
internal object AnnexB {
    private val START_CODE = byteArrayOf(0, 0, 0, 1)

    fun join(nals: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream(nals.sumOf { it.size + 4 })
        for (nal in nals) {
            out.write(START_CODE)
            out.write(nal)
        }
        return out.toByteArray()
    }

    /** Splits a byte stream at its start codes (3 or 4 bytes). Used by the tests to read output back. */
    fun split(stream: ByteArray): List<ByteArray> {
        val starts = ArrayList<Pair<Int, Int>>() // index of the start code, index of the NAL unit
        var i = 0
        while (i + 2 < stream.size) {
            if (stream[i].toInt() == 0 && stream[i + 1].toInt() == 0 && stream[i + 2].toInt() == 1) {
                val codeStart = if (i > 0 && stream[i - 1].toInt() == 0) i - 1 else i
                starts.add(codeStart to i + 3)
                i += 3
            } else {
                i++
            }
        }
        return starts.mapIndexed { n, (_, nalStart) ->
            val end = if (n + 1 < starts.size) starts[n + 1].first else stream.size
            stream.copyOfRange(nalStart, end)
        }
    }
}

/** NAL unit types of H.264 (ITU-T H.264 table 7-1). */
internal object H264Nal {
    /** Picture data (video coding layer): slices and slice data partitions. */
    val VCL = 1..5
    const val IDR = 5
    const val SEI = 6
    const val SPS = 7
    const val PPS = 8
    const val AUD = 9

    fun type(nal: ByteArray): Int = if (nal.isEmpty()) -1 else nal[0].toInt() and 0x1F
}

/** NAL unit types of H.265 (ITU-T H.265 table 7-1). */
internal object H265Nal {
    /** BLA, IDR and CRA pictures: 16 to 23 (intra random access points). */
    val IRAP = 16..23

    /** RADL (6, 7) and RASL (8, 9): pictures that follow a random access point but are shown before it. */
    val LEADING = 6..9

    /** Picture data (video coding layer). */
    val VCL = 0..31

    /** Broken link access picture without leading pictures. */
    const val BLA_N_LP = 18

    /** Clean random access picture. */
    const val CRA = 21
    const val VPS = 32
    const val SPS = 33
    const val PPS = 34
    const val AUD = 35
    const val PREFIX_SEI = 39

    fun type(nal: ByteArray): Int = if (nal.isEmpty()) -1 else (nal[0].toInt() shr 1) and 0x3F

    /** nuh_layer_id: 0 for the base layer (the only one of a single-layer stream). */
    fun layer(nal: ByteArray): Int = if (nal.size < 2) -1 else ((nal[0].toInt() and 1) shl 5) or ((nal[1].toInt() and 0xFF) shr 3)

    /** Changes the nal_unit_type in the header of [nal] (the forbidden bit and the layer stay). */
    fun setType(nal: ByteArray, type: Int) {
        nal[0] = ((nal[0].toInt() and 0x81) or (type shl 1)).toByte()
    }

    /**
     * An access unit in Annex-B format whose CRA NAL units are BLA_N_LP ones (a copy), or the
     * same array if it has none: where decoding resumes at a CRA picture after pictures were
     * dropped, the decoder then starts a new coded video sequence. The slice segment header of
     * both types is the same (H.265 7.3.6.1: neither is an IDR).
     */
    fun craAsBla(accessUnit: ByteArray): ByteArray {
        var copy: ByteArray? = null
        var i = 0
        while (i + 3 < accessUnit.size) {
            if (accessUnit[i].toInt() == 0 && accessUnit[i + 1].toInt() == 0 && accessUnit[i + 2].toInt() == 1) {
                // start codes cannot occur inside a NAL unit (emulation prevention)
                if ((accessUnit[i + 3].toInt() shr 1) and 0x3F == CRA) {
                    val target = copy ?: accessUnit.copyOf().also { copy = it }
                    target[i + 3] = ((target[i + 3].toInt() and 0x81) or (BLA_N_LP shl 1)).toByte()
                }
                i += 3
            } else {
                i++
            }
        }
        return copy ?: accessUnit
    }
}

/** Reads bits of a NAL unit payload whose emulation prevention bytes were removed. */
internal class BitReader(private val data: ByteArray) {
    private var position = 0 // in bits

    class EndOfData : RuntimeException("end of data")

    fun bit(): Int {
        if (position >= data.size * 8) throw EndOfData()
        val value = (data[position shr 3].toInt() shr (7 - (position and 7))) and 1
        position++
        return value
    }

    fun bits(count: Int): Int {
        require(count in 0..31)
        var value = 0
        repeat(count) { value = (value shl 1) or bit() }
        return value
    }

    fun skip(count: Int) {
        if (count < 0 || position + count.toLong() > data.size * 8L) throw EndOfData()
        position += count
    }

    fun flag(): Boolean = bit() == 1

    /** ue(v), Exp-Golomb code (H.264 9.1); values above 2^31 - 2 are refused. */
    fun ue(): Int {
        var zeros = 0
        while (bit() == 0) {
            if (++zeros > 31) throw EndOfData()
        }
        if (zeros == 0) return 0
        val rest = bits(zeros).toLong()
        val value = (1L shl zeros) - 1 + rest
        if (value > Int.MAX_VALUE - 1) throw EndOfData()
        return value.toInt()
    }

    /** se(v) (H.264 9.1.1). */
    fun se(): Int {
        val k = ue().toLong()
        return (if (k and 1L == 1L) (k + 1) / 2 else -(k / 2)).toInt()
    }

    companion object {
        /** The payload of a NAL unit after [headerBytes], with the emulation prevention bytes 00 00 03 removed. */
        fun rbsp(nal: ByteArray, headerBytes: Int): ByteArray {
            val out = ByteArrayOutputStream(nal.size)
            var zeros = 0
            for (i in headerBytes until nal.size) {
                val b = nal[i].toInt() and 0xFF
                if (zeros >= 2 && b == 3) {
                    zeros = 0
                    continue
                }
                out.write(b)
                zeros = if (b == 0) zeros + 1 else 0
            }
            return out.toByteArray()
        }
    }
}

/** Picture size and identity of parameter sets, read from the sets themselves. */
internal object ParameterSets {
    private const val MAX_SIZE = 16384

    /** Width and height in pixels after cropping, or null if the SPS cannot be read. */
    fun h264Size(sps: ByteArray): Pair<Int, Int>? = try {
        val r = BitReader(BitReader.rbsp(sps, 1))
        val profile = r.bits(8)
        r.skip(16) // constraint flags, level
        r.ue() // seq_parameter_set_id
        var chromaFormat = 1
        var separateColourPlanes = false
        if (profile in HIGH_PROFILES) {
            chromaFormat = r.ue()
            if (chromaFormat > 3) throw BitReader.EndOfData()
            if (chromaFormat == 3) separateColourPlanes = r.flag()
            r.ue() // bit_depth_luma_minus8
            r.ue() // bit_depth_chroma_minus8
            r.skip(1) // qpprime_y_zero_transform_bypass_flag
            if (r.flag()) { // seq_scaling_matrix_present_flag
                val lists = if (chromaFormat != 3) 8 else 12
                for (i in 0 until lists) {
                    if (r.flag()) skipScalingList(r, if (i < 6) 16 else 64)
                }
            }
        }
        r.ue() // log2_max_frame_num_minus4
        when (r.ue()) { // pic_order_cnt_type
            0 -> r.ue()
            1 -> {
                r.skip(1)
                r.se()
                r.se()
                val cycle = r.ue()
                if (cycle > 255) throw BitReader.EndOfData()
                repeat(cycle) { r.se() }
            }
            2 -> {}
            else -> throw BitReader.EndOfData()
        }
        r.ue() // max_num_ref_frames
        r.skip(1) // gaps_in_frame_num_value_allowed_flag
        val widthMbs = r.ue() + 1L
        val heightMapUnits = r.ue() + 1L
        val frameMbsOnly = r.flag()
        if (!frameMbsOnly) r.skip(1) // mb_adaptive_frame_field_flag
        r.skip(1) // direct_8x8_inference_flag
        var width = widthMbs * 16
        var height = (if (frameMbsOnly) 1 else 2) * heightMapUnits * 16
        if (r.flag()) { // frame_cropping_flag
            val left = r.ue().toLong()
            val right = r.ue().toLong()
            val top = r.ue().toLong()
            val bottom = r.ue().toLong()
            // H.264 7.4.2.1.1, equations 7-19 to 7-22
            val (subWidth, subHeight) = if (chromaFormat == 0 || separateColourPlanes) 1 to 1 else chromaSubsampling(chromaFormat)
            val cropUnitX = subWidth.toLong()
            val cropUnitY = subHeight.toLong() * (if (frameMbsOnly) 1 else 2)
            width -= cropUnitX * (left + right)
            height -= cropUnitY * (top + bottom)
        }
        sane(width, height)
    } catch (e: BitReader.EndOfData) {
        null
    }

    /** Width and height in pixels after the conformance window, or null if the SPS cannot be read. */
    fun h265Size(sps: ByteArray): Pair<Int, Int>? = try {
        val r = BitReader(BitReader.rbsp(sps, 2))
        r.skip(4) // sps_video_parameter_set_id
        val maxSubLayersMinus1 = r.bits(3)
        r.skip(1) // sps_temporal_id_nesting_flag
        skipProfileTierLevel(r, maxSubLayersMinus1)
        r.ue() // sps_seq_parameter_set_id
        val chromaFormat = r.ue()
        if (chromaFormat > 3) throw BitReader.EndOfData()
        var separateColourPlanes = false
        if (chromaFormat == 3) separateColourPlanes = r.flag()
        var width = r.ue().toLong()
        var height = r.ue().toLong()
        if (r.flag()) { // conformance_window_flag
            val left = r.ue().toLong()
            val right = r.ue().toLong()
            val top = r.ue().toLong()
            val bottom = r.ue().toLong()
            // H.265 7.4.3.2.1: offsets count in chroma samples
            val (subWidth, subHeight) = if (separateColourPlanes || chromaFormat == 0) 1 to 1 else chromaSubsampling(chromaFormat)
            width -= subWidth * (left + right)
            height -= subHeight * (top + bottom)
        }
        sane(width, height)
    } catch (e: BitReader.EndOfData) {
        null
    }

    /**
     * Which parameter set a NAL unit is, as (type, id), or null if it is none. Sets with the same
     * key replace each other.
     */
    fun key(codec: CameraCodec, nal: ByteArray): Pair<Int, Int>? {
        if (nal.size > MAX_SIZE) return null
        return when (codec) {
            CameraCodec.H264 -> when (val type = H264Nal.type(nal)) {
                H264Nal.SPS -> type to readId { BitReader(BitReader.rbsp(nal, 1)).run { skip(24); ue() } }
                H264Nal.PPS -> type to readId { BitReader(BitReader.rbsp(nal, 1)).ue() }
                else -> null
            }
            CameraCodec.H265 -> when (val type = H265Nal.type(nal)) {
                H265Nal.VPS -> type to readId { BitReader(BitReader.rbsp(nal, 2)).bits(4) }
                H265Nal.SPS -> type to readId {
                    BitReader(BitReader.rbsp(nal, 2)).run {
                        skip(4)
                        val layers = bits(3)
                        skip(1)
                        skipProfileTierLevel(this, layers)
                        ue()
                    }
                }
                H265Nal.PPS -> type to readId { BitReader(BitReader.rbsp(nal, 2)).ue() }
                else -> null
            }
            CameraCodec.JPEG -> null
        }
    }

    private inline fun readId(read: () -> Int): Int = try {
        read()
    } catch (e: BitReader.EndOfData) {
        -1
    }

    private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

    private fun chromaSubsampling(chromaFormat: Int): Pair<Int, Int> = when (chromaFormat) {
        1 -> 2 to 2
        2 -> 2 to 1
        else -> 1 to 1
    }

    private fun skipScalingList(r: BitReader, size: Int) {
        var last = 8
        var next = 8
        for (j in 0 until size) {
            if (next != 0) {
                val delta = r.se()
                next = (last + delta + 256) % 256
            }
            last = if (next == 0) last else next
        }
    }

    /** profile_tier_level(1, maxSubLayersMinus1) of H.265 7.3.3. */
    private fun skipProfileTierLevel(r: BitReader, maxSubLayersMinus1: Int) {
        r.skip(88) // general profile space, tier, profile, compatibility flags, constraint flags
        r.skip(8) // general_level_idc
        val profilePresent = BooleanArray(maxSubLayersMinus1)
        val levelPresent = BooleanArray(maxSubLayersMinus1)
        for (i in 0 until maxSubLayersMinus1) {
            profilePresent[i] = r.flag()
            levelPresent[i] = r.flag()
        }
        if (maxSubLayersMinus1 > 0) {
            for (i in maxSubLayersMinus1 until 8) r.skip(2)
        }
        for (i in 0 until maxSubLayersMinus1) {
            if (profilePresent[i]) r.skip(88)
            if (levelPresent[i]) r.skip(8)
        }
    }

    private fun sane(width: Long, height: Long): Pair<Int, Int>? =
        if (width in 1..16384 && height in 1..16384) width.toInt() to height.toInt() else null
}
