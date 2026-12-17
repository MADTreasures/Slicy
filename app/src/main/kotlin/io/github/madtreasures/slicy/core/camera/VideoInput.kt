package io.github.madtreasures.slicy.core.camera

import android.media.MediaCodec
import android.media.MediaFormat
import io.github.madtreasures.slicy.printerlink.camera.CameraCodec
import io.github.madtreasures.slicy.printerlink.camera.VideoFormat
import io.github.madtreasures.slicy.printerlink.camera.VideoFrame
import java.io.Closeable
import java.nio.ByteBuffer

/** One started decoder. The clip tests record exactly what goes to Android here. */
internal interface VideoCodec : Closeable {
    fun queue(data: ByteArray, presentationTimeUs: Long, flags: Int)
    fun drain() {}
}

/** Synchronous, used only on the decoder thread. A change of parameter sets requires a new decoder. */
internal class VideoInput(private val open: (MediaFormat) -> VideoCodec) : Closeable {
    private var format: VideoFormat? = null
    private var decoder: VideoCodec? = null
    private var skipLeading = false

    val active get() = decoder != null

    fun frame(frame: VideoFrame) {
        if (format != frame.format) reset()
        if (decoder == null) {
            if (!frame.keyFrame) return
            decoder = open(frame.format.mediaFormat())
            format = frame.format
            skipLeading = frame.format.codec == CameraCodec.H265
        } else if (skipLeading) {
            // N2 already does this at connection start or after packet loss. A new Surface or
            // local decoder restart can also begin at a CRA in the middle of an intact stream.
            if (frame.data.isLeadingPicture()) return
            skipLeading = false
        }
        val flags = if (frame.keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        // Annex-B already includes the start codes. Preserve even repeated or reordered timestamps.
        decoder!!.queue(frame.data, frame.presentationTimeUs, flags)
    }

    fun drain() {
        decoder?.drain()
    }

    fun reset() {
        val old = decoder
        decoder = null
        format = null
        old?.close()
    }

    override fun close() = reset()
}

private fun VideoFormat.mediaFormat(): MediaFormat {
    if (codec == CameraCodec.JPEG) throw UnsupportedOperationException()
    // MediaCodec needs an initial size even when the SPS was not understood. The decoder's
    // cropped output dimensions always take precedence for display.
    val result = MediaFormat.createVideoFormat(codec.mimeType, width.takeIf { it > 0 } ?: 1280, height.takeIf { it > 0 } ?: 720)
    // AVC: SPS and PPS separately. HEVC: one buffer containing VPS, SPS and PPS.
    codecSpecificData().forEachIndexed { index, data -> result.setByteBuffer("csd-$index", ByteBuffer.wrap(data)) }
    return result
}

/** Type of the first HEVC picture NAL after any AUD, parameter sets and prefix SEI. */
private fun ByteArray.isLeadingPicture(): Boolean {
    for (i in 0 until size - 4) {
        if (this[i].toInt() != 0 || this[i + 1].toInt() != 0 || this[i + 2].toInt() != 0 || this[i + 3].toInt() != 1) continue
        val type = (this[i + 4].toInt() ushr 1) and 0x3f
        if (type < 32) return type in 6..9 // RADL_N, RADL_R, RASL_N, RASL_R
    }
    return false
}
