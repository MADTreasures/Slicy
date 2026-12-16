package io.github.madtreasures.slicy.engine

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Removes the work directories of the tests. The data directories of the engine and of slicy_cli hold links to shared
 * data (data/system points to the printer profiles that every test and build uses), so nothing here ever follows a
 * link: all links are deleted as links first, then regular files and the directories that are empty then. Anything
 * else stays where it is and is reported.
 */
object TestFiles {
    private val NO_FOLLOW = arrayOf(LinkOption.NOFOLLOW_LINKS)

    /**
     * Removes [root], a directory that a test created for itself (its name starts with "slicy-"). Returns the paths
     * that could not be removed (empty when everything is gone); does not throw.
     */
    fun removeWorkDirectory(root: Path): List<Path> {
        val left = mutableListOf<Path>()
        val attributes = attributes(root) ?: return left
        if (!attributes.isDirectory || !root.fileName.toString().startsWith("slicy-")) {
            // a link or anything that is not a test directory: not touched
            println("[test files] not removed (not a test directory): $root")
            return listOf(root)
        }
        // a link can only lead out of the tree; once all are gone, the rest lies inside it
        removeLinks(root, left)
        removeFilesAndDirectories(root, left)
        if (left.isEmpty()) println("[test files] removed $root")
        for (path in left) println("[test files] not removed: $path")
        return left
    }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, *NO_FOLLOW)
    } catch (e: IOException) {
        null
    }

    private fun entries(directory: Path, left: MutableList<Path>): List<Path> = try {
        Files.newDirectoryStream(directory).use { it.toList() }
    } catch (e: IOException) {
        left.add(directory)
        emptyList()
    }

    private fun delete(path: Path, left: MutableList<Path>) {
        try {
            Files.delete(path)
        } catch (e: IOException) {
            left.add(path)
        }
    }

    private fun removeLinks(directory: Path, left: MutableList<Path>) {
        for (entry in entries(directory, left)) {
            val attributes = attributes(entry) ?: continue
            when {
                // Files.delete removes the link itself, never what it points to
                attributes.isSymbolicLink -> delete(entry, left)
                // without NOFOLLOW_LINKS a link to a directory would count as one; here it cannot
                attributes.isDirectory -> removeLinks(entry, left)
            }
        }
    }

    private fun removeFilesAndDirectories(directory: Path, left: MutableList<Path>) {
        for (entry in entries(directory, left)) {
            val attributes = attributes(entry) ?: continue
            when {
                attributes.isSymbolicLink -> left.add(entry) // one that came up after the first pass: not followed
                attributes.isRegularFile -> delete(entry, left)
                attributes.isDirectory -> removeFilesAndDirectories(entry, left)
                else -> left.add(entry)
            }
        }
        // removes the directory only when it is empty (a non-empty one fails and stays)
        if (left.none { it.startsWith(directory) }) delete(directory, left)
    }
}
