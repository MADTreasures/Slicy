package io.github.madtreasures.slicy.core.camera

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.Surface

/** Android's synchronous decoder API. Format selection, waiting for buffers and release all run off the UI thread. */
internal class VideoSurfaceCodec(
    format: MediaFormat,
    surface: Surface,
    private val current: () -> Boolean,
    private val rendered: (Int, Int) -> Unit,
) : VideoCodec {
    private val info = MediaCodec.BufferInfo()
    private var size: Pair<Int, Int>? = null
    private var reported: Pair<Int, Int>? = null
    private var inputsWithoutOutput = 0
    private val codec: MediaCodec

    init {
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) ?: throw UnsupportedOperationException()
        codec = MediaCodec.createByCodecName(name)
        var started = false
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
            started = true
        } finally {
            if (!started) codec.release()
        }
    }

    override fun queue(data: ByteArray, presentationTimeUs: Long, flags: Int) {
        // A codec can hold back its input buffers until an output buffer is returned.
        repeat(50) {
            if (!current()) return
            val index = codec.dequeueInputBuffer(5_000L)
            if (index >= 0) {
                val buffer = checkNotNull(codec.getInputBuffer(index))
                buffer.clear()
                buffer.put(data)
                codec.queueInputBuffer(index, 0, data.size, presentationTimeUs, flags)
                // Some devices keep accepting buffers for an undecodable stream. Allow more
                // than a full reorder window before treating a silent decoder as stalled.
                check(++inputsWithoutOutput <= 32) { "Video output stalled" }
                return
            }
            drain()
        }
        // No free buffer for a quarter second. Let the worker restart on a key frame.
        throw IllegalStateException("Video input stalled")
    }

    override fun drain() {
        while (current()) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> size = codec.outputFormat.videoSize()
                index >= 0 -> {
                    // Surface output has no pixel buffer to read. Render immediately, even when
                    // the camera sends identical timestamps, in the order the decoder provides.
                    if (!current() || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        codec.releaseOutputBuffer(index, false)
                        continue
                    }
                    val visible = size ?: codec.getOutputFormat(index).videoSize().also { size = it }
                    codec.releaseOutputBuffer(index, true)
                    inputsWithoutOutput = 0
                    if (visible != reported) {
                        reported = visible
                        rendered(visible.first, visible.second)
                    }
                }
                // INFO_OUTPUT_BUFFERS_CHANGED concerns only the old array-based API.
                else -> return
            }
        }
    }

    override fun close() = codec.release()
}

/** The decoder can allocate a taller buffer than the visible image. Crop coordinates are inclusive. */
internal fun MediaFormat.videoSize(): Pair<Int, Int> {
    fun visible(key: String, start: String, end: String): Int {
        val total = getInteger(key)
        if (containsKey(start) && containsKey(end)) {
            val first = getInteger(start)
            val last = getInteger(end)
            if (first >= 0 && last in first until total) return last - first + 1
        }
        check(total > 0)
        return total
    }
    return visible(MediaFormat.KEY_WIDTH, "crop-left", "crop-right") to visible(MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom")
}
