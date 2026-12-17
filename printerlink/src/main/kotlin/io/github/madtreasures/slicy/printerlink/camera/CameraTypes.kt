package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.CameraKind
import io.github.madtreasures.slicy.printerlink.CertificateInfo
import io.github.madtreasures.slicy.printerlink.LinkProblem

/** What the frames of a camera stream hold. */
enum class CameraCodec(val mimeType: String) {
    /** Single JPEG pictures (port 6000): decode each one on its own. */
    JPEG("image/jpeg"),

    /** H.264 access units in Annex-B format. */
    H264("video/avc"),

    /** H.265 access units in Annex-B format. */
    H265("video/hevc"),
}

/**
 * What a video decoder needs to know before the first frame.
 *
 * @property width picture width in pixels as the sequence parameter set gives it (cropping
 *           applied), 0 if it could not be read: then the decoder has to find it out
 * @property height picture height in pixels, 0 if unknown
 */
class VideoFormat(val codec: CameraCodec, val width: Int, val height: Int, parameterSets: List<ByteArray>) {
    private val sets: List<ByteArray> = parameterSets.map { it.copyOf() }

    /**
     * The parameter sets as NAL units without start codes: for H.264 the SPS and then the PPS,
     * for H.265 the VPS, SPS and PPS.
     */
    val parameterSets: List<ByteArray> get() = sets.map { it.copyOf() }

    /**
     * The codec-specific data for a decoder, each set with the start code 00 00 00 01 in front,
     * grouped as Android's MediaCodec documentation asks for it: H.264 "csd-0" = SPS and
     * "csd-1" = PPS, H.265 "csd-0" = VPS, SPS and PPS together. Empty for JPEG.
     */
    fun codecSpecificData(): List<ByteArray> {
        fun withStartCodes(nals: List<ByteArray>): ByteArray = AnnexB.join(nals)
        return when (codec) {
            CameraCodec.JPEG -> emptyList()
            CameraCodec.H264 -> {
                val sps = sets.filter { H264Nal.type(it) == H264Nal.SPS }
                val pps = sets.filter { H264Nal.type(it) == H264Nal.PPS }
                listOf(withStartCodes(sps), withStartCodes(pps)).filter { it.isNotEmpty() }
            }
            CameraCodec.H265 -> listOf(withStartCodes(sets)).filter { it.isNotEmpty() }
        }
    }

    override fun equals(other: Any?): Boolean =
        other is VideoFormat && other.codec == codec && other.width == width && other.height == height &&
            other.sets.size == sets.size && other.sets.indices.all { other.sets[it].contentEquals(sets[it]) }

    override fun hashCode(): Int = sets.fold(31 * (31 * codec.hashCode() + width) + height) { h, s -> 31 * h + s.contentHashCode() }

    override fun toString(): String = "VideoFormat($codec, ${width}x$height, ${sets.size} parameter sets)"
}

/** One picture of the camera. */
sealed class CameraFrame {
    /** [System.nanoTime] when the frame had been received completely. */
    abstract val receivedNanos: Long
}

/**
 * A complete JPEG picture from the port-6000 stream, from FF D8 to FF D9.
 * The array is handed over as it is: do not change it.
 */
class JpegFrame(val data: ByteArray, override val receivedNanos: Long) : CameraFrame() {
    override fun toString(): String = "JpegFrame(${data.size} bytes)"
}

/**
 * One access unit (one picture) of a video stream in Annex-B format: every NAL unit with the
 * start code 00 00 00 01 in front. A key frame carries the parameter sets in front of its
 * picture data, so that a decoder can start at any key frame.
 *
 * Video starts, and after a loss or a drop for a slow listener resumes, with a key frame. The
 * pictures that belong to that key frame but are shown before it (H.265 leading pictures,
 * RASL and RADL) are not delivered then: some of them refer to pictures the decoder never got.
 * Where H.265 video resumes at a CRA picture (not where a connection starts), that picture
 * comes as BLA_N_LP (NAL unit type 18), so that the decoder starts a new coded video sequence.
 *
 * Render each decoded picture when the decoder puts it out, not at [presentationTimeUs]: frames
 * come as live as the network brings them, and some firmware gives every picture the same RTP
 * timestamp (bambuddy camera_profiles.py, P2S), so that [presentationTimeUs] stays 0 for the
 * whole stream. Pass it to the decoder as it is; a decoder puts pictures out in their order
 * of presentation itself.
 *
 * @property presentationTimeUs from the RTP timestamps, 0 for the first key frame delivered on
 *           the connection and never negative; it can go back when the stream reorders pictures
 *           (B-frames), it stays 0 if the timestamps do not advance, and it starts at 0 again,
 *           with a key frame, if the camera starts a new RTP source or restarts its packet
 *           numbering within the connection
 */
