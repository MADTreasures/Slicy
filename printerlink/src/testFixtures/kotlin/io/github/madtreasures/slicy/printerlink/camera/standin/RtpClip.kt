package io.github.madtreasures.slicy.printerlink.camera.standin

import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A short video clip as RTP packets, made by ffmpeg alone: ffmpeg encodes its test picture
 * ("testsrc") and its RTP muxer packetizes the clip in real time to a UDP port on 127.0.0.1,
 * where every datagram is recorded together with the session description ffmpeg wrote. The
 * packetization (FU-A, STAP-A for H.264; FU, AP for H.265) is ffmpeg's, independent of the
 * code under test.
 *
 * @property frames number of pictures in the clip
 * @property sdp the session description as ffmpeg wrote it (no control attributes)
 */
class RtpClip(
    val kind: Kind,
    val sdp: String,
    val packets: List<Packet>,
    val frames: Int,
    val width: Int,
    val height: Int,
) {
    /** One datagram and when it came, counted from the first one. */
    class Packet(val offsetNanos: Long, val data: ByteArray)

    enum class Kind(val codec: String, val width: Int, val height: Int, val inBandParameterSets: Boolean, val slices: Boolean = false) {
        /** H.264, parameter sets only in the session description. */
        H264("h264", 480, 270, false),

        /** H.264 whose stream repeats the parameter sets before every key frame (gives STAP-A packets). */
        H264_IN_BAND("h264", 480, 270, true),

        /** H.265, parameter sets only in the session description. */
        H265("hevc", 352, 198, false),

        /** H.265 whose stream repeats the parameter sets before every key frame (gives AP packets). */
        H265_IN_BAND("hevc", 352, 198, true),

        /** H.264 with four slices per picture and an access unit delimiter in front of every picture. */
        H264_SLICES("h264", 480, 270, false, slices = true),

        /** H.265 with four slices per picture and an access unit delimiter in front of every picture. */
        H265_SLICES("hevc", 352, 198, false, slices = true),
    }

    /** RTP timestamp span of the clip (clock 90 kHz) and the packet count, to continue it in a loop. */
    val timestampSpan: Long
        get() {
            fun ts(p: Packet) = ((p.data[4].toLong() and 0xFF) shl 24) or ((p.data[5].toLong() and 0xFF) shl 16) or
                ((p.data[6].toLong() and 0xFF) shl 8) or (p.data[7].toLong() and 0xFF)
            val first = ts(packets.first())
            val last = packets.maxOf { (ts(it) - first) and 0xFFFFFFFFL }
            return last + 90_000L / FPS
        }

    /**
     * The packets of the clip played [rounds] times in a row, as one stream: sequence numbers and
     * timestamps go on from round to round (copies; the recording stays as it is).
     */
    fun rounds(rounds: Int): List<ByteArray> {
        val span = timestampSpan
        val out = ArrayList<ByteArray>(rounds * packets.size)
        for (round in 0 until rounds) for (packet in packets) out.add(shifted(packet.data, round * packets.size, round * span))
        return out
    }

    companion object {
        const val FPS = 25
        const val SECONDS = 2

        /** A copy of an RTP packet with [packets] added to its sequence number and [ticks] to its timestamp. */
        fun shifted(packet: ByteArray, packets: Int, ticks: Long): ByteArray {
            val data = packet.copyOf()
            val sequence = ((((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)) + packets) and 0xFFFF
            data[2] = (sequence shr 8).toByte()
            data[3] = sequence.toByte()
            var timestamp = 0L
            for (i in 4..7) timestamp = (timestamp shl 8) or (data[i].toLong() and 0xFF)
            timestamp = (timestamp + ticks) and 0xFFFFFFFFL
            for (i in 0..3) data[7 - i] = (timestamp shr (8 * i)).toByte()
            return data
        }
        private val cache = ConcurrentHashMap<Kind, RtpClip>()

        /** True if ffmpeg and ffprobe can be run (checked once per JVM). */
        fun ffmpegAvailable(): Boolean = available

        private val available: Boolean by lazy {
            listOf("ffmpeg", "ffprobe").all { tool ->
                try {
                    val process = ProcessBuilder(tool, "-version").redirectErrorStream(true).start()
                    process.inputStream.readBytes()
                    process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0
                } catch (e: IOException) {
                    false
                }
            }
        }

        /** The clip of this kind; made once per test run in [directory]. */
        fun of(kind: Kind, directory: File): RtpClip = cache.getOrPut(kind) { make(kind, directory) }

        private fun make(kind: Kind, directory: File): RtpClip {
            directory.mkdirs()
            val name = kind.name.lowercase()
            // an MP4 file keeps the timestamps (B-frames: presentation order differs from decoding order)
            val source = File(directory, "$name.mp4")
            val encoder = if (kind.codec == "h264") {
                val params = listOfNotNull("repeat-headers=1".takeIf { kind.inBandParameterSets }, "slices=4:aud=1".takeIf { kind.slices })
                listOf("-c:v", "libx264", "-preset", "veryfast", "-g", "$FPS", "-crf", "12") +
                    (if (params.isNotEmpty()) listOf("-x264-params", params.joinToString(":")) else emptyList())
            } else {
                // With the default pool on some hosts x265 writes invalid slice headers in the
                // source MP4. Two workers preserve all four slices and the original frame rate.
                val params = listOfNotNull(
                    "keyint=$FPS:min-keyint=$FPS:log-level=error",
                    "repeat-headers=1".takeIf { kind.inBandParameterSets },
                    "slices=4:aud=1:pools=2".takeIf { kind.slices },
                )
                listOf("-c:v", "libx265", "-crf", "12", "-x265-params", params.joinToString(":"))
            }
            run(
                listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=${kind.width}x${kind.height}:rate=$FPS:duration=$SECONDS") +
                    encoder + listOf("-pix_fmt", "yuv420p", source.path),
            )
            val sdpFile = File(directory, "$name.sdp")
            sdpFile.delete()
            val packets = ArrayList<Packet>()
            DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).use { rtp ->
                DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).use { rtcp ->
                    rtp.receiveBufferSize = 4 shl 20
                    rtp.soTimeout = 500
                    val process = ProcessBuilder(
                        listOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-re") +
                            listOf("-i", source.path, "-an", "-c:v", "copy", "-f", "rtp", "-sdp_file", sdpFile.path, "rtp://127.0.0.1:${rtp.localPort}?rtcpport=${rtcp.localPort}"),
                    ).redirectErrorStream(true).redirectOutput(File(directory, "$name.log")).start()
                    val buffer = ByteArray(65536)
                    var first = 0L
                    val deadline = System.nanoTime() + 60_000_000_000L
                    while (System.nanoTime() < deadline) {
                        val datagram = DatagramPacket(buffer, buffer.size)
                        try {
                            rtp.receive(datagram)
                        } catch (e: SocketTimeoutException) {
                            if (!process.isAlive) break
                            continue
                        }
                        val now = System.nanoTime()
                        if (packets.isEmpty()) first = now
                        packets.add(Packet(now - first, buffer.copyOf(datagram.length)))
                    }
                    process.waitFor(10, TimeUnit.SECONDS)
                    check(process.exitValue() == 0) { "ffmpeg failed, see ${directory.path}/$name.log" }
                }
            }
            check(packets.isNotEmpty()) { "ffmpeg sent nothing" }
            // the recording must be complete: consecutive sequence numbers
            for (i in 1 until packets.size) {
                val previous = ((packets[i - 1].data[2].toInt() and 0xFF) shl 8) or (packets[i - 1].data[3].toInt() and 0xFF)
                val current = ((packets[i].data[2].toInt() and 0xFF) shl 8) or (packets[i].data[3].toInt() and 0xFF)
                check((current - previous) and 0xFFFF == 1) { "a packet was lost while recording" }
            }
            return RtpClip(kind, sdpFile.readText(), packets, FPS * SECONDS, kind.width, kind.height)
        }

        private fun run(command: List<String>) {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0) { "ffmpeg failed: $output" }
        }
    }
}
