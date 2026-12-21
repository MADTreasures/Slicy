package io.github.madtreasures.slicy.core

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.foreign.FOREIGN_STORAGE_RESERVE
import io.github.madtreasures.slicy.core.foreign.foreignFreeBytes
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile

private val STEP_EXTENSIONS = setOf(".step", ".stp")

/** A model file that was copied into the app's private cache so that the engine can read it. */
class ImportedFile(val file: File, val displayName: String) {
    /** Only the isolated converter may read the original STEP file. */
    val isStep: Boolean = STEP_EXTENSIONS.any { file.name.endsWith(it, ignoreCase = true) }

    /** Removes the copy; the engine keeps the model in memory. */
    fun delete() {
        file.parentFile?.deleteRecursively()
    }
}

class UnsupportedFileException(val displayName: String) : IOException("Unsupported file type: $displayName")

class InvalidStepFileException : IOException("Invalid STEP file")

/**
 * The file was not taken, for a reason that the user can do something about: [textRes] names the
 * reason, [infoRes] is the explanation that waits behind its info symbol.
 */
class ImportFailure(val textRes: Int, val infoRes: Int) : IOException("The file was not imported")

object ImportFiles {
    private val STEP_TYPES = setOf("model/step", "application/step", "application/x-step", "application/p21")
    private val EXTENSIONS = listOf(".3mf", ".stl", ".obj") + STEP_EXTENSIONS
    private const val PRIVATE_STEP = ".slicystep"

    /** The most bytes that the name of a copy has in UTF-8, before an extension is added to it. */
    private const val NAME_BYTES = 200

    private const val HEAD_BYTES = 512
    private const val BLOCK_BYTES = 256 * 1024
    private const val UNKNOWN = -1L

    /**
     * The most that is copied of one file. No model that a phone can slice comes near it; what goes
     * on beyond it is a stream without an end or a file of another kind under the name of a model.
     */
    internal const val MAX_BYTES = 4L * 1024 * 1024 * 1024

    /**
     * Copies the document behind [uri] into the cache. The engine tells the file types apart by
     * the name, so a missing or unknown extension is derived from the content.
     *
     * Another app can hand over anything: a file of any kind and size, or a stream without an end.
     * So the first bytes are looked at before the rest is copied, the copy ends at [MAX_BYTES] and
     * leaves the phone a reserve of free storage, and [checkpoint] is called before every block:
     * what it throws ends the copy, of which nothing stays behind.
     */
    @Throws(IOException::class)
    fun copyToCache(context: Context, uri: Uri, checkpoint: () -> Unit = {}): ImportedFile =
        copyToCache(context, uri, MAX_BYTES, ::foreignFreeBytes, checkpoint)