class VideoFrame(
    val format: VideoFormat,
    val data: ByteArray,
    val keyFrame: Boolean,
    val presentationTimeUs: Long,
    override val receivedNanos: Long,
) : CameraFrame() {
    /**
     * H.265: a leading picture (RASL or RADL) of the key frame before it. It cannot follow a key
     * frame where decoding starts; set by this module before the frame is handed on.
     */
    internal var leading = false

    override fun toString(): String = "VideoFrame(${format.codec}, ${data.size} bytes, key=$keyFrame, t=$presentationTimeUs us)"
}

/**
 * Why a [CameraState.Unreachable] stream has no connection. [text] is a short English text for
 * logs; the app words the cause itself.
 */
enum class UnreachableCause(val text: String) {
    /** The port refused the connection (nothing listens there, or the service is off). */
    REFUSED("the printer refused the connection"),

    /** The printer did not answer the connection attempt in time. */
    NO_ANSWER("no answer from the printer"),

    /** No route to the printer, or another network error before a connection existed. */
    NO_CONNECTION("no connection to the printer"),

    /** The printer closed the connection during the TLS handshake. */
    CLOSED("the printer closed the connection"),

    /** The TLS handshake failed for another reason than the certificate. */
    TLS_FAILED("the secure connection failed"),

    /** The camera service did not answer a request, or sent nothing, in time. */
    CAMERA_SILENT("no answer from the camera"),

    /** The camera sent pictures, then stopped sending any (or only data that gives no picture). */
    STOPPED_SENDING("the camera stopped sending"),

    /** The camera answered a request with an error status ([CameraState.Unreachable.status]). */
    ERROR_STATUS("the camera answered with an error"),

    /** The camera sent something this module cannot read. */
    UNEXPECTED_DATA("unexpected data from the camera"),

    /** An established connection broke. */
    LOST("the connection was lost"),

    /** Anything else. */
    OTHER("unexpected error"),
}

/**
 * Why a [CameraState.Unsupported] stream cannot be played. [text] is a short English text for
 * logs; the app words the cause itself.
 */
enum class UnsupportedCause(val text: String) {
    /** The printer offers its camera only as plain rtsp:// without TLS, which is never used. */
    PLAIN_RTSP("the printer offers its camera only without TLS (rtsp://)"),

    /** The session description has no video track. */
    NO_VIDEO_TRACK("the camera offers no video track"),

    /** The video is neither H.264 nor H.265. */
    CODEC("the video codec is neither H.264 nor H.265"),

    /** H.264 in the interleaved RTP mode (packetization-mode 2). */
    PACKETIZATION("the camera sends H.264 in the interleaved RTP mode, which is not supported"),

    /** The camera does not send RTP over the RTSP connection (interleaved TCP). */
    TRANSPORT("the camera does not send over the RTSP connection"),

    /** The camera asks for a sign-in method other than Digest or Basic. */
    SIGN_IN_METHOD("the camera asks for a sign-in method that is not supported"),

    /** DESCRIBE was not answered with a session description. */
    NO_DESCRIPTION("the camera does not describe its stream"),

    /** The camera's address cannot be used in a request. */
    ADDRESS("the address of the camera cannot be used"),

    /** Packets come, but none of them with the payload type of the described video track. */
    PAYLOAD_TYPE("the camera sends its video in another format than it described"),

    /** Pictures come, but the parameter sets a decoder needs never came. */
    NO_PARAMETER_SETS("the camera's video lacks the parameter sets a decoder needs"),

    /** Pictures come, but none that a decoder can start with (an IDR or IRAP picture). */
    NO_KEY_FRAME("the camera's video has no picture a decoder can start with"),

    /** Packets come, but they give no complete picture. */
    UNREADABLE("the camera's video packets cannot be read"),
}

/**
 * What a [CameraStream] is doing. Nothing in these states comes from the network; the texts of
 * the causes are English and meant for logs, not for display.
 */
