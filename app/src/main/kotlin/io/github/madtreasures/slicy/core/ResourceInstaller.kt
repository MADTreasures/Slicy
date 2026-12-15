package io.github.madtreasures.slicy.core

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * The slicing engine reads its printer profiles and translations from ordinary files. They are
 * shipped as one archive in the APK and unpacked into the app's private storage on first start
 * and after an update that changed them.
 */
object ResourceInstaller {
    private const val ARCHIVE = "engine-resources.zip"
    private const val MARKER = ".complete"

    /** @return the directory with the unpacked resources */
    @Throws(IOException::class)
    fun install(context: Context): File {
        val version = context.assets.open("$ARCHIVE.version").bufferedReader().use { it.readText() }
            .filter { it.isLetterOrDigit() }.take(40).ifEmpty { "0" }
        val base = File(context.filesDir, "engine")
        val target = File(base, "resources-$version")
        if (File(target, MARKER).isFile) return target

        base.mkdirs()
        target.deleteRecursively()
        val temp = File(base, "resources-$version.tmp")
        temp.deleteRecursively()
        if (!temp.mkdirs()) throw IOException("Cannot create ${temp.path}")
        val root = temp.canonicalFile
        ZipInputStream(context.assets.open(ARCHIVE).buffered()).use { zip ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(root, entry.name).canonicalFile
                // an entry must not escape the target directory
                if (out != root && !out.path.startsWith(root.path + File.separator)) throw IOException("Bad archive entry: ${entry.name}")
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { target ->
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            target.write(buffer, 0, n)
                        }
                    }
                }
            }
        }
        File(temp, MARKER).writeText(version)
        if (!temp.renameTo(target)) throw IOException("Cannot move the resources into place")
        // older versions are not needed anymore
        base.listFiles()?.forEach { if (it.name.startsWith("resources-") && it != target) it.deleteRecursively() }
        return target
    }
}
