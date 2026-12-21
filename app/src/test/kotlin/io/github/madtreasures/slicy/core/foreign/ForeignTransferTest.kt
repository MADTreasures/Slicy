package io.github.madtreasures.slicy.core.foreign

import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterSession
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ForeignTransferTest {
    @get:Rule val folder = TemporaryFolder()

    private val job = ForeignJob("p", "serial", "17", "New part", "Metadata/plate_1.gcode", 1)

    @Test
    fun onlyCurrentNamesCanSelectFilesAndAnInnerPlateIsNeverAStandaloneJob() {
        val paths = foreignCandidates(job)
        assertEquals("/cache/New part.gcode.3mf", paths.first())
        assertTrue("/New_part.3mf" in paths)
        assertTrue("/data/Metadata/New part.gcode.3mf" in paths)
        assertTrue(paths.all { it.endsWith(".3mf") && !it.contains("plate_") })
        val next = job.copy(name = "Reused task", gcodeFile = "C:\\Metadata\\PLATE_2.GCODE", plate = 2)
        assertTrue(foreignCandidates(next).all { "New" !in it && "PLATE" !in it && it.endsWith(".3mf") })
        assertTrue(foreignCandidates(next.copy(name = "")).isEmpty())
    }

    @Test
    fun explicitPlainNamesComeFirstButANameAlonePrefersAnArchive() {
        val plain = foreignCandidates(job.copy(gcodeFile = "/sdcard/New part.GCODE"))
        assertEquals("/cache/New part.GCODE", plain.first())
        assertTrue("/New_part.GCODE" in plain)
        assertTrue(plain.indexOf("/New_part.GCODE") < plain.indexOf("/cache/New part.gcode.3mf"))
        val inferred = foreignCandidates(job.copy(gcodeFile = ""))
        assertEquals("/cache/New part.gcode.3mf", inferred.first())
        assertTrue("/New part.gcode" in inferred)
        assertFalse(foreignCandidates(job.copy(gcodeFile = "a.gcode", plate = 2)).any { it.endsWith(".gcode") })
    }

    @Test
    fun reportedPathsCannotSetTheDirectoryOrInjectFtpCommands() {
        val paths = foreignCandidates(job.copy(name = "../../../../folder/first", gcodeFile = "C:\\tmp\\second.gcode"))
        // the last part of a title with separators would be the name of another file
        assertFalse("/first.gcode.3mf" in paths)
        assertTrue("/second.gcode" in paths)
        assertTrue(paths.none { ".." in it || "folder" in it || "tmp" in it || '\\' in it })
        for (bad in listOf("..", ".", "x\r\nDELE name", "file\u0000.gcode", "a".repeat(201))) {
            assertTrue(foreignCandidates(job.copy(name = bad, gcodeFile = bad)).isEmpty())
        }
    }

    @Test
    fun aTitleIsLookedForUnderTheNameThePrinterGivesItsFile() {
        fun titled(name: String) = foreignCandidates(job.copy(name = name))
        val hare = titled("Hase / Osterhase")
        assertEquals("/cache/Hase 2f Osterhase.gcode.3mf", hare.first())
        assertTrue(hare.none { it.endsWith("/Osterhase.gcode.3mf") || it.endsWith("/Osterhase.3mf") || it.endsWith("/ Osterhase.gcode.3mf") })
        assertTrue("/cache/Vase3a twisted.gcode.3mf" in titled("Vase: twisted"))
        assertTrue("/cache/a5cb.3mf" in titled("a\\b"))
        assertTrue("/cache/Was3f 2aWow2a 22Ja22 3c13e 7c.gcode.3mf" in titled("Was? *Wow* \"Ja\" <1> |"))
        assertTrue("/cache/Tom & Jerry.gcode.3mf" in titled("Tom &amp; Jerry"))
        assertTrue("/cache/R&D 2f 2026.gcode.3mf" in titled("R&amp;D &#47; 2026"))
        assertTrue("/cache/&lt;1&gt;.gcode.3mf" in titled("&amp;lt;1&amp;gt;"))
        // whatever the title, each candidate is one name in one of the printer's directories
        val directories = listOf("/", "/cache/", "/model/", "/data/", "/data/Metadata/")
        for (title in listOf("Hase / Osterhase", "../../x", "..\\x", "&#47;..&#47;x", "a&#10;DELE b", ". / .", "&#0;")) {
            for (path in titled(title)) {
                val leaf = path.removePrefix(directories.filter { path.startsWith(it) }.maxBy { it.length })
                assertTrue(path, leaf.isNotEmpty() && '/' !in leaf && '\\' !in leaf && !leaf.startsWith(".") && leaf.none { it.isISOControl() })
            }
        }
        assertTrue(titled("../../x").isEmpty())
    }

    @Test
    fun newestKnownCopyWinsOtherwiseTheCacheWinsAndExplicitPlainFilesKeepPriority() {
        val cache = "/cache/New part.3mf" to 1024L
        val root = "/New part.3mf" to 1220L
        val plain = "/New part.gcode" to 3000L
        val both = listOf(cache, root)
        assertNull(preferredForeign(emptyList()) { error("no file") })
        assertEquals(root, preferredForeign(both) { mapOf("New part.3mf" to if (it == "/") 200L else 100L) })
        assertEquals(cache, preferredForeign(both) { mapOf("New part.3mf" to if (it == "/") 100L else 200L) })
        assertEquals(cache, preferredForeign(both) { if (it == "/") mapOf("New part.3mf" to 300L) else emptyMap() })
        assertEquals(cache, preferredForeign(both) { mapOf("New part.3mf" to 300L) })
        assertEquals(plain, preferredForeign(listOf(plain) + both) { error("only one plain file") })
    }

    private fun rejected(
        total: Long?,
        received: Long = 0,
        free: Long = Long.MAX_VALUE,
        approved: Boolean = false,
    ): ForeignFailure = assertThrows(ForeignFailure::class.java) { foreignProgress(received, total, free, approved) }

    @Test
    fun theLimitAppliesBeforeDownloadingAndWhileCountingUnknownOrUnderstatedSizes() {
        val automatic = 200L * 1024 * 1024
        val maximum = 1024L * 1024 * 1024
        assertEquals(0, foreignProgress(0, automatic, Long.MAX_VALUE, false))
        assertEquals(-1, foreignProgress(automatic, null, Long.MAX_VALUE, false))
        val known = rejected(automatic + 1)
        assertEquals(ForeignProblem.CONFIRM, known.problem)
        assertEquals(automatic + 1, known.bytes)
        for (total in listOf(null, 100L)) {
            val unknown = rejected(total, automatic + 1)
            assertEquals(ForeignProblem.CONFIRM, unknown.problem)
            assertEquals(0L, unknown.bytes)
        }
        assertEquals(50, foreignProgress(maximum / 2, maximum, Long.MAX_VALUE, true))
        assertEquals(ForeignProblem.TOO_LARGE, rejected(maximum + 1, approved = true).problem)
        assertEquals(ForeignProblem.TOO_LARGE, rejected(null, maximum + 1, approved = true).problem)
        assertEquals(ForeignProblem.TOO_LARGE, rejected(Long.MAX_VALUE).problem)
    }

    @Test
    fun freeSpaceIsForTheRemainingBytesAndAReserve() {
        val reserve = 16L * 1024 * 1024
        assertEquals(0, foreignProgress(0, 1000, reserve + 1000, false))
        assertEquals(80, foreignProgress(800, 1000, reserve + 200, false))
        assertEquals(ForeignProblem.STORAGE, rejected(1000, free = reserve + 999).problem)
        assertEquals(ForeignProblem.STORAGE, rejected(1000, received = 800, free = reserve + 199).problem)
        assertEquals(ForeignProblem.STORAGE, rejected(null, received = 800, free = reserve - 1).problem)
        // 100 % is published only after the successful file-server response.
        assertEquals(99, foreignProgress(1000, 1000, reserve, false))
    }

    @Test
    fun anOfflineSessionCannotEvenCreateATemporaryFile() {
        val directory = File(folder.root, "dashboard")
        val session = PrinterSession(PrinterEndpoint("192.168.1.1", job.serial, "example"))
        val failure = assertThrows(ForeignFailure::class.java) {
            runBlocking { fetchForeign(session, job, directory, approved = false) { error("no transfer") } }
        }
        assertEquals(ForeignProblem.TRANSFER, failure.problem)
        assertFalse(directory.exists())
    }
}
