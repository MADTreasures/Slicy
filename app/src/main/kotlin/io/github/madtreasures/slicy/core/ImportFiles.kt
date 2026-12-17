package io.github.madtreasures.slicy.core

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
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

object ImportFiles {
    private val STEP_TYPES = setOf("model/step", "application/step", "application/x-step", "application/p21")
    private val EXTENSIONS = listOf(".3mf", ".stl", ".obj") + STEP_EXTENSIONS
    private const val PRIVATE_STEP = ".slicystep"

    /**
     * Copies the document behind [uri] into the cache. The engine tells the file types apart by
     * the name, so a missing or unknown extension is derived from the content.
     */
    @Throws(IOException::class)
    fun copyToCache(context: Context, uri: Uri): ImportedFile {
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
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open $uri")
            input.use { source -> raw.outputStream().use { source.copyTo(it, 256 * 1024) } }
            val known = EXTENSIONS.firstOrNull { name.endsWith(it, ignoreCase = true) }
            val detected = probe(raw)
            val extension = when {
                // A valid Part 21 signature always goes through the isolated service.
                detected == ".step" -> known?.takeIf { it in STEP_EXTENSIONS } ?: ".step"
                known in STEP_EXTENSIONS -> throw InvalidStepFileException()
                detected == PRIVATE_STEP -> throw UnsupportedFileException(name)
                known == null && detected == null && hasStepType(context, uri) -> throw InvalidStepFileException()
                raw.length() == 0L -> throw IOException("The file is empty")
                else -> known ?: detected ?: throw UnsupportedFileException(name)
            }
            val finalName = if (extension == known) name else name + extension
            val file = File(directory, finalName)
            if (!raw.renameTo(file)) throw IOException("Cannot rename the imported file")
            return ImportedFile(file, finalName)
        } catch (e: Throwable) {
            directory.deleteRecursively()
            throw e
        }
    }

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
        return cleaned.takeLast(120).ifEmpty { "model" }
    }

    /** MIME is only a hint for the error message. It cannot make arbitrary bytes a STEP file. */
    private fun hasStepType(context: Context, uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return type?.substringBefore(';')?.trim()?.lowercase() in STEP_TYPES
    }

    internal fun sniff(file: File): String? = probe(file)?.takeUnless { it == PRIVATE_STEP }

    /** 3MF is ZIP, STEP starts with the Part 21 signature, STL is text or has a fixed binary layout. */
    private fun probe(file: File): String? {
        val head = ByteArray(512)
        val read = file.inputStream().use { it.read(head) }
        if (read >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2].toInt() == 3 && head[3].toInt() == 4) return ".3mf"
        val text = String(head, 0, maxOf(read, 0), Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if (text.startsWith("SLICYSTP")) return PRIVATE_STEP
        if (text.startsWith("ISO-10303-21;")) return ".step"
        if (read >= 84) {
            val triangles = (head[80].toLong() and 0xFF) or ((head[81].toLong() and 0xFF) shl 8) or
                ((head[82].toLong() and 0xFF) shl 16) or ((head[83].toLong() and 0xFF) shl 24)
            if (file.length() == 84 + triangles * 50) return ".stl"
        }
        if (text.startsWith("solid", ignoreCase = true) && text.contains("facet", ignoreCase = true)) return ".stl"
        return null
    }
}
