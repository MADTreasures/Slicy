package io.github.madtreasures.slicy.printerlink.camera

import java.io.ByteArrayOutputStream

/**
 * Turns the RTP packets of one H.264 (RFC 6184) or H.265 (RFC 7798) stream into access units.
 *
 * Packets: H.264 single NAL unit, STAP-A and FU-A (packetization modes 0 and 1); H.265 single
 * NAL unit, aggregation packet (AP) and fragmentation unit (FU), with the DONL/DOND fields
 * skipped when the session description announces them. The interleaved modes (H.264 STAP-B,
 * MTAP, FU-B; H.265 decoding order reordering) are not supported: those packets damage the
 * access unit they belong to.
 *
 * An access unit ends with the marker bit, when the timestamp changes, or where the NAL units
 * show that the next picture starts (some firmware stamps every picture with the same
 * timestamp, bambuddy camera_profiles.py; without a marker bit nothing else would end it): after
 * a NAL unit with picture data (VCL), the first of these starts a new access unit, as H.264
 * 7.4.1.2.3 and H.265 7.4.2.4.4 define it, simplified to what one picture per access unit needs:
 * - an access unit delimiter;
 * - H.264: a sequence or picture parameter set, an SEI message, or a NAL unit of type 14 to 18;
 *   H.265: a video, sequence or picture parameter set, a prefix SEI message, or a NAL unit of
 *   type 41 to 44 or 48 to 55 (H.265: only those of the base layer, nuh_layer_id 0);
 * - H.264: a slice with first_mb_in_slice 0 (NAL unit type 1, 2 or 5); H.265: a slice segment
 *   with first_slice_segment_in_pic_flag set.
 * Such a picture is handed on when the next one starts. NAL units without picture data that
 * end up alone (a marker bit or a new timestamp right after them) are put in front of the next
 * picture, where they belong.
 *
 * Lost packets (a gap in the sequence numbers) damage the access unit they belong to: it is
 * dropped, and so is everything up to the next complete key frame. Over RTSP's interleaved TCP
 * transport packets cannot arrive out of order, so a packet up to [MAX_MISORDER] numbers behind
 * is a late or repeated one and ignored (the gap it left was counted as loss); a jump further
 * back, or more than [MAX_DROPOUT] ahead (the limits of RFC 3550 A.1), means that the sender
 * started its numbering over: that is taken like a new source.
 *
 * Decoding starts, and after a loss resumes, at a key frame. For H.265 the leading pictures of
 * that key frame (RASL, RADL: shown before it, and RASL refer to pictures before it) are
 * dropped. Where decoding resumes at an H.265 CRA picture on a connection that delivered
 * pictures before (after a loss, a new numbering or a new source), its NAL unit type is
 * rewritten to BLA_N_LP: the decoder then starts a new coded video sequence there instead of
 * counting its picture order on from pictures before the gap (which gives colliding picture
 * order counts). Its leading pictures are dropped anyway, as BLA_N_LP says.
 *
 * Presentation times count from the first key frame handed on (0); they start at 0 again with
 * a new source. A stream whose timestamps do not advance gives 0 for every picture.
 */
