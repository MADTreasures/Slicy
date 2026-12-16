package io.github.madtreasures.slicy.printerlink.camera

import java.io.IOException
import java.util.Base64

/** The stream uses something this module cannot play; never a text from the network. */
internal open class UnsupportedStreamException(val unsupported: UnsupportedCause) : IOException(unsupported.text) {
    val reason: String get() = unsupported.text
}

/**
 * Packets came after PLAY, but no picture that could be handed on: the cause says what was
 * missing. On a stream that has worked before, it counts as a stream that stopped sending.
 */
internal class UndecodableStreamException(unsupported: UnsupportedCause) : UnsupportedStreamException(unsupported)

/** A session description (SDP, RFC 8866) as far as an RTSP client needs it. */
internal class SessionDescription(val control: String?, val media: List<Media>) {
    class Media(
        val type: String,
        val protocol: String,
        val formats: List<Int>,
        val control: String?,
        val rtpmap: Map<Int, RtpMap>,
        val fmtp: Map<Int, Map<String, String>>,
    )

    /** "a=rtpmap:<payload type> <encoding>/<clock rate>[/<parameters>]". */
    class RtpMap(val encoding: String, val clockRate: Int)

    companion object {
        private const val MAX_LINES = 2000
        private const val MAX_MEDIA = 32

        fun parse(text: String): SessionDescription {
            var sessionControl: String? = null
            val media = ArrayList<MediaBuilder>()
            var lines = 0
            for (raw in text.split('\n')) {
                if (++lines > MAX_LINES) break
                val line = raw.trimEnd('\r')
                if (line.length < 2 || line[1] != '=') continue
                val value = line.substring(2)
                when (line[0]) {
                    'm' -> {
                        if (media.size >= MAX_MEDIA) break
                        val parts = value.trim().split(' ').filter { it.isNotEmpty() }
                        if (parts.size < 3) continue
                        media.add(MediaBuilder(parts[0], parts[2], parts.drop(3).mapNotNull { it.toIntOrNull() }.filter { it in 0..127 }))
                    }
                    'a' -> {
                        val current = media.lastOrNull()
                        val name = value.substringBefore(':')
                        val argument = value.substringAfter(':', "")
                        when (name) {
                            "control" -> if (current == null) sessionControl = argument.trim() else current.control = argument.trim()
                            "rtpmap" -> current?.let { rtpmap(argument, it) }
                            "fmtp" -> current?.let { fmtp(argument, it) }
                        }
                    }
                }
            }
            return SessionDescription(sessionControl, media.map { it.build() })
        }

        private class MediaBuilder(val type: String, val protocol: String, val formats: List<Int>) {
            var control: String? = null
            val rtpmap = HashMap<Int, RtpMap>()
            val fmtp = HashMap<Int, Map<String, String>>()

            fun build() = Media(type, protocol, formats, control, rtpmap, fmtp)
        }

        private fun rtpmap(argument: String, media: MediaBuilder) {
            val payloadType = argument.substringBefore(' ').trim().toIntOrNull() ?: return
            val encoding = argument.substringAfter(' ', "").trim().split('/')
            if (encoding.size < 2) return
            val clockRate = encoding[1].trim().toIntOrNull() ?: return
            media.rtpmap[payloadType] = RtpMap(encoding[0].trim(), clockRate)
        }

        private fun fmtp(argument: String, media: MediaBuilder) {
            val payloadType = argument.substringBefore(' ').trim().toIntOrNull() ?: return
            val parameters = HashMap<String, String>()
            for (part in argument.substringAfter(' ', "").split(';')) {
                val key = part.substringBefore('=').trim().lowercase()
                if (key.isEmpty()) continue
                parameters[key] = part.substringAfter('=', "").trim()
            }
            media.fmtp[payloadType] = parameters
        }
    }
}

/** The video track this module plays. */
internal class VideoTrack(
    val codec: CameraCodec,
    val payloadType: Int,
    val clockRate: Int,
    val control: String?,
    val parameterSets: List<ByteArray>,
    val donl: Boolean,
) {
    companion object {
        /**
         * The first H.264 or H.265 video track of the description.
         * @throws UnsupportedStreamException if there is none, or only one this module cannot read
         */
        fun choose(description: SessionDescription): VideoTrack {
            val videos = description.media.filter { it.type.equals("video", ignoreCase = true) }
            if (videos.isEmpty()) throw UnsupportedStreamException(UnsupportedCause.NO_VIDEO_TRACK)
            var problem = UnsupportedCause.CODEC
            for (media in videos) {
                // RTP/AVP and RTP/AVPF; not SRTP, whose keys would have to come from somewhere
                val protocol = media.protocol.uppercase()
                if (protocol != "RTP/AVP" && protocol != "RTP/AVPF") continue
                for (payloadType in media.formats) {
                    val map = media.rtpmap[payloadType] ?: continue
                    val codec = when (map.encoding.uppercase()) {
                        "H264" -> CameraCodec.H264
                        "H265" -> CameraCodec.H265
                        else -> continue
                    }
                    if (map.clockRate <= 0) continue
                    val fmtp = media.fmtp[payloadType].orEmpty()
                    if (codec == CameraCodec.H264) {
                        val mode = fmtp["packetization-mode"]?.toIntOrNull() ?: 0
                        if (mode != 0 && mode != 1) {
                            problem = UnsupportedCause.PACKETIZATION
                            continue
                        }
                        val sets = base64List(fmtp["sprop-parameter-sets"])
                        return VideoTrack(codec, payloadType, map.clockRate, media.control, sets, donl = false)
                    }
                    // RFC 7798 4.4 and 7.1: the DONL fields are there when sprop-max-don-diff is above 0;
                    // sprop-depack-buf-nalus may only be above 0 in that case, so it counts as the same sign
                    val maxDonDiff = fmtp["sprop-max-don-diff"]?.toLongOrNull() ?: 0
                    val depackBuffer = fmtp["sprop-depack-buf-nalus"]?.toLongOrNull() ?: 0
                    val sets = base64List(fmtp["sprop-vps"]) + base64List(fmtp["sprop-sps"]) + base64List(fmtp["sprop-pps"])
                    return VideoTrack(codec, payloadType, map.clockRate, media.control, sets, donl = maxDonDiff > 0 || depackBuffer > 0)
                }
            }
            throw UnsupportedStreamException(problem)
        }

        private fun base64List(value: String?): List<ByteArray> = value.orEmpty().split(',').mapNotNull { part ->
            val text = part.trim()
            if (text.isEmpty()) return@mapNotNull null
            try {
                Base64.getDecoder().decode(text).takeIf { it.isNotEmpty() }
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}
