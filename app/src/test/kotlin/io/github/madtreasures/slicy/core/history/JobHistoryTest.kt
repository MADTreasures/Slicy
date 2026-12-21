package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.journey.FakePrinter
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StatusParser
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The history as the app uses it: jobs that are recorded when they start, followed through what the
 * stand-in printer reports, and read and written from several threads at once.
 */
class JobHistoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = AtomicLong(1_750_000_000_000L)
    private val serial = "094TEST000000001"
    private val printer = JobPrinter("p1", "Werkstatt", "O1D", serial)
    private val otherPrinter = JobPrinter("p2", "Keller", "N1", "01P00A000000002")
    private val root: File get() = File(folder.root, "history")

    private fun history(limits: JobStore.Limits = JobStore.Limits()) = JobHistory(root, limits) { clock.get() }

    private fun JobHistory.settled(): HistoryState {
        runBlocking { idle() }
        return state.value
    }

    private fun details(name: String, hours: Long = 1) =
        JobDetails(name, plate = 1, estimate = JobEstimate(timeSeconds = hours * 3600, weightGrams = 7.5, layers = 50, height = 10.0))

    private fun printFile(name: String): File {
        val file = File(folder.root, "$name.gcode.3mf")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("Metadata/plate_1.png"))
            zip.write("picture of $name".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Metadata/plate_1.gcode"))
            zip.write(ByteArray(4096) { it.toByte() })
            zip.closeEntry()
        }
        return file
    }

    private fun JobHistory.send(name: String, to: JobPrinter = printer, hours: Long = 1, jobId: String = "id-$name") =
        recordSent(details(name, hours), to, printFile(name), "$name.gcode.3mf", jobId)

    /** What the stand-in printer reports; without an [id], that of its template. */
    private fun status(state: String, name: String, error: Long = 0, id: String? = null): PrinterStatus =
        StatusParser.parse(FakePrinter.report(state, name, id, error))

    private fun JobHistory.report(
        state: String,
        name: String,
        after: Long = 10_000,
        error: Long = 0,
        serial: String = this@JobHistoryTest.serial,
        id: String? = null,
    ) {
        clock.addAndGet(after)
        onStatus(serial, status(state, name, error, id))
    }

    private fun HistoryState.outcomeOf(name: String) = jobs.single { it.record.name == name }.record.outcome

    private fun HistoryState.outcomes() = jobs.map { it.record.name to it.record.outcome }

    @Test
    fun aJobIsRecordedAndFollowedToItsEnd() {
        val history = history()
        assertEquals(HistoryState(loaded = true, jobs = emptyList()), history.settled())
        val sentAt = clock.get()
        history.send("Halter")
        val entry = history.settled().jobs.single()
        val record = entry.record
        assertEquals("Halter", record.name)
        assertEquals(sentAt, record.sentAt)
        assertEquals(printer, record.printer)
        assertEquals("Halter.gcode.3mf", record.fileName)
        assertEquals("id-Halter", record.jobId)
        assertEquals(JobOutcome.SENT, record.outcome)
        assertEquals("picture of Halter", entry.thumbnail!!.readText())
        assertNotNull(entry.printFile)
        assertNull(entry.snapshot)

        // right after the start the printer reports the job before (of another name): nothing changes
        history.report("FINISH", "Deckel")
        assertEquals(JobOutcome.SENT, history.settled().jobs.single().record.outcome)
        history.report("PREPARE", "Halter")
        history.report("RUNNING", "Halter")
        assertEquals(JobOutcome.PRINTING, history.settled().jobs.single().record.outcome)
        // another printer's report is not about this job
        history.report("FAILED", "Halter", serial = otherPrinter.serial, error = 0x0300_8001)
        assertEquals(JobOutcome.PRINTING, history.settled().jobs.single().record.outcome)
        history.report("FINISH", "Halter", after = 3_600_000)
        val finished = history.settled().jobs.single().record
        assertEquals(JobOutcome.FINISHED, finished.outcome)
        assertEquals(clock.get(), finished.outcomeAt)
        // later reports do not change what has ended
        history.report("IDLE", "")
        history.report("RUNNING", "Halter")
        assertEquals(finished, history.settled().jobs.single().record)

        // after a restart, all is as it was
        assertEquals(history.settled().jobs, history().settled().jobs)
    }

    @Test
    fun aReportThatCameBeforeTheRecordCounts() {
        val history = history()
        // the printer reports the new job as soon as it starts it: that can be before the job is in the history
        history.report("PREPARE", "Halter")
        history.send("Halter")
        assertEquals(JobOutcome.PRINTING, history.settled().jobs.single().record.outcome)
        // what it reported of the job before does not end the new one
        history.report("FINISH", "Deckel", after = 60 * 60_000)
        history.send("Deckel")
        assertEquals(listOf("Deckel" to JobOutcome.SENT, "Halter" to JobOutcome.UNKNOWN), history.settled().outcomes())
    }

    @Test
    fun aJobStoppedFromTheAppIsCancelled() {
        val history = history()
        history.send("Halter")
        history.report("RUNNING", "Halter")
        val stoppedAt = clock.get()
        history.onStopRequested(serial, status("RUNNING", "Halter"), online = true)
        // the stand-in reports a failed job without an error code when it was stopped
        history.report("FAILED", "Halter")
        val record = history.settled().jobs.single().record
        assertEquals(JobOutcome.CANCELLED, record.outcome)
        assertEquals(stoppedAt, record.stopRequestedAt)
    }

    @Test
    fun aStopCountsOnlyForTheJobThatThePrinterWorksOnWhileItIsConnected() {
        val history = history()
        history.send("Halter")
        history.report("RUNNING", "Halter")
        // the connection is gone: the last report still shows the job, but the command reaches nothing
        history.onStopRequested(serial, status("RUNNING", "Halter"), online = false)
        // the printer is idle, works on another job, or it is another printer
        history.onStopRequested(serial, status("IDLE", ""), online = true)
        history.onStopRequested(serial, status("RUNNING", "Etwas anderes"), online = true)
        history.onStopRequested(otherPrinter.serial, status("RUNNING", "Halter"), online = true)
        assertEquals(0L, history.settled().jobs.single().record.stopRequestedAt)
        // the job then fails of its own
        history.report("FAILED", "Halter", after = 30 * 60_000, error = 0x0700_8001)
        assertEquals(JobOutcome.FAILED, history.settled().outcomeOf("Halter"))
    }

    @Test
    fun aJobIsFailedOrCancelledOnlyWhereTheAppSawItOrThePrinterSaysSo() {
        val history = history()
        // seen to fail on the connection that it was seen printing on
        history.send("Halter")
        history.report("RUNNING", "Halter")
        history.report("FAILED", "Halter", after = 30 * 60_000)
        assertEquals(JobOutcome.FAILED, history.settled().outcomeOf("Halter"))
        // the printer names the cancel a moment later
        history.report("FAILED", "Halter", error = JobTracker.PRINT_CANCELLED)
        assertEquals(JobOutcome.CANCELLED, history.settled().outcomeOf("Halter"))

        // the connection was lost while the next job printed: what the printer reports after the gap
        // was not seen to happen; a failure without a code may have been a cancel
        history.send("Deckel")
        history.report("RUNNING", "Deckel")
        history.onLinkLost(serial)
        history.report("FAILED", "Deckel", after = 30 * 60_000)
        assertEquals(JobOutcome.UNKNOWN, history.settled().outcomeOf("Deckel"))
        // a finished job is finished, also when the app learns it only afterwards
        history.send("Griff")
        history.report("RUNNING", "Griff")
        history.onLinkLost(serial)
        history.report("FINISH", "Griff", after = 30 * 60_000)
        assertEquals(JobOutcome.FINISHED, history.settled().outcomeOf("Griff"))
        assertEquals(JobOutcome.CANCELLED, history.settled().outcomeOf("Halter"))
    }

    @Test
    fun anotherJobOfTheSameNameIsNotTakenForOneThatThePrinterReportedByItsNumber() {
        val history = history()
        history.send("Halter", hours = 1, jobId = "4711")
        history.report("RUNNING", "Halter", id = "4711")
        // three hours later the printer reports the end of a job of the same name, started under another number
        history.report("FINISH", "Halter", after = 3 * 60 * 60_000L, id = "9999")
        assertEquals(JobOutcome.UNKNOWN, history.settled().outcomeOf("Halter"))
    }

    @Test
    fun thePrintFileIsSecuredWhileTheJobIsSentAndDroppedIfItIsNotStarted() {
        val history = history()
        val file = printFile("Halter")
        val original = file.readBytes()
        val pending = history.prepare(file)
        history.settled()
        // the plate changes while the file is uploaded: the app removes the print file
        file.delete()
        history.recordSent(pending, details("Halter"), printer, "Halter.gcode.3mf", "id-Halter")
        val entry = history.settled().jobs.single()
        assertArrayEquals(original, entry.printFile!!.readBytes())
        assertEquals("picture of Halter", entry.thumbnail!!.readText())
        // a job that the printer did not start leaves nothing behind
        history.discard(history.prepare(printFile("Deckel")))
        assertEquals(listOf(entry), history.settled().jobs)
        assertEquals(listOf(entry.record.id), root.list()!!.toList())
    }

    @Test
    fun aNewJobLeavesTheOpenOneBeforeUnknown() {
        val history = history()
        history.send("Erster")
        history.report("RUNNING", "Erster")
        history.send("Keller", to = otherPrinter)
        history.report("RUNNING", "Keller", serial = otherPrinter.serial)
        history.report("PAUSE", "Erster", after = 60 * 60_000)
        // the job on the other printer is printed meanwhile; a new one is sent to the first printer
        history.send("Zweiter")
        assertEquals(
            listOf("Zweiter" to JobOutcome.SENT, "Keller" to JobOutcome.PRINTING, "Erster" to JobOutcome.UNKNOWN),
            history.settled().outcomes(),
        )
        history.report("RUNNING", "Zweiter")
        history.report("FINISH", "Keller", serial = otherPrinter.serial)
        assertEquals(
            listOf("Zweiter" to JobOutcome.PRINTING, "Keller" to JobOutcome.FINISHED, "Erster" to JobOutcome.UNKNOWN),
            history.settled().outcomes(),
        )
    }

    @Test
    fun aJobThatWasNotSeenToEndIsUnknownAfterARestart() {
        val history = history()
        history.send("Kurz", hours = 1)
        history.send("Lang", to = otherPrinter, hours = 30)
        history.settled()
        // two days later, without a connection in between
        clock.addAndGet(2 * 24 * 60 * 60_000L)
        val later = history()
        assertEquals(listOf("Lang" to JobOutcome.SENT, "Kurz" to JobOutcome.UNKNOWN), later.settled().outcomes())
        assertEquals(clock.get(), later.settled().jobs.last().record.outcomeAt)
    }

    @Test
    fun anOpenJobThatCannotBeRunningAnymoreIsUnknownWhileTheAppRuns() {
        val history = history()
        history.send("Kurz", hours = 1)
        history.report("RUNNING", "Kurz")
        history.send("Lang", to = otherPrinter, hours = 30)
        // the app keeps running; two days later only the other printer reports
        history.report("RUNNING", "Lang", after = 2 * 24 * 60 * 60_000L, serial = otherPrinter.serial)
        assertEquals(listOf("Lang" to JobOutcome.PRINTING, "Kurz" to JobOutcome.UNKNOWN), history.settled().outcomes())
    }

    @Test
    fun thePrinterKeepsItsPausedJobOpenByIdBeyondTheEstimateAndCanFinishIt() {
        val history = history()
        history.send("Langzeit", jobId = "77")
        history.report("RUNNING", "Langzeit", id = "77")
        history.report("PAUSE", "Langzeit", id = "77")
        val until = JobTracker.plausibleUntil(history.settled().jobs.single().record)
        // A filament change takes the whole weekend. Other printers still report in the meantime.
        clock.set(until + 1)
        history.report("IDLE", "", serial = otherPrinter.serial)
        assertEquals(JobOutcome.PRINTING, history.settled().outcomeOf("Langzeit"))
        history.report("PAUSE", "Langzeit", after = 2 * JobTracker.SLACK_MS, id = "77")
        assertEquals(JobOutcome.PRINTING, history.settled().outcomeOf("Langzeit"))
        history.report("FINISH", "Langzeit", id = "77")
        val done = history.settled().jobs.single().record
        assertEquals(JobOutcome.FINISHED, done.outcome)
        assertEquals(clock.get(), done.outcomeAt)
        assertTrue(!done.expired)
    }

    @Test
    fun anEndReportedByIdJustPastTheDeadlineCountsBeforeExpiringTheJob() {
        val history = history()
        history.send("Halter", jobId = "77")
        history.report("RUNNING", "Halter", id = "0")
        val until = JobTracker.plausibleUntil(history.settled().jobs.single().record)
        clock.set(until + 1)
        history.report("FINISH", "Halter", after = 0, id = "77")
        assertEquals(JobOutcome.FINISHED, history.settled().outcomeOf("Halter"))
    }

    @Test
    fun aBriefDisconnectDoesNotLoseTheEndOfALongPause() {
        val history = history()
        history.send("Halter", jobId = "77")
        history.report("PAUSE", "Halter", id = "77")
        clock.set(JobTracker.plausibleUntil(history.settled().jobs.single().record) + 1)
        history.onLinkLost(serial)
        history.report("IDLE", "", serial = otherPrinter.serial, after = JobTracker.GRACE_MS - 1)
        assertEquals(JobOutcome.PRINTING, history.settled().outcomeOf("Halter"))
        history.report("FINISH", "Halter", after = 0, id = "77")
        assertEquals(JobOutcome.FINISHED, history.settled().outcomeOf("Halter"))
    }

    @Test
    fun aLostPrinterExpiresAfterGraceAndCanConfirmItsJobAgainAfterRestart() {
        val history = history()
        history.send("Halter", jobId = "77")
        history.report("PAUSE", "Halter", id = "77")
        clock.set(JobTracker.plausibleUntil(history.settled().jobs.single().record) + 1)
        history.onLinkLost(serial)
        // Further disconnection notices without an intervening report do not restart the grace period.
        clock.addAndGet(JobTracker.GRACE_MS)
        history.onLinkLost(serial)
        history.report("IDLE", "", serial = otherPrinter.serial, after = 1)
        val stale = history.settled().jobs.single().record
        assertEquals(JobOutcome.UNKNOWN, stale.outcome)
        assertTrue(stale.expired)
        val later = history()
        assertEquals(stale, later.settled().jobs.single().record)
        later.report("PAUSE", "Halter", after = JobTracker.SLACK_MS, id = "77")
        val resumed = later.settled().jobs.single().record
        assertEquals(JobOutcome.PRINTING, resumed.outcome)
        assertTrue(!resumed.expired)
        later.report("FINISH", "Halter", id = "77")
        assertEquals(JobOutcome.FINISHED, later.settled().outcomeOf("Halter"))
    }

    @Test
    fun theTimerExpiresAnotherPrinterAndStopsWhenOnlyTheConfirmedJobRemains() {
        val watch = AtomicBoolean(false)
        val wake = CountDownLatch(1)
        val history = JobHistory(root) {
            if (watch.get()) wake.countDown()
            clock.get()
        }
        history.send("Pause", jobId = "77")
        clock.addAndGet(10_000)
        history.send("Kurz", to = otherPrinter)
        val until = JobTracker.plausibleUntil(history.settled().jobs.first().record)
        // Only the second job needs a timer. The first is already beyond its estimate.
        clock.set(until - 100)
        history.report("PAUSE", "Pause", after = 0, id = "77")
        assertEquals(JobOutcome.PRINTING, history.settled().outcomeOf("Pause"))
        clock.set(until + 1)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (history.state.value.outcomeOf("Kurz") != JobOutcome.UNKNOWN && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(listOf("Kurz" to JobOutcome.UNKNOWN, "Pause" to JobOutcome.PRINTING), history.settled().outcomes())
        watch.set(true)
        assertTrue("no periodic wake for a job confirmed by ID", !wake.await(1500, TimeUnit.MILLISECONDS))
    }

    @Test
    fun anOpenJobBecomesUnknownInTimeWithoutAnyReport() {
        val history = history()
        history.send("Kurz", hours = 1)
        val until = JobTracker.plausibleUntil(history.settled().jobs.single().record)
        // shortly before then, the history changes: it sets its timer anew
        clock.set(until - 100)
        history.send("Lang", to = otherPrinter, hours = 30)
        history.settled()
        clock.set(until + 1)
        // no printer reports anything: the timer wakes up after a second
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (history.state.value.outcomeOf("Kurz") != JobOutcome.UNKNOWN && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(listOf("Lang" to JobOutcome.SENT, "Kurz" to JobOutcome.UNKNOWN), history.state.value.outcomes())
        assertEquals(until + 1, history.state.value.jobs.last().record.outcomeAt)
    }

    @Test
    fun foldersThatCannotBeReadCanBeClearedEvenWithoutAnyJob() {
        val later = File(root, "later").apply { mkdirs() }
        File(later, JobStore.RECORD).writeText("{\"format\":99,\"id\":\"later\"}")
        File(later, JobStore.PRINT_FILE).writeBytes(ByteArray(1024))
        val history = history()
        val state = history.settled()
        assertEquals(emptyList<JobEntry>(), state.jobs)
        assertEquals(1, state.unreadable)
        history.clear()
        assertEquals(HistoryState(loaded = true), history.settled())
        assertFalse(later.exists())
    }

    @Test
    fun aStartedJobThatTheHistoryCannotKeepIsToldOnceAndTheNextOneIsKept() {
        val history = history()
        history.send("Eins")
        fun names() = history.settled().jobs.map { it.record.name }
        fun told(): Boolean = runBlocking { withTimeoutOrNull(500) { history.unsaved.first() } != null }
        assertFalse(told())
        // no room for the record of a job: the folder it is put together in cannot be written
        val pending = history.prepare(printFile("Zwei"))
        history.settled()
        val staging = File(root, ".new-" + pending.id)
        assertTrue(staging.deleteRecursively())
        staging.writeText("in the way")
        history.recordSent(pending, details("Zwei"), printer, "Zwei.gcode.3mf", "id-Zwei")
        assertEquals(listOf("Eins"), names())
        assertTrue(told())
        assertFalse(told())
        // no room for the folder of the next one
        val away = File(folder.root, "away")
        assertTrue(root.renameTo(away))
        root.writeText("in the way")
        history.send("Drei")
        assertEquals(listOf("Eins"), names())
        assertTrue(told())
        // with room again, the next job is kept, and nothing is told
        assertTrue(root.delete())
        assertTrue(away.renameTo(root))
        history.send("Vier")
        assertEquals(setOf("Eins", "Vier"), names().toSet())
        assertFalse(told())
    }

    @Test
    fun deleteAndClear() {
        val history = history()
        history.send("Eins")
        history.send("Zwei")
        val ids = history.settled().jobs.map { it.record.id }
        history.delete(ids[1])
        assertEquals(listOf("Zwei"), history.settled().jobs.map { it.record.name })
        history.clear()
        assertEquals(emptyList<JobEntry>(), history.settled().jobs)
        assertEquals(emptyList<JobEntry>(), history().settled().jobs)
    }

    @Test
    fun senderStatusAndReadersAtTheSameTimeSeeOnlyWholeRecords() {
        val history = history()
        history.settled()
        val senders = 4
        val perSender = 10
        val running = AtomicBoolean(true)
        val problems = Collections.synchronizedList(ArrayList<String>())
        val reads = AtomicInteger()
        val start = CountDownLatch(1)
        val threads = ArrayList<Thread>()
        repeat(senders) { s ->
            threads += Thread {
                start.await()
                repeat(perSender) { i ->
                    val name = "Teil $s-$i"
                    history.recordSent(details(name), printer, printFile("p$s-$i"), "$name.gcode.3mf", "$s$i")
                    history.onStatus(serial, status(if (i % 2 == 0) "PREPARE" else "RUNNING", name))
                }
            }
        }
        // what the screen does: read the state and the files it names, while they are being written
        repeat(2) {
            threads += Thread {
                start.await()
                while (running.get()) {
                    val jobs = history.state.value.jobs
                    val times = jobs.map { it.record.sentAt }
                    if (times != times.sortedDescending()) problems.add("not newest first: $times")
                    for (entry in jobs) {
                        val file = File(File(root, entry.record.id), JobStore.RECORD)
                        // nothing is removed here: every record the state names is on the storage, whole
                        val text = try {
                            file.readText()
                        } catch (e: IOException) {
                            problems.add("$file: $e")
                            continue
                        }
                        if (JobRecord.parse(text)?.id != entry.record.id) problems.add("a record read half: ${entry.record.id}")
                        reads.incrementAndGet()
                    }
                }
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.take(senders).forEach { it.join(TimeUnit.MINUTES.toMillis(2)) }
        val state = history.settled()
        running.set(false)
        threads.forEach { it.join(TimeUnit.MINUTES.toMillis(1)) }

        assertEquals(emptyList<String>(), problems)
        assertTrue("the readers read records while they were written", reads.get() > 0)
        assertEquals(senders * perSender, state.jobs.size)
        assertEquals(senders * perSender, state.jobs.map { it.record.id }.toSet().size)
        // each sender's jobs in the order they were sent
        for (s in 0 until senders) {
            val mine = state.jobs.map { it.record.name }.filter { it.startsWith("Teil $s-") }
            assertEquals((perSender - 1 downTo 0).map { "Teil $s-$it" }, mine)
        }
        // a new job leaves the open ones before it unknown: only the last one is open; print files for the newest five
        assertEquals(1, state.jobs.count { it.record.outcome.open })
        assertEquals(5, state.jobs.count { it.printFile != null })
        assertTrue(state.jobs.all { it.thumbnail != null })
        // what is on the storage is what the history holds
        assertEquals(state.jobs, JobStore(root).load())
    }

    @Test
    fun aRecordThatIsRewrittenIsNeverReadHalf() {
        val store = JobStore(root)
        store.load()
        val base = JobRecord(
            id = "a",
            name = "Halter " + "x".repeat(800),
            sentAt = 1_000,
            printer = printer,
            plate = 1,
            estimate = JobEstimate(filaments = List(40) { JobFilamentUse(it, "Bambu PLA Basic @BBL H2D", "PLA", "GFA00", "#FFFFFF", 1, 1.0, 0.3) }),
            fileName = "Halter.gcode.3mf",
            jobId = "1",
        )
        store.complete(store.begin("a", null), base)
        val file = File(File(root, "a"), JobStore.RECORD)
        val done = AtomicBoolean(false)
        val half = AtomicInteger()
        val reads = AtomicInteger()
        val reader = Thread {
            while (!done.get()) {
                if (runCatching { JobRecord.parse(file.readText()) }.getOrNull() == null) half.incrementAndGet()
                reads.incrementAndGet()
            }
        }
        reader.start()
        val outcomes = JobOutcome.entries
        for (i in 0 until 500) store.update(base.copy(outcome = outcomes[i % outcomes.size], outcomeAt = 1_000L + i))
        done.set(true)
        reader.join()
        assertEquals(0, half.get())
        assertTrue(reads.get() > 0)
        assertEquals(1_000L + 499, JobStore(root).load().single().record.outcomeAt)
    }
}