sealed class CameraState {
    /** A connection of this kind ([CameraKind.JPEG_STREAM] or [CameraKind.RTSPS]) is being made. */
    data class Connecting(val kind: CameraKind) : CameraState()

    /**
     * Frames are coming. For video, [width] and [height] come from the parameter sets and are 0
     * as long as they are not known; a new state follows when they change.
     */
    data class Streaming(val kind: CameraKind, val codec: CameraCodec, val width: Int, val height: Int) : CameraState()

    /**
     * The printer's status says that it has no camera for the local network, or that the camera
     * is not ready ("ipcam_dev" other than "1"). Nothing is contacted; waits for a status that
     * says otherwise.
     */
    object NoCamera : CameraState() {
        override fun toString() = "NoCamera"
    }

    /**
     * Watching in the local network is switched off on the printer ("LAN Only Liveview" on its
     * screen; the status reports "disable"). Nothing is contacted; waits for a status that says
     * otherwise.
     */
    object DisabledOnPrinter : CameraState() {
        override fun toString() = "DisabledOnPrinter"
    }

    /**
     * The printer refused the access code (RTSP: "401" to a request that carried it), or the
     * code is longer than the port-6000 login holds (32 bytes; nothing is sent then). Needs the
     * user: [CameraStream.retryNow] or a new stream with the right code.
     */
    object WrongAccessCode : CameraState() {
        override fun toString() = "WrongAccessCode"
    }

    /**
     * Port 6000: the printer closed the connection right after the login, without a picture.
     * The protocol does not say why: a wrong access code, or the printer serves no further
     * viewer at the moment (the printers serve one viewer at a time, see [CameraStream]).
     * Retries with back-off.
     */
    object Refused : CameraState() {
        override fun toString() = "Refused"
    }

    /**
     * The camera's TLS certificate was not accepted. No frames, no retry. [problem] is
     * - [LinkProblem.SERIAL_MISMATCH]: a certificate of Bambu Lab's authorities, but for a
     *   printer with another serial number;
     * - [LinkProblem.CERTIFICATE_CHANGED]: the user accepted a certificate for the camera
     *   ([io.github.madtreasures.slicy.printerlink.PrinterEndpoint.cameraPinnedCertificate]),
     *   and the camera now presents another one;
     * - [LinkProblem.CERTIFICATE_UNKNOWN]: neither a certificate of Bambu Lab's authorities for
     *   this printer nor one the user accepted (for the camera, or for the printer as
     *   [io.github.madtreasures.slicy.printerlink.PrinterEndpoint.pinnedCertificate]). This is
     *   also what a camera with a certificate of its own, other than the printer's, gives.
     *
     * The app can let the user accept [certificate] and open a stream whose endpoint names it
     * as camera certificate.
     */
    data class CertificateProblem(val problem: LinkProblem, val certificate: CertificateInfo?) : CameraState()

    /**
     * No connection could be made, or it broke or carried data that this module cannot read.
     * [status] is the RTSP status for [UnreachableCause.ERROR_STATUS], else 0. Retries while
     * open, after the waits that [CameraStream] describes.
     */
    data class Unreachable(val cause: UnreachableCause, val status: Int = 0) : CameraState() {
        /** A short English text for logs. */
        val detail: String get() = if (cause == UnreachableCause.ERROR_STATUS) "the camera answered with error $status" else cause.text
    }

    /**
     * The camera offers something this module does not support ([cause]: plain RTSP without
     * TLS, another video codec, an RTP packetization it cannot read, video without a picture a
     * decoder could start with). Waits for a status that says otherwise or
     * [CameraStream.retryNow].
     */
    data class Unsupported(val cause: UnsupportedCause) : CameraState() {
        /** A short English text for logs. */
        val reason: String get() = cause.text
    }

    /** The configured address is not one of the local network; nothing was contacted. */
    object NotLocal : CameraState() {
        override fun toString() = "NotLocal"
    }

    /** [CameraStream.close] was called. The last state a listener gets. */
    object Closed : CameraState() {
        override fun toString() = "Closed"
    }
}

/**
 * Receives what a [CameraStream] delivers. All calls come from one thread of the stream, one
 * after the other, never from the caller of a [CameraStream] method. What a call throws
 * (exceptions, and errors such as an [OutOfMemoryError] while decoding) is caught there and
 * the delivery goes on.
 */
interface CameraListener {
    fun onState(state: CameraState) {}

    fun onFrame(frame: CameraFrame) {}
}
