package io.github.madtreasures.slicy.core.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Decode on CameraStream's delivery thread. Check the header before allocating pixels: a small
 * compressed payload can describe a very large image. The P1 and A1 usually send 1280 by 720.
 * Allow up to a 4K source and keep each of the two mutable buffers under 10 MiB at four bytes
 * per pixel. The caller hands back only a buffer that no drawing operation can still use.
 */
internal fun decodeCameraJpeg(bytes: ByteArray, spare: Bitmap?): Bitmap? {
    if (bytes.size !in 4..8 * 1024 * 1024 || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
        bytes[bytes.lastIndex - 1] != 0xff.toByte() || bytes.last() != 0xd9.toByte()
    ) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (bounds.outMimeType != "image/jpeg" || w !in 1..4096 || h !in 1..4096 || w * h > 4096 * 2160) return null
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = if (w * h > 2048 * 1152) 2 else 1
            val needed = ((w + inSampleSize - 1) / inSampleSize) * ((h + inSampleSize - 1) / inSampleSize) * 4
            inBitmap = spare?.takeIf { it.isMutable && it.allocationByteCount >= needed }
        }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: IllegalArgumentException) {
            // Some decoders reject reuse when the format or dimensions change.
            if (options.inBitmap == null) return null
            options.inBitmap = null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
    } catch (_: RuntimeException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
