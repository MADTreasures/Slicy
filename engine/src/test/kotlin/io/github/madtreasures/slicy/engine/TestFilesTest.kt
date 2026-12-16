package io.github.madtreasures.slicy.engine

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The removal of the work directories never reaches through a link (needs no engine). */
class TestFilesTest {
    private lateinit var shared: Path

    /** Stands in for the shared profiles: a directory with files that a work directory links to. */
    @Before
    fun makeShared() {
        shared = Files.createTempDirectory("slicy-shared-test")
        Files.createDirectories(shared.resolve("BBL/machine"))
        Files.writeString(shared.resolve("BBL.json"), "vendor")
        Files.writeString(shared.resolve("BBL/machine/printer.json"), "printer")
    }

    @After
    fun removeShared() {
        // holds no links: removed like a work directory
        assertEquals(emptyList<Path>(), TestFiles.removeWorkDirectory(shared))
    }

    private fun sharedFiles(): List<String> =
        Files.walk(shared).use { paths -> paths.filter { Files.isRegularFile(it) }.map { shared.relativize(it).toString() }.sorted().toList() }

    @Test
    fun linksAreRemovedAsLinksAndTheirTargetsStay() {
        val work = Files.createTempDirectory("slicy-files-test")
        Files.createDirectories(work.resolve("data/user/default"))
        Files.writeString(work.resolve("data/user/default/settings.json"), "{}")
        Files.writeString(work.resolve("cube.stl"), "solid")
        // what the engine and slicy_cli make: a link to the shared directory in each data directory
        Files.createSymbolicLink(work.resolve("data/system"), shared)
        Files.createDirectories(work.resolve("cli-data"))
        Files.createSymbolicLink(work.resolve("cli-data/system"), shared)
        // a link to a file, a link into a subdirectory and a dangling link
        Files.createSymbolicLink(work.resolve("data/vendor.json"), shared.resolve("BBL.json"))
        Files.createSymbolicLink(work.resolve("data/user/machine"), shared.resolve("BBL/machine"))
        Files.createSymbolicLink(work.resolve("gone"), work.resolve("nothing-there"))
        val before = sharedFiles()

        assertEquals(emptyList<Path>(), TestFiles.removeWorkDirectory(work))
        assertFalse(Files.exists(work, LinkOption.NOFOLLOW_LINKS))
        assertEquals(before, sharedFiles())
        assertEquals("printer", Files.readString(shared.resolve("BBL/machine/printer.json")))
        assertEquals("vendor", Files.readString(shared.resolve("BBL.json")))
    }

    @Test
    fun aLinkGivenAsTheDirectoryIsNotFollowed() {
        val base = Files.createTempDirectory("slicy-files-test")
        val link = Files.createSymbolicLink(base.resolve("slicy-link"), shared)
        val before = sharedFiles()

        assertEquals(listOf(link), TestFiles.removeWorkDirectory(link))
        assertTrue(Files.isSymbolicLink(link))
        assertEquals(before, sharedFiles())
        assertEquals(emptyList<Path>(), TestFiles.removeWorkDirectory(base))
        assertEquals(before, sharedFiles())
    }

    @Test
    fun onlyTestDirectoriesAreRemoved() {
        val base = Files.createTempDirectory("slicy-files-test")
        val other = Files.createDirectories(base.resolve("profiles"))
        Files.writeString(other.resolve("a.json"), "a")

        assertEquals(listOf(other), TestFiles.removeWorkDirectory(other))
        assertEquals("a", Files.readString(other.resolve("a.json")))
        assertEquals(emptyList<Path>(), TestFiles.removeWorkDirectory(base))
        assertFalse(Files.exists(base, LinkOption.NOFOLLOW_LINKS))
    }
}