    @Throws(IOException::class)
    internal fun copyToCache(context: Context, uri: Uri, limit: Long, free: (File) -> Long, checkpoint: () -> Unit = {}): ImportedFile {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            // never read the app's own files on behalf of another app
            val path = uri.path?.let { File(it).canonicalPath } ?: throw IOException("Cannot open $uri")
            val own = File(context.applicationInfo.dataDir).canonicalPath
            if (path == own || path.startsWith(own + File.separator)) throw IOException("Cannot open $uri")
        }
        val original = displayName(context, uri)
        val name = sanitize(original)
        // The converter's handoff is private to this app. A provider may give the path and
        // display name different extensions, or disguise a handoff as an ordinary model.
        if (original.trimEnd().endsWith(PRIVATE_STEP, ignoreCase = true) ||
            uri.lastPathSegment?.trimEnd()?.endsWith(PRIVATE_STEP, ignoreCase = true) == true
        ) throw UnsupportedFileException(name)
        val directory = File(File(context.cacheDir, "import"), UUID.randomUUID().toString())
        if (!directory.mkdirs()) throw IOException("Cannot create ${directory.path}")
        try {
            val raw = File(directory, "model.bin")
            val fromName = EXTENSIONS.firstOrNull { name.endsWith(it, ignoreCase = true) }
            // OBJ has no signature in its content: without the extension in the name, only the type says what it is.
            val typed = if (fromName == null) typedExtension(context, uri) else null
            val known = fromName ?: typed
            val input = open(context, uri)
            var head = ByteArray(0)
            var total = 0L
            input.use { source ->
                val block = ByteArray(BLOCK_BYTES)
                var count = fill(source, block, HEAD_BYTES)
                // less than a full head is the whole file: nothing follows that could be left out
                val ended = count < HEAD_BYTES
                head = block.copyOf(count)
                val most = if (ended) Long.MAX_VALUE else mostBytes(context, uri, name, known, head, limit)
                raw.outputStream().use { target ->
                    while (count >= 0) {
                        checkpoint()
                        if (total + count > most) throw noModel(context, uri, name)
                        if (total + count > limit) throw ImportFailure(R.string.error_file_too_large, R.string.error_file_too_large_info)
                        if (count > 0 && free(directory) < FOREIGN_STORAGE_RESERVE + count) {
                            throw ImportFailure(R.string.error_file_storage, R.string.error_file_storage_info)
                        }
                        target.write(block, 0, count)
                        total += count
                        count = if (ended) -1 else source.read(block)
                    }
                }
            }
            val detected = probe(head, total)
            val extension = when {
                // A valid Part 21 signature always goes through the isolated service.
                detected == ".step" -> known?.takeIf { it in STEP_EXTENSIONS } ?: ".step"
                known in STEP_EXTENSIONS -> throw InvalidStepFileException()
                detected == PRIVATE_STEP -> throw UnsupportedFileException(name)
                known == null && detected == null && hasStepType(context, uri) -> throw InvalidStepFileException()
                total == 0L -> throw IOException("The file is empty")
                else -> fromName ?: detected ?: typed ?: throw UnsupportedFileException(name)
            }
            val finalName = if (extension == fromName) name else name + extension
            val file = File(directory, finalName)
            if (!raw.renameTo(file)) throw IOException("Cannot rename the imported file")
            return ImportedFile(file, finalName)
        } catch (e: Throwable) {
            directory.deleteRecursively()
            throw e
        }
    }

    /**
     * Opens the document. Where Android does not let the app read it, the system's own words are of
     * no use to the user: the answer says what the matter is and how the file can be opened instead.
     */
    private fun open(context: Context, uri: Uri): InputStream {
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: SecurityException) {
            // a link that came without the permission to read it, or whose permission has ended
            throw noAccess()
        } catch (e: FileNotFoundException) {
            // The path of a file in the shared storage, as older file managers hand it over. Android
            // shows such a file to no app without a special permission, for which this app does not ask.
            if (uri.scheme == ContentResolver.SCHEME_FILE && uri.path?.let { File(it).canRead() } != true) throw noAccess()
            throw e
        }
        return stream ?: throw IOException("Cannot open $uri")
    }

    private fun noAccess() = ImportFailure(R.string.error_file_access, R.string.error_file_access_info)

    /**
     * True for a 3MF file that holds the finished G-code of a print ("….gcode.3mf") as slicers
     * export it for the printer. Such a file has no models in it that could be sliced again.
     */
    fun isPrintFile(file: File): Boolean {
        if (!file.name.lowercase().endsWith(".3mf")) return false
        return try {
            ZipFile(file).use { zip -> zip.entries().asSequence().any { PRINT_ENTRY.matches(it.name) } }
        } catch (e: IOException) {
            false
        }
    }

    private val PRINT_ENTRY = Regex("""Metadata/plate_\d+\.gcode""", RegexOption.IGNORE_CASE)

    /** Removes copies that an earlier run of the app left behind. */
    fun clearCache(context: Context) {
        File(context.cacheDir, "import").deleteRecursively()
        // A process killed during a preview cannot run its normal FTPS cleanup.
        File(context.cacheDir, "dashboard").deleteRecursively()
    }

    private fun displayName(context: Context, uri: Uri): String {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (column >= 0) cursor.getString(column)?.takeIf { it.isNotBlank() }?.let { return it }
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "model"
    }

    internal fun sanitize(name: String): String {
        val cleaned = name.substringAfterLast('/').substringAfterLast('\\')
            .map { c -> if (c.isISOControl() || c in "<>:\"|?*") '_' else c }
            .joinToString("").trim().trimStart('.')
        return fitting(cleaned.takeLast(120)).ifEmpty { "model" }
    }

    /**
     * The end of [name] that a file system takes as the name of a file. It counts the bytes of the
     * name in UTF-8 and takes 255 of them, and 120 signs of Chinese, Japanese, Korean, Thai or Hindi
     * are 360. The end is kept because the extension is there; the limit leaves room for one that is
     * added, and no sign is cut in two.
     */
    private fun fitting(name: String): String {
        var bytes = 0
        var start = name.length
        while (start > 0) {
            val sign = name.codePointBefore(start)
            bytes += when {
                sign < 0x80 -> 1
                sign < 0x800 -> 2
                sign < 0x10000 -> 3
                else -> 4
            }
            if (bytes > NAME_BYTES) break
            start -= Character.charCount(sign)
        }
        return name.substring(start)
    }

    /** The extension that the type of a content source names, for a format that its content cannot be recognised by. */
    private fun typedExtension(context: Context, uri: Uri): String? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return if (type?.substringBefore(';')?.trim()?.lowercase() == "model/obj") ".obj" else null
    }

    /** MIME is only a hint for the error message. It cannot make arbitrary bytes a STEP file. */
    private fun hasStepType(context: Context, uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return type?.substringBefore(';')?.trim()?.lowercase() in STEP_TYPES
    }

    /**
     * What the first bytes of a longer file say about the rest: the size up to which it can still be
     * a model. A file that they rule out is refused here, before the rest is copied, with the words
     * that it would get afterwards.
     */
    private fun mostBytes(context: Context, uri: Uri, name: String, known: String?, head: ByteArray, limit: Long): Long {
        val start = probe(head, UNKNOWN)
        when {
            start == ".step" -> return Long.MAX_VALUE
            known in STEP_EXTENSIONS -> throw InvalidStepFileException()
            start == PRIVATE_STEP -> throw UnsupportedFileException(name)
            known != null || start != null -> return Long.MAX_VALUE
        }
        // Neither the name nor the beginning is that of a model. Only a binary STL is left, and its
        // head says how long it is: a file of another length is none, and a longer one is not opened.
        val stl = binaryStlBytes(head)
        val stated = statedSize(context, uri)
        if (stl > limit || (stated > 0 && stated != stl)) throw noModel(context, uri, name)
        return stl
    }

    /** A source that claims a STEP type gets the answer for a damaged STEP file, any other the one for an unknown type. */
    private fun noModel(context: Context, uri: Uri, name: String): IOException =
        if (hasStepType(context, uri)) InvalidStepFileException() else UnsupportedFileException(name)

    /** The size that the source itself gives for the document, or [UNKNOWN]; a source that does not know it may also say 0. */
    private fun statedSize(context: Context, uri: Uri): Long = when (uri.scheme) {
        ContentResolver.SCHEME_FILE -> uri.path?.let { File(it) }?.takeIf { it.isFile }?.length() ?: UNKNOWN
        ContentResolver.SCHEME_CONTENT -> runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && cursor.moveToFirst() && !cursor.isNull(column)) cursor.getLong(column) else null
            }
        }.getOrNull() ?: UNKNOWN
        else -> UNKNOWN
    }

    /** Reads until [buffer] holds [count] bytes or the stream has ended, and returns how many it holds. */
    private fun fill(source: InputStream, buffer: ByteArray, count: Int): Int {
        var filled = 0
        while (filled < count) {
            val read = source.read(buffer, filled, count - filled)
            if (read < 0) break
            filled += read
        }
        return filled
    }

    internal fun sniff(file: File): String? {
        val head = ByteArray(HEAD_BYTES)
        val read = file.inputStream().use { fill(it, head, head.size) }
        return probe(head.copyOf(read), file.length())?.takeUnless { it == PRIVATE_STEP }
    }

    /** A binary STL is 80 bytes of anything, the number of its triangles and 50 bytes for each of them. */
    private fun binaryStlBytes(head: ByteArray): Long {
        if (head.size < 84) return UNKNOWN
        val triangles = (head[80].toLong() and 0xFF) or ((head[81].toLong() and 0xFF) shl 8) or
            ((head[82].toLong() and 0xFF) shl 16) or ((head[83].toLong() and 0xFF) shl 24)
        return 84 + triangles * 50
    }

    /**
     * 3MF is ZIP, STEP starts with the Part 21 signature, STL is text or has a fixed binary layout.
     * @param head the first bytes of the file, [HEAD_BYTES] of them unless it is shorter
     * @param length the size of the whole file, or [UNKNOWN] as long as only its head has been read
     */
    private fun probe(head: ByteArray, length: Long): String? {
        if (head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2].toInt() == 3 && head[3].toInt() == 4) return ".3mf"
        val text = String(head, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if (text.startsWith("SLICYSTP")) return PRIVATE_STEP
        if (text.startsWith("ISO-10303-21;")) return ".step"
        if (head.size >= 84 && length == binaryStlBytes(head)) return ".stl"
        if (text.startsWith("solid", ignoreCase = true) && text.contains("facet", ignoreCase = true)) return ".stl"
        return null
    }
}
