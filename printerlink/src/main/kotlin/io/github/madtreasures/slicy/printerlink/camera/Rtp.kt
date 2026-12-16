package io.github.madtreasures.slicy.printerlink.camera

/**
 * An RTP packet (RFC 3550 section 5.1). The payload stays in the array it was read into.
 *
 * @property timestamp the 32-bit RTP timestamp as an unsigned value
 */
internal class RtpPacket(
    val payloadType: Int,
    val marker: Boolean,
    val sequence: Int,
    val timestamp: Long,
    val ssrc: Long,
    val data: ByteArray,
    val payloadOffset: Int,
    val payloadLength: Int,
) {
    companion object {
        /** The packet, or null if the bytes are not a valid RTP version 2 packet. */
        fun parse(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): RtpPacket? {
            if (offset < 0 || length < 12 || offset + length > data.size) return null
            fun u8(i: Int) = data[offset + i].toInt() and 0xFF
            val first = u8(0)
            if (first shr 6 != 2) return null
            val padding = first and 0x20 != 0
            val extension = first and 0x10 != 0
            val csrcCount = first and 0x0F
            var header = 12 + 4 * csrcCount
            if (header > length) return null
            if (extension) {
                if (header + 4 > length) return null
                val words = (u8(header + 2) shl 8) or u8(header + 3)
                header += 4 + 4 * words
                if (header > length) return null
            }
            var payloadLength = length - header
            if (padding) {
                // the last byte counts the padding bytes, itself included
                val count = u8(length - 1)
                if (count == 0 || count > payloadLength) return null
                payloadLength -= count
            }
            val timestamp = (u8(4).toLong() shl 24) or (u8(5).toLong() shl 16) or (u8(6).toLong() shl 8) or u8(7).toLong()
            val ssrc = (u8(8).toLong() shl 24) or (u8(9).toLong() shl 16) or (u8(10).toLong() shl 8) or u8(11).toLong()
            return RtpPacket(
                payloadType = u8(1) and 0x7F,
                marker = u8(1) and 0x80 != 0,
                sequence = (u8(2) shl 8) or u8(3),
                timestamp = timestamp,
                ssrc = ssrc,
                data = data,
                payloadOffset = offset + header,
                payloadLength = payloadLength,
            )
        }
    }
}
