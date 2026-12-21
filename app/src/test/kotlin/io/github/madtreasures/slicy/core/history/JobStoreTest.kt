package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.printerlink.PrinterStatus
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The store of the history: order, limits, and what a crash or a broken file leaves behind. */
class JobStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val random = Random(11)

    private val root: File get() = File(folder.root, "history")

    private fun record(id: String, sentAt: Long, plate: Int = 1, serial: String = "094TEST000000001") = JobRecord(
        id = id,
        name = "Teil $id",
        sentAt = sentAt,
        printer = JobPrinter("p1", "Werkstatt", "O1D", serial),
        plate = plate,
        estimate = JobEstimate(
            timeSeconds = 3720,
            weightGrams = 12.5,
            lengthMeters = 4.1,
            layers = 120,
            height = 24.0,
            filaments = listOf(
                JobFilamentUse(0, "Bambu PLA Basic @BBL H2D", "PLA", "GFA00", "#22E57A", 1, 10.0, 3.3),
                JobFilamentUse(2, "Bambu PETG HF @BBL H2D", "PETG", "GFG02", "#FFFFFF", 2, 2.5, 0.8),
            ),
            filamentCount = 3,
            printerModelId = "O1D",
            printerModelName = "Bambu Lab H2D",
            nozzleDiameter = 0.4,
            fileSize = 2048,
        ),
        fileName = "Teil $id.gcode.3mf",
        jobId = "4711$id",
    )

    private val picture = "PNG picture of a plate".toByteArray()

    private companion object {
        /** the bytes of a snapshot of nothing: magic, version, counts, bed and checksum */
        const val SMALLEST_SNAPSHOT = 72
    }

    /** A print file as the slicer writes it: a zip with the plate's picture and its G-code. */
    private fun printFile(name: String, plate: Int = 1, picture: ByteArray? = this.picture, gcode: Int = 2000): File {
        val file = File(folder.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            if (picture != null) {
                zip.putNextEntry(ZipEntry("Metadata/plate_$plate.png"))
                zip.write(picture)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("Metadata/plate_$plate.gcode"))
            zip.write(random.nextBytes(gcode))
            zip.closeEntry()
        }
        return file
    }

    /** A file of exactly [bytes] bytes (not a zip: it has no picture). */
    private fun blob(name: String, bytes: Int): File = File(folder.root, name).also { it.writeBytes(random.nextBytes(bytes)) }

    /**
     * The content of a snapshot file of [bytes] bytes: it starts as a snapshot does, which is what the
     * store looks at; the rest is filler.
     */
    private fun snapshotBytes(bytes: Int): ByteArray {
        require(bytes >= SMALLEST_SNAPSHOT) { "a snapshot has at least $SMALLEST_SNAPSHOT bytes" }
        return ByteArray(bytes) { 1 }.also { "SLSN".toByteArray().copyInto(it); it[4] = 1; it[5] = 0 }
    }

    private fun JobStore.add(record: JobRecord, file: File? = null, snapshotBytes: Int? = null, earlier: JobEntry? = null): List<JobEntry> {
        val staged = begin(record.id, file, earlier)
        val snapshot = snapshotBytes?.let { bytes -> { target: File -> target.writeBytes(snapshotBytes(bytes)) } }
        return complete(staged, record, snapshot)
    }

    private fun ids(jobs: List<JobEntry>) = jobs.map { it.record.id }

    @Test
    fun jobsAreKeptNewestFirstAndReadBackAfterARestart() {
        val store = JobStore(root)
        assertEquals(emptyList<JobEntry>(), store.load())
        store.add(record("b", sentAt = 2_000), printFile("b.gcode.3mf"), snapshotBytes = 100)
        store.add(record("a", sentAt = 1_000), printFile("a.gcode.3mf"))
        store.add(record("c", sentAt = 3_000, plate = 2), printFile("c.gcode.3mf", plate = 2), snapshotBytes = 80)
        // the same time: the later id first
        store.add(record("d", sentAt = 3_000))
        assertEquals(listOf("d", "c", "b", "a"), ids(store.jobs))

        val again = JobStore(root).load()
        assertEquals(listOf("d", "c", "b", "a"), ids(again))
        assertEquals(store.jobs.map { it.record }, again.map { it.record })
        val b = again.first { it.record.id == "b" }
        assertArrayEquals(picture, b.thumbnail!!.readBytes())
        assertEquals(File(File(root, "b"), JobStore.PRINT_FILE), b.printFile)
        assertEquals(100L, b.snapshot!!.length())
        assertNull(again.first { it.record.id == "a" }.snapshot)
        // plate 2 of its print file: its picture is that of plate 2
        assertNotNull(again.first { it.record.id == "c" }.thumbnail)
        val d = again.first { it.record.id == "d" }
        assertNull(d.thumbnail)
        assertNull(d.printFile)
        // nothing else is left in the folder
        assertEquals(setOf("a", "b", "c", "d"), root.list()!!.toSet())
    }

    @Test
    fun theLimitsAreThoseThatTheReadmeNames() {
        val limits = JobStore.Limits()
        assertEquals(200, limits.records)
        assertEquals(5, limits.printFiles)
        assertEquals(500L * 1024 * 1024, limits.printFileBytes)
        assertEquals(300L * 1024 * 1024, limits.snapshotBytes)
    }

    @Test
    fun printFilesAreKeptForTheNewestFiveJobsOnly() {
        val store = JobStore(root)
        store.load()
        for (i in 1..7) store.add(record("job$i", sentAt = i * 1000L), printFile("job$i.gcode.3mf"), snapshotBytes = 80)
        val jobs = store.jobs
        assertEquals(7, jobs.size)
        assertEquals(listOf(true, true, true, true, true, false, false), jobs.map { it.printFile != null })
        assertFalse(File(File(root, "job2"), JobStore.PRINT_FILE).exists())
        assertFalse(File(File(root, "job1"), JobStore.PRINT_FILE).exists())
        // the records keep their pictures and snapshots
        assertTrue(jobs.all { it.thumbnail != null && it.snapshot != null })
        assertEquals(jobs.map { it.printFile != null }, JobStore(root).load().map { it.printFile != null })
    }

    @Test
    fun printFilesAreKeptWithinTheirBytesAndOlderOnesGoFirst() {
        val store = JobStore(root, JobStore.Limits(printFileBytes = 1_000))
        store.load()
        store.add(record("a", 1_000), blob("a", 100))
        store.add(record("b", 2_000), blob("b", 400))
        store.add(record("c", 3_000), blob("c", 400))
        assertEquals(listOf(true, true, true), store.jobs.map { it.printFile != null })
        // 400 more would be 1300 bytes: the file of the oldest job that does not fit goes, and all older ones with it
        store.add(record("d", 4_000), blob("d", 400))
        assertEquals(listOf("d", "c", "b", "a"), ids(store.jobs))
        assertEquals(listOf(true, true, false, false), store.jobs.map { it.printFile != null })
        // a file larger than all the room is not even taken
        store.add(record("e", 5_000), blob("e", 1_001))
        assertNull(store.jobs.first().printFile)
        assertFalse(File(File(root, "e"), JobStore.PRINT_FILE).exists())
    }

    @Test
    fun snapshotsAreDroppedOldestFirstBeyondTheirCap() {
        val store = JobStore(root, JobStore.Limits(snapshotBytes = 1_000))
        store.load()
        store.add(record("a", 1_000), printFile("a"), snapshotBytes = 300)
        store.add(record("b", 2_000), printFile("b"), snapshotBytes = 300)
        store.add(record("c", 3_000), printFile("c"), snapshotBytes = 300)
        assertEquals(listOf(true, true, true), store.jobs.map { it.snapshot != null })
        store.add(record("d", 4_000), printFile("d"), snapshotBytes = 300)
        assertEquals(listOf(true, true, true, false), store.jobs.map { it.snapshot != null })
        assertFalse(File(File(root, "a"), JobStore.SNAPSHOT).exists())
        // the job without its snapshot keeps its record and its picture
        val a = store.jobs.last()
        assertEquals("a", a.record.id)
        assertNotNull(a.thumbnail)
        store.add(record("e", 5_000), printFile("e"), snapshotBytes = 600)
        assertEquals(listOf(true, true, false, false, false), store.jobs.map { it.snapshot != null })
    }

    @Test
    fun recordsBeyondTheLimitAreRemovedWithTheirFiles() {
        val store = JobStore(root, JobStore.Limits(records = 3))
        store.load()
        for (i in 1..5) store.add(record("job$i", sentAt = i * 1000L), printFile("job$i"), snapshotBytes = 80)
        assertEquals(listOf("job5", "job4", "job3"), ids(store.jobs))
        assertEquals(setOf("job3", "job4", "job5"), root.list()!!.toSet())
        // a store with a lower limit than before trims what it finds
        assertEquals(listOf("job5"), ids(JobStore(root, JobStore.Limits(records = 1)).load()))
        assertEquals(setOf("job5"), root.list()!!.toSet())
    }

    @Test
    fun brokenRecordsAreSkippedAndLeftWhileWhatACrashLeftIsRemoved() {
        val store = JobStore(root)
        store.load()
        store.add(record("good", 5_000), printFile("good"))
        store.add(record("other", 6_000), printFile("other"))
        fun dir(name: String) = File(root, name).also { it.mkdirs() }
        // a record that is no JSON, one cut short, one of a later version, one of another job, one far too large
        File(dir("garbage"), JobStore.RECORD).writeText("\u0000\u0001 kein JSON")
        val text = record("cut", 1_000).toJson()
        File(dir("cut"), JobStore.RECORD).writeText(text.substring(0, text.length / 2))
        File(dir("later"), JobStore.RECORD).writeText(record("later", 1_000).toJson().replace("\"format\":1", "\"format\":2"))
        printFile("later.gcode.3mf").copyTo(File(root, "later/" + JobStore.PRINT_FILE))
        File(root, "later/" + JobStore.SNAPSHOT).writeBytes(snapshotBytes(200))
        File(dir("moved"), JobStore.RECORD).writeText(record("elsewhere", 1_000).toJson())
        File(dir("huge"), JobStore.RECORD).writeText(record("huge", 1_000).toJson().replace("\"name\":\"Teil huge\"", "\"name\":\"" + "x".repeat(300_000) + "\""))
        // a record without the fields that a record needs
        File(dir("empty-object"), JobStore.RECORD).writeText("{\"format\":1,\"id\":\"empty-object\"}")
        // a folder without a record, a job that was being put together, one that was being removed
        dir("no-record")
        File(dir(".new-0000000007000-1234"), JobStore.PRINT_FILE).writeText("half")
        File(dir(".gone-old"), JobStore.RECORD).writeText(record("old", 1_000).toJson())
        // an update of the record that did not get to its end
        File(File(root, "other"), JobStore.RECORD + ".part").writeText("{\"format\":1,\"id\":\"oth")

        val again = JobStore(root)
        val loaded = again.load()
        assertEquals(listOf("other", "good"), ids(loaded))
        // what cannot be read is left as it is, with its files: it may be of a later version of the app
        val unreadable = setOf("garbage", "cut", "later", "moved", "huge", "empty-object")
        assertEquals(setOf("good", "other") + unreadable, root.list()!!.toSet())
        assertEquals(unreadable.size, again.unreadableCount)
        assertTrue(File(root, "later/" + JobStore.PRINT_FILE).isFile)
        assertEquals(200L, File(root, "later/" + JobStore.SNAPSHOT).length())
        assertFalse(File(File(root, "other"), JobStore.RECORD + ".part").exists())
        assertEquals(record("other", 6_000), loaded.first().record)
        // it does not count against the limits
        val tight = JobStore(root, JobStore.Limits(records = 2, printFiles = 2))
        assertEquals(listOf(true, true), tight.load().map { it.printFile != null })
        assertEquals(setOf("good", "other") + unreadable, root.list()!!.toSet())
        // clearing the history removes it too
        again.clear()
        assertEquals(emptySet<String>(), root.list()!!.toSet())
        assertEquals(0, again.unreadableCount)
    }

    @Test
    fun aRecordIsReplacedWholeOrNotAtAll() {
        val store = JobStore(root)
        store.load()
        val first = record("a", 1_000)
        store.add(first, printFile("a"))
        val file = File(File(root, "a"), JobStore.RECORD)
        try {
            JobStore.writeAtomically(file) { out ->
                out.write("{\"format\":1,".toByteArray())
                throw IOException("the storage is full")
            }
            fail("the error comes through")
        } catch (e: IOException) {
            assertEquals("the storage is full", e.message)
        }
        assertEquals(first, JobRecord.parse(file.readText()))
        assertFalse(File(file.parentFile, file.name + ".part").exists())

        val finished = first.copy(outcome = JobOutcome.FINISHED, outcomeAt = 9_000)
        store.update(finished)
        assertEquals(finished, store.jobs.single().record)
        assertEquals(finished, JobStore(root).load().single().record)
        // a record that is not in the store is not written
        store.update(record("x", 2_000))
        assertFalse(File(root, "x").exists())
    }

    @Test
    fun thePictureOfThePlateIsTakenFromThePrintFile() {
        val store = JobStore(root)
        store.load()
        store.add(record("plate3", 1_000, plate = 3), printFile("p3", plate = 3, picture = "plate 3".toByteArray()))
        assertArrayEquals("plate 3".toByteArray(), store.jobs.single().thumbnail!!.readBytes())
        // a print file without a picture of the plate that was printed
        store.add(record("other-plate", 2_000, plate = 2), printFile("p1", plate = 1))
        assertNull(store.jobs.first().thumbnail)
        assertNotNull(store.jobs.first().printFile)
        // a picture that is far too large for one
        store.add(record("large", 3_000), printFile("large", picture = random.nextBytes(JobStore.MAX_THUMBNAIL_BYTES.toInt() + 1)))
        assertNull(store.jobs.first().thumbnail)
        // a print file that is no zip at all: the job is kept all the same
        store.add(record("nozip", 4_000), blob("nozip", 500))
        assertEquals("nozip", store.jobs.first().record.id)
        assertNull(store.jobs.first().thumbnail)
        assertNotNull(store.jobs.first().printFile)
        assertEquals(listOf("nozip", "large", "other-plate", "plate3"), ids(JobStore(root).load()))
    }

    @Test
    fun thePrintFileIsSecuredWhenTheJobBegins() {
        val store = JobStore(root)
        store.load()
        val source = printFile("plate.gcode.3mf")
        val original = source.readBytes()
        val staged = store.begin("a", source)
        // the next slicing run removes the file and writes a new one to the same place
        source.delete()
        source.writeBytes(random.nextBytes(100))
        store.complete(staged, record("a", 1_000))
        assertArrayEquals(original, store.jobs.single().printFile!!.readBytes())
        assertArrayEquals(picture, store.jobs.single().thumbnail!!.readBytes())
    }

    @Test
    fun aJobThatIsSentAgainTakesOverPictureAndSnapshot() {
        val store = JobStore(root)
        store.load()
        store.add(record("first", 1_000), printFile("first"), snapshotBytes = 96)
        val earlier = store.jobs.single()
        // the stored print file is sent again; its snapshot is not written anew
        store.add(record("again", 2_000), earlier.printFile, earlier = earlier)
        val again = store.jobs.first()
        assertEquals("again", again.record.id)
        assertArrayEquals(picture, again.thumbnail!!.readBytes())
        assertEquals(96L, again.snapshot!!.length())
        assertArrayEquals(earlier.printFile!!.readBytes(), again.printFile!!.readBytes())
        // removing the earlier job leaves the files of the new one
        store.delete("first")
        assertEquals(listOf("again"), ids(store.jobs))
        assertFalse(File(root, "first").exists())
        val reread = JobStore(root).load().single()
        assertArrayEquals(picture, reread.thumbnail!!.readBytes())
        assertEquals(96L, reread.snapshot!!.length())
        assertNotNull(reread.printFile)
    }

    @Test
    fun aSnapshotThatFailsLeavesTheJobWithoutOne() {
        val store = JobStore(root)
        store.load()
        val staged = store.begin("a", printFile("a"))
        store.complete(staged, record("a", 1_000), snapshot = { file ->
            file.writeText("half")
            throw SnapshotException("too large")
        })
        val entry = store.jobs.single()
        assertNull(entry.snapshot)
        assertFalse(File(File(root, "a"), JobStore.SNAPSHOT).exists())
        assertNotNull(entry.thumbnail)
        // one that is not whole, though nothing said so
        store.complete(store.begin("b", printFile("b")), record("b", 2_000), snapshot = { file -> file.writeText("half") })
        assertNull(store.jobs.first().snapshot)
        assertFalse(File(File(root, "b"), JobStore.SNAPSHOT).exists())
        assertEquals(0L, store.jobs.first().record.snapshotBytes)
    }

    @Test
    fun aSnapshotThatIsNotTheOneThatWasWrittenIsNone() {
        val store = JobStore(root)
        store.load()
        store.add(record("a", 1_000), printFile("a"), snapshotBytes = 200)
        assertEquals("the record says how large its snapshot is", 200L, store.jobs.single().record.snapshotBytes)
        val file = File(File(root, "a"), JobStore.SNAPSHOT)
        val whole = file.readBytes()
        assertNotNull(JobStore(root).load().single().snapshot)
        // cut short, empty, or of zeros, as a power cut can leave a file; or another snapshot
        for (content in listOf(whole.copyOf(150), ByteArray(0), ByteArray(200), snapshotBytes(300))) {
            file.writeBytes(content)
            val entry = JobStore(root).load().single()
            assertNull("${content.size} bytes", entry.snapshot)
            // the rest of the job is as it was
            assertNotNull(entry.thumbnail)
            assertNotNull(entry.printFile)
        }
        file.writeBytes(whole)
        assertNotNull(JobStore(root).load().single().snapshot)
    }

    @Test
    fun cancellationAndExpiryEvidenceSurvivesReopeningAndIsOptionalInOldRecords() {
        val old = record("a", 1_000)
        val stored = old.copy(
            outcome = JobOutcome.UNKNOWN, expired = true,
            busyCancelMessages = 3, preparationCancel = JobTracker.TASK_CANCELLED,
        )
        val store = JobStore(root)
        store.load()
        store.add(stored, printFile("a"))
        val restored = JobStore(root).load().single().record
        assertEquals(stored, restored)
        val legacy = old.toJson().replace(
            Regex(""",\s*"(failure_code|busy_cancel_messages|preparation_cancel|expired)":\s*[^,}]+"""), "",
        )
        assertFalse(legacy.contains("preparation_cancel"))
        assertEquals(old, JobRecord.parse(legacy))
        val now = JobTracker.plausibleUntil(old) + 5 * JobTracker.GRACE_MS
        val pause = PrinterStatus(gcodeState = "PAUSE", jobName = old.printerJobName)
        for (id in listOf("", "0", "12345")) {
            assertEquals(restored, JobTracker.next(restored, pause.copy(jobId = id), now, live = false))
        }
        val matching = pause.copy(jobId = old.jobId)
        val resumed = JobTracker.next(restored, matching, now, live = false)
        assertFalse(resumed.expired)
        assertEquals(JobOutcome.PRINTING, resumed.outcome)
        val ended = restored.copy(expired = false)
        assertEquals(ended, JobTracker.next(ended, matching, now, live = false))
    }

    @Test
    fun aRecordReadsBackWithAllThatTheHistoryNotes() {
        val store = JobStore(root)
        store.load()
        store.add(record("a", 1_000), printFile("a"), snapshotBytes = 120)
        val noted = store.jobs.single().record.copy(
            outcome = JobOutcome.CANCELLED,
            outcomeAt = 9_000,
            stopRequestedAt = 8_000,
            idSeen = true,
            cancelSeen = true,
        )
        store.update(noted)
        assertEquals(noted, JobStore(root).load().single().record)
        assertEquals(noted, JobRecord.parse(noted.toJson()))
        // a record without what was added to it later reads with nothing noted
        val plain = JobRecord.parse(
            noted.toJson().replace(Regex(",?\\s*\"(stop_requested_at|id_seen|cancel_seen|snapshot_bytes)\":\\s*[^,}]+"), ""),
        )
        assertEquals(noted.copy(stopRequestedAt = 0, idSeen = false, cancelSeen = false, snapshotBytes = 0), plain)
    }

    @Test
    fun whereNoLinkCanBeMadeTheFilesAreCopied() {
        // as on a phone: apps may not make hard links there
        val store = JobStore(root, link = { _, _ -> throw IOException("not allowed") })
        store.load()
        val source = printFile("plate.gcode.3mf")
        val original = source.readBytes()
        store.add(record("first", 1_000), source, snapshotBytes = 100)
        source.writeBytes(random.nextBytes(100))
        val first = store.jobs.single()
        assertArrayEquals(original, first.printFile!!.readBytes())
        assertEquals("a copy of its own", 1, java.nio.file.Files.getAttribute(first.printFile!!.toPath(), "unix:nlink"))
        // a job sent again copies picture and snapshot of the earlier one as well
        store.add(record("again", 2_000), first.printFile, earlier = first)
        store.delete("first")
        val again = JobStore(root).load().single()
        assertArrayEquals(original, again.printFile!!.readBytes())
        assertArrayEquals(picture, again.thumbnail!!.readBytes())
        assertEquals(100L, again.snapshot!!.length())
        assertEquals(setOf("again"), root.list()!!.toSet())
        assertEquals(setOf(JobStore.RECORD, JobStore.THUMBNAIL, JobStore.PRINT_FILE, JobStore.SNAPSHOT), File(root, "again").list()!!.toSet())
    }

    @Test
    fun aCopyThatFailsHalfwayLeavesNoFileAndTheJobGoesOnWithoutIt() {
        val store = JobStore(
            root,
            link = { _, _ -> throw IOException("not allowed") },
            copy = { input, output ->
                output.write(input.readNBytes(100))
                throw IOException("the storage is full")
            },
        )
        store.load()
        store.add(record("a", 1_000), printFile("a"))
        val entry = store.jobs.single()
        assertNull(entry.printFile)
        assertEquals(setOf(JobStore.RECORD), File(root, "a").list()!!.toSet())
        assertEquals(entry, JobStore(root).load().single())
    }

    @Test
    fun theSnapshotOfAJobSentAgainIsNotWrittenOver() {
        val store = JobStore(root)
        store.load()
        store.add(record("first", 1_000), printFile("first"), snapshotBytes = 100)
        val first = store.jobs.single()
        val before = first.snapshot!!.readBytes()
        // a job that repeats it, but with a snapshot of its own: a file of its own, not the shared one
        store.add(record("second", 2_000), first.printFile, snapshotBytes = 150, earlier = first)
        assertArrayEquals(before, File(File(root, "first"), JobStore.SNAPSHOT).readBytes())
        assertEquals(150L, store.jobs.first().snapshot!!.length())
        assertEquals(listOf(true, true), JobStore(root).load().map { it.snapshot != null })
    }

    @Test
    fun theEarlierJobMayGoWhileTheJobThatRepeatsItIsSent() {
        val store = JobStore(root)
        store.load()
        store.add(record("first", 1_000), printFile("first"), snapshotBytes = 100)
        val first = store.jobs.single()
        val staged = store.begin("again", first.printFile, first)
        // removed (or dropped beyond the limits) while the job is uploaded
        store.delete("first")
        store.complete(staged, record("again", 2_000))
        val again = JobStore(root).load().single()
        assertNotNull(again.printFile)
        assertArrayEquals(picture, again.thumbnail!!.readBytes())
        assertEquals(100L, again.snapshot!!.length())
    }

    @Test
    fun aJobThatIsBeingPutTogetherIsLeftAloneAndOneThatFailsLeavesNothing() {
        val store = JobStore(root)
        store.load()
        val staged = store.begin("busy", printFile("busy"))
        // the history reads its folder again meanwhile
        store.load()
        assertTrue(File(root, ".new-busy").isDirectory)
        store.complete(staged, record("busy", 1_000))
        assertEquals(listOf("busy"), ids(store.jobs))

        val wrong = store.begin("wrong", printFile("wrong"))
        try {
            store.complete(wrong, record("not-the-same", 2_000))
            fail("a record of another job is not taken")
        } catch (e: IllegalArgumentException) {
        }
        assertFalse(File(root, ".new-wrong").exists())
        val abandoned = store.begin("abandoned", printFile("abandoned"))
        store.abandon(abandoned)
        assertFalse(File(root, ".new-abandoned").exists())
        assertEquals(setOf("busy"), root.list()!!.toSet())
    }

    @Test
    fun deleteAndClearRemoveTheJobsWithTheirFiles() {
        val store = JobStore(root)
        store.load()
        for (i in 1..3) store.add(record("job$i", i * 1000L), printFile("job$i"), snapshotBytes = 80)
        store.delete("job2")
        assertEquals(listOf("job3", "job1"), ids(store.jobs))
        assertEquals(setOf("job1", "job3"), root.list()!!.toSet())
        // a job that is not there: nothing happens
        store.delete("job2")
        assertEquals(2, store.jobs.size)
        store.clear()
        assertEquals(emptyList<JobEntry>(), store.jobs)
        assertEquals(emptySet<String>(), root.list()!!.toSet())
        assertEquals(emptyList<JobEntry>(), JobStore(root).load())
    }

    @Test
    fun removingAJobNeverFollowsALink() {
        // something outside the history, and links to it in the folders of jobs
        val outside = File(folder.root, "outside").also { it.mkdirs() }
        val precious = File(outside, "precious.txt").also { it.writeText("stays") }
        fun linkTo(target: File, link: File) = java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath())
        val store = JobStore(root)
        store.load()
        store.add(record("kept", 1_000), printFile("kept"))
        store.add(record("deleted", 2_000), printFile("deleted"))
        linkTo(outside, File(root, "deleted/folder-link"))
        linkTo(precious, File(root, "deleted/file-link"))
        store.delete("deleted")
        assertFalse(File(root, "deleted").exists())
        // a broken job with a link in it, and a link where a job would be: removed at the next start
        File(root, "broken").mkdirs()
        linkTo(outside, File(root, "broken/folder-link"))
        linkTo(outside, File(root, ".gone-old"))
        linkTo(outside, File(root, ".new-old"))
        assertEquals(listOf("kept"), ids(JobStore(root).load()))
        assertEquals(setOf("kept"), root.list()!!.toSet())
        store.clear()
        assertTrue("what the links pointed to is untouched", precious.isFile && precious.readText() == "stays")
        assertEquals(listOf("precious.txt"), outside.list()!!.toList())
    }
}