internal class VideoDepacketizer(
    private val codec: CameraCodec,
    private val payloadType: Int,
    private val clockRate: Int,
    initialParameterSets: List<ByteArray>,
    /** H.265 only: the stream carries DONL/DOND fields (sprop-max-don-diff > 0). */
    private val donl: Boolean,
    private val emit: (VideoFrame) -> Unit,
    private val clock: () -> Long = System::nanoTime,
) {
    var packetsLost = 0L
        private set
    var packetsLate = 0L
        private set
    var packetsIgnored = 0L
        private set

    /** Packets with the payload type of the track. */
    var packetsAccepted = 0L
        private set

    /** Packets with another payload type (also counted in [packetsIgnored]). */
    var packetsOtherPayloadType = 0L
        private set

    /** Jumps in the sequence numbers that are no loss: the sender started over. */
    var discontinuities = 0L
        private set
    var framesDropped = 0L
        private set
    var framesEmitted = 0L
        private set

    /** Complete (undamaged) access units, handed on or not. */
    var framesComplete = 0L
        private set

    /** True once a complete access unit with a key picture came, handed on or not. */
    var keyFrameSeen = false
        private set

    /** The format of the frames, as soon as the parameter sets are known. */
    var format: VideoFormat? = null
        private set

    private val sets = LinkedHashMap<Pair<Int, Int>, ByteArray>()
    private var lastSps: ByteArray? = null
    private var formatDirty = true

    private var ssrc = -1L
    private var expectedSequence = -1

    private val nals = ArrayList<ByteArray>()
    private var auBytes = 0
    private var auOpen = false
    private var auTimestamp = 0L
    private var auDamaged = false

    /** The open access unit holds picture data (a VCL NAL unit). */
    private var auHasVcl = false
    private var waitForKey = true

    /** NAL units of an access unit that ended without picture data: they go in front of the next one. */
    private val carried = ArrayList<ByteArray>()
    private var carriedBytes = 0

    /** Packets were lost right before the packet being taken, and none of its NAL units is placed yet. */
    private var lossInPacket = false

    /** Packets were lost right before the start of the open fragmented NAL unit. */
    private var fragmentAfterLoss = false

    /** H.265: decoding started at the last key frame; its leading pictures are dropped. */
    private var skipLeading = false

    private var fragment: ByteArrayOutputStream? = null

    private var lastRtpTimestamp = -1L
    private var extendedTimestamp = 0L
    private var auExtendedTimestamp = 0L

    /** The extended timestamp of the first key frame handed on (presentation time 0), if any yet. */
    private var baseTimestamp = 0L
    private var baseSet = false

    init {
        require(codec == CameraCodec.H264 || codec == CameraCodec.H265)
        require(clockRate > 0)
        for (set in initialParameterSets) learn(set)
        currentFormat()
    }

    fun push(packet: RtpPacket) {
        if (packet.payloadType != payloadType) {
            packetsIgnored++
            packetsOtherPayloadType++
            return
        }
        packetsAccepted++
        if (ssrc < 0) {
            ssrc = packet.ssrc
        } else if (packet.ssrc != ssrc) {
            // Another source: what came before cannot be continued.
            startOver()
            ssrc = packet.ssrc
        }
        var lossBefore = false
        if (expectedSequence >= 0) {
            val gap = ((packet.sequence - expectedSequence) shl 16) shr 16 // signed 16-bit difference
            when {
                gap < 0 && gap >= -MAX_MISORDER -> {
                    packetsLate++
                    return
                }
                gap < 0 || gap > MAX_DROPOUT -> {
                    discontinuities++
                    startOver()
                }
                gap > 0 -> {
                    packetsLost += gap
                    lossBefore = true
                }
            }
        }
        expectedSequence = (packet.sequence + 1) and 0xFFFF

        if (lossBefore) {
            fragment = null
            waitForKey = true
        }
        if (auOpen && packet.timestamp != auTimestamp) {
            if (lossBefore) auDamaged = true
            finishAccessUnit()
        }
        if (!auOpen) openAccessUnit(packet.timestamp)
        if (lossBefore) auDamaged = true

        lossInPacket = lossBefore
        when (codec) {
            CameraCodec.H264 -> takeH264(packet.data, packet.payloadOffset, packet.payloadLength)
            else -> takeH265(packet.data, packet.payloadOffset, packet.payloadLength)
        }
        lossInPacket = false
        if (packet.marker) finishAccessUnit()
    }

    private fun openAccessUnit(timestamp: Long) {
        auOpen = true
        auTimestamp = timestamp
        auDamaged = false
        auHasVcl = false
        if (lastRtpTimestamp < 0) {
            extendedTimestamp = timestamp
        } else {
            extendedTimestamp += (timestamp - lastRtpTimestamp).toInt().toLong() // signed 32-bit difference
        }
        lastRtpTimestamp = timestamp
        auExtendedTimestamp = extendedTimestamp
    }

    /** A new source, or the numbering started over: nothing before can be continued. */
    private fun startOver() {
        dropOpenAccessUnit()
        expectedSequence = -1
        lastRtpTimestamp = -1
        baseSet = false
        waitForKey = true
        skipLeading = false
    }

    private fun dropOpenAccessUnit() {
        if (auOpen) framesDropped++
        nals.clear()
        auBytes = 0
        auOpen = false
        auHasVcl = false
        fragment = null
        carried.clear()
        carriedBytes = 0
    }

    private fun damage() {
        auDamaged = true
    }

    /** @param afterLoss packets were lost right before this NAL unit */
    private fun addNal(nal: ByteArray, afterLoss: Boolean = false) {
        if (nal.isEmpty()) return
        if (auHasVcl && startsAccessUnit(nal)) {
            // the next picture starts here, without a marker bit or a new timestamp before it
            finishAccessUnit()
            openAccessUnit(auTimestamp)
            // what was lost may have been the start of this access unit
            if (afterLoss) auDamaged = true
        }
        if (auBytes.toLong() + nal.size > MAX_ACCESS_UNIT_BYTES || nals.size >= MAX_NALS) {
            damage()
            return
        }
        nals.add(nal)
        auBytes += nal.size
        if (isVcl(nal)) auHasVcl = true
    }

    /** The first NAL unit of a packet takes the loss before the packet along; later ones do not. */
    private fun addNalOfPacket(nal: ByteArray) {
        val afterLoss = lossInPacket
        lossInPacket = false
        addNal(nal, afterLoss)
    }

    /** A single NAL unit or aggregation packet ends any fragmented NAL unit that is still open. */
    private fun endOpenFragment() {
        if (fragment != null) {
            fragment = null
            damage()
        }
    }

    private fun takeH264(p: ByteArray, off: Int, len: Int) {
        if (len < 1) return damage()
        when (val type = p[off].toInt() and 0x1F) {
            in 1..23 -> {
                endOpenFragment()
                addNalOfPacket(p.copyOfRange(off, off + len))
            }
            24 -> { // STAP-A
                endOpenFragment()
                aggregated(p, off + 1, off + len, donl = false)
            }
            28 -> { // FU-A
                if (len < 2) return damage()
                val indicator = p[off].toInt() and 0xFF
                val header = p[off + 1].toInt() and 0xFF
                fragmented(start = header and 0x80 != 0, end = header and 0x40 != 0, nalHeader = byteArrayOf(((indicator and 0xE0) or (header and 0x1F)).toByte()), p, off + 2, off + len)
            }
            25, 26, 27, 29 -> damage() // STAP-B, MTAP16, MTAP24, FU-B: interleaved mode only
            else -> {
                if (type == 0 || type >= 30) packetsIgnored++
            }
        }
    }

    private fun takeH265(p: ByteArray, off: Int, len: Int) {
        if (len < 2) return damage()
        when ((p[off].toInt() shr 1) and 0x3F) {
            in 0..47 -> {
                endOpenFragment()
                if (donl) {
                    if (len < 4) return damage()
                    addNalOfPacket(byteArrayOf(p[off], p[off + 1]) + p.copyOfRange(off + 4, off + len))
                } else {
                    addNalOfPacket(p.copyOfRange(off, off + len))
                }
            }
            48 -> { // AP
                endOpenFragment()
                aggregated(p, off + 2, off + len, donl)
            }
            49 -> { // FU
                if (len < 3) return damage()
                val header = p[off + 2].toInt() and 0xFF
                val start = header and 0x80 != 0
                var from = off + 3
                if (start && donl) from += 2
                if (from > off + len) return damage()
                val first = ((p[off].toInt() and 0x81) or ((header and 0x3F) shl 1)).toByte()
                fragmented(start, end = header and 0x40 != 0, nalHeader = byteArrayOf(first, p[off + 1]), p, from, off + len)
            }
            else -> packetsIgnored++ // PACI and reserved types
        }
    }

    /** STAP-A or AP: NAL units each after a 16-bit size, with DONL/DOND fields if [donl]. */
    private fun aggregated(p: ByteArray, from: Int, to: Int, donl: Boolean) {
        var pos = from
        var first = true
        if (pos >= to) return damage()
        while (pos < to) {
            if (donl) pos += if (first) 2 else 1
            first = false
            if (pos + 2 > to) return damage()
            val size = ((p[pos].toInt() and 0xFF) shl 8) or (p[pos + 1].toInt() and 0xFF)
            pos += 2
            if (size == 0 || pos + size > to) return damage()
            addNalOfPacket(p.copyOfRange(pos, pos + size))
            pos += size
        }
    }

    private fun fragmented(start: Boolean, end: Boolean, nalHeader: ByteArray, p: ByteArray, from: Int, to: Int) {
        if (start) {
            if (fragment != null) damage() // the previous one never ended
            fragment = ByteArrayOutputStream().apply { write(nalHeader) }
            fragmentAfterLoss = lossInPacket
            lossInPacket = false
        }
        val open = fragment ?: return damage() // a continuation without its start
        if (open.size().toLong() + (to - from) > MAX_ACCESS_UNIT_BYTES) {
            fragment = null
            return damage()
        }
        open.write(p, from, to - from)
        if (end) {
            fragment = null
            addNal(open.toByteArray(), fragmentAfterLoss)
        }
    }

    private fun finishAccessUnit() {
        if (!auOpen) return
        auOpen = false
        if (fragment != null) {
            fragment = null
            auDamaged = true
        }
        val picture = auHasVcl
        auHasVcl = false
        val units = ArrayList<ByteArray>(carried.size + nals.size)
        units.addAll(carried)
        units.addAll(nals)
        carried.clear()
        carriedBytes = 0
        nals.clear()
        auBytes = 0
        if (auDamaged) {
            framesDropped++
            waitForKey = true
            return
        }
        if (units.isEmpty()) return
        if (!picture) {
            // no picture: a delimiter, parameter sets or SEI messages that belong to the next one
            for (nal in units) learn(nal)
            carry(units)
            return
        }
        framesComplete++
        for (nal in units) learn(nal)
        val key = units.any { isKey(it) }
        if (key) keyFrameSeen = true
        val leading = isLeading(units)
        if (skipLeading) {
            if (leading) {
                framesDropped++
                return
            }
            skipLeading = false
        }
        if (waitForKey && !key) {
            framesDropped++
            return
        }
        val current = currentFormat()
        if (current == null) {
            // without parameter sets nothing can be decoded
            framesDropped++
            waitForKey = true
            return
        }
        // decoding starts (or resumes after a loss) with this frame
        val start = waitForKey
        val out = if (key) withParameterSets(units) else units
        // resumes within the connection: a CRA starts a new coded video sequence (as BLA_N_LP)
        if (start && codec == CameraCodec.H265 && framesEmitted > 0) {
            for (nal in out) if (H265Nal.type(nal) == H265Nal.CRA) H265Nal.setType(nal, H265Nal.BLA_N_LP)
        }
        waitForKey = false
        if (!baseSet) {
            baseTimestamp = auExtendedTimestamp
            baseSet = true
        }
        // pictures shown before the first key frame do not exist for the receiver
        val time = maxOf(0L, (auExtendedTimestamp - baseTimestamp) * 1_000_000L / clockRate)
        val frame = VideoFrame(current, AnnexB.join(out), key, time, clock())
        frame.leading = leading
        // its leading pictures are shown before it, and RASL ones refer to pictures before it
        if (start && codec == CameraCodec.H265) skipLeading = true
        framesEmitted++
        emit(frame)
    }

    /**
     * Why no frame came out, for a stream that gave packets but no frame: the payload type,
     * missing parameter sets, no key frame, or packets that give no complete access unit.
     */
    fun undecodableCause(): UnsupportedCause = when {
        packetsAccepted == 0L && packetsOtherPayloadType > 0 -> UnsupportedCause.PAYLOAD_TYPE
        framesComplete == 0L -> UnsupportedCause.UNREADABLE
        currentFormat() == null -> UnsupportedCause.NO_PARAMETER_SETS
        !keyFrameSeen -> UnsupportedCause.NO_KEY_FRAME
        else -> UnsupportedCause.UNREADABLE
    }

    /**
     * Complete access units came since [framesComplete] was [completeBefore], but decoding waits
     * for a key frame to start or resume: the stream is fine, its key frames may just be far
     * apart. Before the first key frame that holds whether the parameter sets are known or not
     * (they may come with it); once a key frame came without them, it no longer does.
     */
    fun waitsForKeyFrame(completeBefore: Long): Boolean =
        waitForKey && framesComplete > completeBefore && (!keyFrameSeen || currentFormat() != null)

    private fun isVcl(nal: ByteArray): Boolean = when (codec) {
        CameraCodec.H264 -> H264Nal.type(nal) in H264Nal.VCL
        else -> H265Nal.type(nal) in H265Nal.VCL
    }

    /** After picture data: the NAL unit starts the next access unit (see the class description). */
    private fun startsAccessUnit(nal: ByteArray): Boolean = when (codec) {
        CameraCodec.H264 -> when (H264Nal.type(nal)) {
            H264Nal.AUD, H264Nal.SPS, H264Nal.PPS, H264Nal.SEI, in 14..18 -> true
            // first_mb_in_slice is the first field of the slice header: ue(v) 0 is the bit 1
            1, 2, H264Nal.IDR -> nal.size > 1 && nal[1].toInt() and 0x80 != 0
            else -> false
        }
        else -> H265Nal.layer(nal) == 0 && when (H265Nal.type(nal)) {
            H265Nal.AUD, H265Nal.VPS, H265Nal.SPS, H265Nal.PPS, H265Nal.PREFIX_SEI, in 41..44, in 48..55 -> true
            // first_slice_segment_in_pic_flag is the first bit of the slice segment header
            in H265Nal.VCL -> nal.size > 2 && nal[2].toInt() and 0x80 != 0
            else -> false
        }
    }

    /** Keeps NAL units of an access unit without picture data for the next one (bounded like an access unit). */
    private fun carry(units: List<ByteArray>) {
        val bytes = units.sumOf { it.size }
        if (carriedBytes.toLong() + bytes > MAX_ACCESS_UNIT_BYTES || carried.size + units.size > MAX_NALS) {
            carried.clear()
            carriedBytes = 0
        }
        if (bytes > MAX_ACCESS_UNIT_BYTES || units.size > MAX_NALS) return
        carried.addAll(units)
        carriedBytes += bytes
    }

    private fun isKey(nal: ByteArray): Boolean = when (codec) {
        CameraCodec.H264 -> H264Nal.type(nal) == H264Nal.IDR
        else -> H265Nal.type(nal) in H265Nal.IRAP
    }

    /** H.265: the picture of the access unit is a leading picture (RASL or RADL). */
    private fun isLeading(units: List<ByteArray>): Boolean {
        if (codec != CameraCodec.H265) return false
        val picture = units.firstOrNull { H265Nal.type(it) in H265Nal.VCL } ?: return false
        return H265Nal.type(picture) in H265Nal.LEADING
    }

    private fun isParameterSet(nal: ByteArray): Boolean = ParameterSets.key(codec, nal) != null

    private fun isAccessUnitDelimiter(nal: ByteArray): Boolean = when (codec) {
        CameraCodec.H264 -> H264Nal.type(nal) == H264Nal.AUD
        else -> H265Nal.type(nal) == H265Nal.AUD
    }

    /** The access unit with all known parameter sets in front of its other NAL units (after a delimiter). */
    private fun withParameterSets(units: List<ByteArray>): List<ByteArray> {
        val out = ArrayList<ByteArray>(units.size + sets.size)
        var rest = units
        if (units.isNotEmpty() && isAccessUnitDelimiter(units[0])) {
            out.add(units[0])
            rest = units.drop(1)
        }
        out.addAll(orderedSets())
        rest.filterTo(out) { !isParameterSet(it) }
        return out
    }

    private fun learn(nal: ByteArray) {
        val key = ParameterSets.key(codec, nal) ?: return
        val known = sets[key]
        if (known != null && known.contentEquals(nal)) return
        if (known == null && sets.size >= MAX_PARAMETER_SETS) return
        val copy = nal.copyOf()
        sets[key] = copy
        if (key.first == (if (codec == CameraCodec.H264) H264Nal.SPS else H265Nal.SPS)) lastSps = copy
        formatDirty = true
    }

    private fun orderedSets(): List<ByteArray> = sets.entries.sortedWith(compareBy({ it.key.first }, { it.key.second })).map { it.value }

    private fun complete(): Boolean {
        val types = sets.keys.map { it.first }.toSet()
        return when (codec) {
            CameraCodec.H264 -> H264Nal.SPS in types && H264Nal.PPS in types
            else -> H265Nal.VPS in types && H265Nal.SPS in types && H265Nal.PPS in types
        }
    }

    private fun currentFormat(): VideoFormat? {
        if (!formatDirty) return format
        if (!complete()) return null
        val sps = lastSps
        val size = when {
            sps == null -> null
            codec == CameraCodec.H264 -> ParameterSets.h264Size(sps)
            else -> ParameterSets.h265Size(sps)
        }
        format = VideoFormat(codec, size?.first ?: 0, size?.second ?: 0, orderedSets())
        formatDirty = false
        return format
    }

    companion object {
        const val MAX_ACCESS_UNIT_BYTES = 8 * 1024 * 1024
        const val MAX_NALS = 4096
        const val MAX_PARAMETER_SETS = 64

        /** Sequence numbers this far behind are late or repeated packets (RFC 3550 A.1). */
        const val MAX_MISORDER = 100

        /** A gap larger than this is no loss but a new numbering (RFC 3550 A.1). */
        const val MAX_DROPOUT = 3000
    }
}
