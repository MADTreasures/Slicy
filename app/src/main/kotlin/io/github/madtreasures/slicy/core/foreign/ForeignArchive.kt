package io.github.madtreasures.slicy.core.foreign

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

internal const val MAX_FOREIGN_GCODE_BYTES = 256L * 1024 * 1024
private const val MAX_THUMBNAIL_BYTES = 2L * 1024 * 1024
private const val MAX_ENTRIES = 8192
private const val MAX_DIRECTORY_BYTES = 2L * 1024 * 1024
private val plateEntry = Regex("""Metadata/plate_[1-9][0-9]*\.gcode""", RegexOption.IGNORE_CASE)

private fun broken(): Nothing = throw ForeignFailure(ForeignProblem.BROKEN)

private fun checkSize(bytes: Long, limit: Long) {
    if (bytes <= 0) broken()
    if (bytes > limit) throw ForeignFailure(ForeignProblem.TOO_LARGE, bytes)
}

private fun checkSpace(directory: File, remaining: Long) {
    if (foreignFreeBytes(directory) < remaining + FOREIGN_STORAGE_RESERVE) throw ForeignFailure(ForeignProblem.STORAGE)
}

/**
 * ZipFile reads the central directory when opened. Bound it first, including the ZIP64
 * end record written by Bambu Studio. The final ZIP comment can be up to 65535 bytes.
 */
private fun checkDirectory(file: File): Unit = RandomAccessFile(file, "r").use { input ->
    val tail = ByteBuffer.allocate(minOf(input.length(), 65535L + 22 + 20).toInt()).order(ByteOrder.LITTLE_ENDIAN)
    input.seek(input.length() - tail.capacity())
    input.readFully(tail.array())
    val end = (tail.capacity() - 22 downTo 0).firstOrNull { tail.getInt(it) == 0x06054b50 } ?: broken()
    if (end + 22 + (tail.getShort(end + 20).toInt() and 0xffff) != tail.capacity()) broken()
    val entries = tail.getShort(end + 10).toInt() and 0xffff
    val size = tail.getInt(end + 12).toLong() and 0xffffffffL
    if (end >= 20 && tail.getInt(end - 20) == 0x07064b50) {
        val record = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
        input.seek(tail.getLong(end - 12))
        input.readFully(record.array())
        if (record.getInt(0) != 0x06064b50) broken()
        val count = record.getLong(32)
        val bytes = record.getLong(40)
        checkSize(count, MAX_ENTRIES.toLong())
        checkSize(bytes, MAX_DIRECTORY_BYTES)
        if ((entries != 0xffff && entries.toLong() != count) || (size != 0xffffffffL && size != bytes)) broken()
    } else {
        checkSize(entries.toLong(), MAX_ENTRIES.toLong())
        checkSize(size, MAX_DIRECTORY_BYTES)
    }
}

/** ZipFile does not guarantee a CRC check. Never decompress beyond the declared size. */
private suspend fun readChecked(zip: ZipFile, entry: ZipEntry, consume: (ByteArray, Int) -> Unit) {
    val crc = CRC32()
    var size = 0L
    val buffer = ByteArray(64 * 1024)
    zip.getInputStream(entry).use { input ->
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            if (size > entry.size) broken()
            crc.update(buffer, 0, count)
            consume(buffer, count)
        }
    }
    if (size != entry.size || crc.value != entry.crc) broken()
}

/** A damaged or oversized preview can be omitted independently of the tool paths. */
private suspend fun preview(zip: ZipFile, entry: ZipEntry): Bitmap? {
    if (entry.size !in 1L..MAX_THUMBNAIL_BYTES || entry.compressedSize !in 1L..MAX_THUMBNAIL_BYTES) return null
    return try {
        val bytes = ByteArray(entry.size.toInt())
        var offset = 0
        readChecked(zip, entry) { data, count ->
            data.copyInto(bytes, offset, 0, count)
            offset += count
        }
        // Check PNG signature and IHDR before asking the image decoder to allocate pixels.
        if (bytes.size < 33) return null
        val header = ByteBuffer.wrap(bytes)
        if (header.long != 0x89504e470d0a1a0auL.toLong() || header.int != 13 || header.int != 0x49484452) return null
        val width = header.int
        val height = header.int
        if (width !in 1..4096 || height !in 1..4096 || width * height > 4 * 1024 * 1024) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(width, height) > 512 * inSampleSize) inSampleSize *= 2
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private inline fun <T> writeCache(block: () -> T): T = try {
    block()
} catch (_: IOException) {
    throw ForeignFailure(ForeignProblem.STORAGE)
}

/** Plate numbers in a print file start at one. No path from the ZIP is used on disk. */
internal suspend fun extractForeign(file: File, plate: Int, thumbnail: (Bitmap) -> Unit, progress: (Int) -> Unit): File {
    coroutineContext.ensureActive()
    if (plate < 1 || !file.isFile) broken()
    progress(0)
    coroutineContext.ensureActive()
    if (file.extension.equals("gcode", true)) {
        checkSize(file.length(), MAX_FOREIGN_GCODE_BYTES)
        progress(100)
        coroutineContext.ensureActive()
        return file
    }
    if (!file.extension.equals("3mf", true)) broken()
    checkSize(file.length(), FOREIGN_MAX_BYTES)
    val directory = file.parentFile ?: broken()
    val path = "Metadata/plate_$plate"
    var partial: File? = null
    try {
        checkDirectory(file)
        val output = ZipFile(file).use { zip ->
            if (zip.size() > MAX_ENTRIES) throw ForeignFailure(ForeignProblem.TOO_LARGE)
            var printable = false
            var selected: ZipEntry? = null
            var picture: ZipEntry? = null
            for (entry in zip.entries()) {
                coroutineContext.ensureActive()
                when {
                    entry.name.equals("$path.gcode", true) -> {
                        if (selected != null) broken()
                        selected = entry
                    }
                    entry.name.equals("$path.png", true) -> picture = entry
                    plateEntry.matches(entry.name) -> printable = true
                }
            }
            val gcode = selected ?: throw ForeignFailure(if (printable) ForeignProblem.MISSING else ForeignProblem.BROKEN)
            checkSize(gcode.size, MAX_FOREIGN_GCODE_BYTES)
            checkSpace(directory, gcode.size)
            picture?.let { preview(zip, it) }?.let {
                coroutineContext.ensureActive()
                thumbnail(it)
            }
            coroutineContext.ensureActive()
            val target = writeCache { File.createTempFile("plate-", ".gcode", directory) }
            partial = target
            writeCache { target.outputStream() }.use { sink ->
                var written = 0L
                var percent = 0
                var nextSpaceCheck = 4L * 1024 * 1024
                readChecked(zip, gcode) { buffer, count ->
                    writeCache { sink.write(buffer, 0, count) }
                    written += count
                    if (written >= nextSpaceCheck) {
                        checkSpace(directory, gcode.size - written)
                        nextSpaceCheck += 4L * 1024 * 1024
                    }
                    val next = (written * 100 / gcode.size).toInt().coerceAtMost(99)
                    if (next > percent) {
                        percent = next
                        progress(next)
                    }
                }
            }
            checkSpace(directory, 0)
            target
        }
        progress(100)
        coroutineContext.ensureActive()
        partial = null
        return output
    } catch (failure: ForeignFailure) {
        throw failure
    } catch (_: IOException) {
        broken()
    } catch (_: IllegalArgumentException) {
        broken()
    } finally {
        partial?.delete()
    }
}
