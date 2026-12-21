package io.github.madtreasures.slicy.core

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Writing to a document that the user picked in the system's file dialog. */
object ExportFiles {
    /**
     * Makes [file] the whole content of the document behind [uri]. The file dialog may hand back
     * a document that exists (the user tapped it to save over it), and nothing of what it held
     * may stay: a print file is an archive that is read from its end, so the rest of a longer
     * old file behind a shorter new one makes it unreadable, or makes it the old job.
     */
    @Throws(IOException::class)
    fun replace(resolver: ContentResolver, uri: Uri, file: File) {
        // The print file is opened first: opening the document empties it, which a missing print file must not cause.
        file.inputStream().use { input ->
            // From Android 10 on the mode "w" leaves the old content where it is; only "wt" empties the document first.
            val output = try {
                resolver.openOutputStream(uri, "wt")
            } catch (e: Exception) {
                // A provider that knows no "wt" has "w" for replacing a document.
                resolver.openOutputStream(uri, "w")
            } ?: throw IOException("Cannot open $uri")
            output.use { out ->
                input.copyTo(out, 256 * 1024)
                // Whatever the provider made of the mode, a plain file ends where the copy ends.
                // (What is no plain file, like the pipe of a provider that uploads, cannot be cut and has no old end.)
                if (out is FileOutputStream) runCatching { out.channel.let { it.truncate(it.position()) } }
            }
        }
    }
}
