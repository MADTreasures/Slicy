package io.github.madtreasures.slicy.core.history

import io.github.madtreasures.slicy.journey.FakePrinter
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StatusParser
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which report of a printer belongs to which job of the history, and what it makes of its outcome.
 * The reports are those of the stand-in printer (an H2D) of the journeys.
 */
class JobTrackerTest {
    private val serial = "094TEST000000001"
    private val sentAt = 1_750_000_000_000L
    private val minute = 60_000L

    private fun record(
        fileName: String = "Halter rechts.gcode.3mf",
        jobId: String = "1750000000123",
        hours: Long = 2,
        outcome: JobOutcome = JobOutcome.SENT,
        stopRequestedAt: Long = 0,
    ) = JobRecord(
        id = "0001750000000000-0001",
        name = "Halter rechts",
        sentAt = sentAt,
        printer = JobPrinter("p1", "Werkstatt", "O1D", serial),
        plate = 1,
        estimate = JobEstimate(timeSeconds = hours * 3600),
        fileName = fileName,
        jobId = jobId,
        outcome = outcome,
        stopRequestedAt = stopRequestedAt,
    )

    /**
     * What the stand-in reports in [state] for the job [name]; [hms] are entries of its list of
     * messages (attr, code).
     */
    private fun status(
        state: String,
        name: String = "Halter rechts",
        id: String? = null,
        error: Long = 0,
        file: String? = null,
        hms: List<Pair<Long, Long>> = emptyList(),
    ): PrinterStatus {
        val report = FakePrinter.report(state, name, id, error, hms)
        return StatusParser.parse(if (file == null) report else JsonObject(report + ("gcode_file" to JsonPrimitive(file))))
    }

    @Test
    fun theStandInReportsWhatTheTrackerReads() {
        val status = status("RUNNING", "Halter rechts", id = "42", error = TASK)
        assertEquals("RUNNING", status.gcodeState)
        assertEquals("Halter rechts", status.jobName)
        assertEquals("42", status.jobId)
        assertEquals(TASK, status.printError)
        // without an id of its own, the stand-in reports that of its template, as a printer reports that of its last job
        assertEquals("1712345678", status("RUNNING").jobId)
    }

    @Test
    fun aJobIsKnownByItsNameOrTheNameOfItsFile() {
        val record = record()
        assertEquals("Halter rechts", record.printerJobName)
        assertTrue(JobTracker.sameName(record, status("RUNNING", "Halter rechts")))
        assertTrue(JobTracker.sameName(record, status("RUNNING", "halter RECHTS")))
        assertTrue(JobTracker.sameName(record, status("RUNNING", "Halter rechts.gcode.3mf")))
        assertTrue(JobTracker.sameName(record, status("RUNNING", "", file = "/data/Metadata/../Halter rechts.gcode.3mf")))
        assertFalse(JobTracker.sameName(record, status("RUNNING", "Halter links")))
        assertFalse(JobTracker.sameName(record, status("RUNNING", "")))
        assertFalse(JobTracker.sameName(record(fileName = ""), status("RUNNING", "")))
    }

    @Test
    fun aJobIsKnownByItsIdWhereThePrinterEchoesIt() {
        val record = record()
        assertTrue(JobTracker.sameId(record, status("RUNNING", "anders", id = "1750000000123")))
        assertFalse(JobTracker.sameId(record, status("RUNNING", "Halter rechts", id = "1750000000124")))
        // printers report "0" or nothing when they have no id
        assertFalse(JobTracker.sameId(record(jobId = "0"), status("RUNNING", id = "0")))
        assertFalse(JobTracker.sameId(record(jobId = ""), status("RUNNING", id = "")))
        // the id counts at any time, also long after the job could have ended
        assertTrue(JobTracker.concerns(record, status("RUNNING", "anders", id = "1750000000123"), sentAt + 30 * 24 * 60 * minute))
    }

    @Test
    fun aNameCountsOnlyWhileTheJobCouldStillBeRunning() {
        val record = record(hours = 2)
        val running = status("RUNNING")
        // twice the estimate and a day of slack
        val until = sentAt + 2 * 2 * 60 * minute + JobTracker.SLACK_MS
        assertEquals(until, JobTracker.plausibleUntil(record))
        assertTrue(JobTracker.concerns(record, running, sentAt))
        assertTrue(JobTracker.concerns(record, running, until))
        assertFalse(JobTracker.concerns(record, running, until + 1))
        // the clocks of phone and printer may be apart a little, not more
        assertTrue(JobTracker.concerns(record, running, sentAt - 30_000))
        assertFalse(JobTracker.concerns(record, running, sentAt - 2 * minute))
        assertNull(JobTracker.expired(record, until))
        assertEquals(JobOutcome.UNKNOWN, JobTracker.expired(record, until + 1))
        assertNull(JobTracker.expired(record.copy(outcome = JobOutcome.FINISHED), until + 1))
    }

    /**
     * Feeds the reports to the job one after the other, [step] apart, as the history does on one
     * connection to the printer, and returns the records they made of it.
     */
    private fun records(record: JobRecord, vararg reports: PrinterStatus, start: Long = sentAt + 1_000, step: Long = 10_000): List<JobRecord> {
        var current = record
        // the job was seen being printed on this connection: an end that follows was seen
        var live = false
        return reports.mapIndexed { i, report ->
            current = JobTracker.next(current, report, start + i * step, live)
            if (report.isPrinting && current.outcome == JobOutcome.PRINTING) live = true
            current
        }
    }

    /** The outcomes that [records] went through. */
    private fun follow(record: JobRecord, vararg reports: PrinterStatus, start: Long = sentAt + 1_000, step: Long = 10_000): List<JobOutcome> =
        records(record, *reports, start = start, step = step).map { it.outcome }

    @Test
    fun aJobThatIsPrintedToItsEnd() {
        assertEquals(
            listOf(JobOutcome.SENT, JobOutcome.PRINTING, JobOutcome.PRINTING, JobOutcome.PRINTING, JobOutcome.FINISHED, JobOutcome.FINISHED),
            follow(record(), status(""), status("PREPARE"), status("RUNNING"), status("PAUSE"), status("FINISH"), status("IDLE", "")),
        )
    }

    @Test
    fun theJobBeforeOfTheSameNameIsNotTakenForTheNewOne() {
        // right after the start the printer still says that the last job (of the same name) is finished
        assertEquals(
            listOf(JobOutcome.SENT, JobOutcome.SENT, JobOutcome.PRINTING, JobOutcome.FINISHED),
            follow(record(), status("FINISH"), status("FAILED", error = 0x0700_8001), status("RUNNING"), status("FINISH")),
        )
        // the same for a printer that echoes ids: the old id is not the new one, the new one counts at once
        assertEquals(
            listOf(JobOutcome.SENT, JobOutcome.FINISHED),
            follow(record(), status("FINISH", id = "1712345678"), status("FINISH", id = "1750000000123")),
        )
        // long after the start, a finished job of its name is its end: the app was not connected while it ran
        assertEquals(listOf(JobOutcome.FINISHED), follow(record(), status("FINISH"), start = sentAt + 3 * 60 * minute))
    }

    @Test
    fun aJobThatIsStoppedIsCancelledAndOneWithAnErrorFailed() {
        // stopped at the printer: it reports the error of a cancelled task
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.CANCELLED),
            follow(record(), status("RUNNING"), status("FAILED", error = JobTracker.TASK_CANCELLED)),
        )
        // stopped from the app: the printer may report no error code at all
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.CANCELLED),
            follow(record(stopRequestedAt = sentAt + 2_000), status("RUNNING"), status("FAILED")),
        )
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.FAILED),
            follow(record(), status("RUNNING"), status("FAILED", error = 0x0300_8001)),
        )
        // what has ended stays as it is
        assertEquals(listOf(JobOutcome.FAILED), follow(record(outcome = JobOutcome.FAILED), status("RUNNING")))
    }

    @Test
    fun aPrinterThatHasMovedOnLeavesTheOutcomeUnknown() {
        // another job, after the first minutes: the job ended unseen
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.UNKNOWN),
            follow(record(), status("RUNNING"), status("RUNNING", "Etwas anderes"), step = 10 * minute),
        )
        // within the first minutes another job does not count: it is the one before, still being reported
        assertEquals(listOf(JobOutcome.SENT), follow(record(), status("RUNNING", "Etwas anderes")))
        // idle under the job's name after a while: it ended, how was not seen
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.UNKNOWN),
            follow(record(), status("RUNNING"), status("IDLE"), step = 10 * minute),
        )
        // a report without a state says nothing
        assertEquals(listOf(JobOutcome.SENT), follow(record(), status(""), start = sentAt + 10 * minute))
    }

    @Test
    fun theTwoCodesOfACancelAreKnownWhereverThePrinterNamesThem() {
        assertTrue(JobTracker.isCancel(JobTracker.TASK_CANCELLED))
        assertTrue(JobTracker.isCancel(JobTracker.PRINT_CANCELLED))
        assertFalse(JobTracker.isCancel(0))
        assertFalse(JobTracker.isCancel(0x0300_8001))
        assertFalse(JobTracker.isCancel(0x0500_4001))
        // as the error code of the job
        assertTrue(JobTracker.reportsCancel(status("FAILED", error = JobTracker.PRINT_CANCELLED)))
        assertTrue(JobTracker.reportsCancel(status("RUNNING", error = JobTracker.TASK_CANCELLED)))
        assertFalse(JobTracker.reportsCancel(status("FAILED", error = 0x0700_8001)))
        // in the list of messages: the module in the upper half of attr, the number in the lower half of code
        assertTrue(JobTracker.reportsCancel(status("FAILED", hms = listOf(CANCEL_MESSAGE))))
        assertFalse(JobTracker.reportsCancel(status("FAILED", hms = listOf(0x0500_0300L to 0x0001_4001L))))
        // while a job prints, the list may still name the cancel of the job before
        assertFalse(JobTracker.reportsCancel(status("RUNNING", hms = listOf(CANCEL_MESSAGE))))
    }

    @Test
    fun aJobCancelledAtThePrinterIsCancelledWhenTheCancelIsSeen() {
        for (code in listOf(JobTracker.TASK_CANCELLED, JobTracker.PRINT_CANCELLED)) {
            assertEquals(listOf(JobOutcome.PRINTING, JobOutcome.CANCELLED), follow(record(), status("RUNNING"), status("FAILED", error = code)))
        }
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.CANCELLED),
            follow(record(), status("RUNNING"), status("FAILED", hms = listOf(CANCEL_MESSAGE))),
        )
        // the code comes before the report that the job failed, and is gone again when that comes
        val before = records(record(), status("RUNNING"), status("RUNNING", error = JobTracker.PRINT_CANCELLED), status("FAILED"))
        assertEquals(listOf(JobOutcome.PRINTING, JobOutcome.PRINTING, JobOutcome.CANCELLED), before.map { it.outcome })
        assertTrue(before[1].cancelSeen)
        // the code comes right after it: the job that was seen to fail turns out to be cancelled
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.FAILED, JobOutcome.CANCELLED, JobOutcome.CANCELLED),
            follow(record(), status("RUNNING"), status("FAILED"), status("FAILED", error = JobTracker.PRINT_CANCELLED), status("IDLE", "")),
        )
        // but not long after its end
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.FAILED, JobOutcome.FAILED),
            follow(record(), status("RUNNING"), status("FAILED"), status("FAILED", error = JobTracker.PRINT_CANCELLED), step = 2 * minute),
        )
        // what finished stays finished
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.FINISHED, JobOutcome.FINISHED),
            follow(record(), status("RUNNING"), status("FINISH"), status("FAILED", error = JobTracker.PRINT_CANCELLED)),
        )
        // the cancel of the job before, still in the list while this one prints, says nothing about this one
        val stale = records(record(), status("RUNNING", hms = listOf(CANCEL_MESSAGE)), status("FAILED", error = 0x0700_8001))
        assertEquals(listOf(JobOutcome.PRINTING, JobOutcome.FAILED), stale.map { it.outcome })
        assertFalse(stale[0].cancelSeen)
    }

    @Test
    fun aCancelMessageAlreadyPresentWhilePrintingDoesNotExplainTheFailure() {
        val messages = listOf(CANCEL_MESSAGE)
        val running = records(record(), status("RUNNING", hms = messages)).single()
        val stored = checkNotNull(JobRecord.parse(running.toJson()))
        assertEquals(running, stored)
        for (error in listOf(0x0700_8001L, 0L)) {
            val failed = JobTracker.next(stored, status("FAILED", error = error, hms = messages), sentAt + minute, live = true)
            assertEquals(JobOutcome.FAILED, failed.outcome)
            assertFalse(failed.cancelSeen)
            val echoed = JobTracker.next(failed, status("FAILED", hms = messages), failed.outcomeAt + 1_000, live = true)
            assertEquals(JobOutcome.FAILED, echoed.outcome)
        }
        // One old entry must not suppress a new one from the other module.
        val both = messages + (0x0300_0100L to 0x0001_400CL)
        val cancelled = JobTracker.next(stored, status("FAILED", hms = both), sentAt + minute, live = true)
        assertEquals(JobOutcome.CANCELLED, cancelled.outcome)
    }

    @Test
    fun aFailureWithItsOwnCodeSurvivesLaterCancelReportsEvenAfterReopeningHistory() {
        val failed = records(record(), status("RUNNING"), status("FAILED", error = 0x0700_8001)).last()
        assertEquals(JobOutcome.FAILED, failed.outcome)
        val stored = checkNotNull(JobRecord.parse(failed.toJson()))
        assertEquals(failed, stored)
        for (echo in listOf(status("FAILED", hms = listOf(CANCEL_MESSAGE)), status("FAILED", error = TASK))) {
            val after = JobTracker.next(stored, echo, failed.outcomeAt + 1_000, live = false)
            assertEquals(JobOutcome.FAILED, after.outcome)
            assertEquals(failed.outcomeAt, after.outcomeAt)
        }
    }

    @Test
    fun theJobErrorOutweighsEvenACancelReportedJustBeforeTheFailure() {
        val failure = status("FAILED", error = 0x0700_8001, hms = listOf(CANCEL_MESSAGE))
        assertFalse(JobTracker.reportsCancel(failure))
        assertEquals(JobOutcome.FAILED, follow(record(), status("RUNNING"), failure).last())
        val stop = status("RUNNING", error = JobTracker.PRINT_CANCELLED)
        assertEquals(JobOutcome.FAILED, follow(record(), status("RUNNING"), stop, failure).last())
    }

    @Test
    fun preparationWithTheNewIdCanStillReportThePreviousCancelCode() {
        for (phase in listOf("PREPARE", "SLICING")) {
            val preparing = status(phase, id = "42", error = TASK)
            val running = status("RUNNING", id = "42")
            val failed = status("FAILED", id = "42", error = 0x0700_8001)
            val reports = records(record(jobId = "42"), preparing, running, failed)
            assertTrue(reports.first().idSeen)
            assertTrue(reports.none { it.cancelSeen })
            assertEquals(JobOutcome.FAILED, reports.last().outcome)
            assertEquals(JobOutcome.FAILED, follow(record(jobId = "42"), preparing, running, status("FAILED", id = "42")).last())

            // A code that survived into RUNNING is still old. After it clears, a fresh one counts.
            val lingering = running.copy(printError = TASK)
            val end = status("FAILED", id = "42")
            val job = record(jobId = "42")
            assertEquals(JobOutcome.FAILED, follow(job, preparing, lingering, end).last())
            assertEquals(JobOutcome.CANCELLED, follow(job, preparing, lingering, running, end.copy(printError = TASK)).last())
        }
    }

    @Test
    fun aPrinterCanCancelAJobThatWasPausedByAnError() {
        val pause = status("PAUSE", error = 0x0700_8001)
        for (end in listOf(status("FAILED", error = TASK), status("FAILED", hms = listOf(CANCEL_MESSAGE)))) {
            assertEquals(
                listOf(JobOutcome.PRINTING, JobOutcome.PRINTING, JobOutcome.CANCELLED),
                follow(record(), status("RUNNING"), pause, end),
            )
        }
    }

    @Test
    fun anEndThatTheAppDidNotSeeHappenIsTakenOverOnlyWhereItIsClear() {
        val printing = record(outcome = JobOutcome.PRINTING)
        // the app connects again after the job ended: the printer still reports its end
        val later = sentAt + 3 * 60 * minute
        assertEquals(listOf(JobOutcome.FINISHED), follow(printing, status("FINISH"), start = later))
        assertEquals(listOf(JobOutcome.FINISHED), follow(record(), status("FINISH"), start = later))
        // failed with a code of its own
        assertEquals(listOf(JobOutcome.FAILED), follow(printing, status("FAILED", error = 0x0700_8001), start = later))
        // the code of the cancel is still there
        assertEquals(listOf(JobOutcome.CANCELLED), follow(printing, status("FAILED", error = JobTracker.PRINT_CANCELLED), start = later))
        // failed without a code: the printer names a cancel for a few seconds only, so it may have been one
        assertEquals(listOf(JobOutcome.UNKNOWN), follow(printing, status("FAILED"), start = later))
        assertEquals(listOf(JobOutcome.UNKNOWN), follow(record(), status("FAILED"), start = later))
        // the same report on the connection that the job was seen printing on: a failure that the app saw
        assertEquals(listOf(JobOutcome.PRINTING, JobOutcome.FAILED), follow(printing, status("RUNNING"), status("FAILED"), start = later))
        // a cancel that the printer names right after turns the unknown end into a cancel
        assertEquals(
            listOf(JobOutcome.UNKNOWN, JobOutcome.CANCELLED),
            follow(printing, status("FAILED"), status("FAILED", error = JobTracker.TASK_CANCELLED), start = later),
        )
    }

    @Test
    fun aPrinterThatEchoesTheIdTellsAnotherJobOfTheSameNameApart() {
        val printing = records(record(jobId = "4711"), status("RUNNING", id = "4711")).single()
        assertEquals(JobOutcome.PRINTING, printing.outcome)
        assertTrue(printing.idSeen)
        // three hours later the same file is printed again, started at the printer under another number
        val later = sentAt + 3 * 60 * minute
        assertFalse(JobTracker.concerns(printing, status("FINISH", id = "9999"), later))
        assertEquals(listOf(JobOutcome.UNKNOWN), follow(printing, status("FINISH", id = "9999"), start = later))
        assertEquals(listOf(JobOutcome.FINISHED), follow(printing, status("FINISH", id = "4711"), start = later))
        // a report without an id ("0" or none) is taken by its name, as before
        assertTrue(JobTracker.concerns(printing, status("FINISH", id = "0"), later))
        // a printer that does not echo it (the stand-in reports the id of its template): the name counts
        val unseen = records(record(jobId = "4711"), status("RUNNING")).single()
        assertFalse(unseen.idSeen)
        assertEquals(listOf(JobOutcome.FINISHED), follow(unseen, status("FINISH"), start = later))
    }

    @Test
    fun aStopFromTheAppCountsOnlyIfTheJobEndsSoonAfter() {
        val start = sentAt + 1_000
        val stopped = record(stopRequestedAt = start + 1_000)
        // the job ends right after the stop: it was the stop, whatever code the printer names
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.CANCELLED),
            follow(stopped, status("RUNNING"), status("FAILED", error = 0x0700_8001), start = start),
        )
        // much later: the stop did not reach the printer, the job failed of its own
        assertEquals(
            listOf(JobOutcome.PRINTING, JobOutcome.FAILED),
            follow(stopped, status("RUNNING"), status("FAILED", error = 0x0700_8001), start = start, step = JobTracker.STOP_MS + minute),
        )
    }

    @Test
    fun theDashboardFindsTheJobThePrinterWorksOn() {
        val older = record(fileName = "Halter rechts.gcode.3mf", jobId = "1749990000001").copy(id = "a", sentAt = sentAt - 60 * minute, outcome = JobOutcome.UNKNOWN)
        val newer = record(fileName = "Halter rechts.gcode.3mf").copy(id = "b")
        val other = record(fileName = "Deckel.gcode.3mf").copy(id = "c", printer = JobPrinter("p2", "Keller", "N1", "01P00A000000002"))
        val jobs = listOf(newer, older, other).map { JobEntry(it, thumbnail = File("t.png"), printFile = null, snapshot = null) }
        val now = sentAt + 30 * minute
        assertSame(jobs[0], JobTracker.current(jobs, serial, status("RUNNING"), now))
        assertSame(jobs[0], JobTracker.current(jobs, serial, status("FINISH"), now))
        // an id that the printer echoes finds the older one of the same name
        assertSame(jobs[1], JobTracker.current(jobs, serial, status("RUNNING", "umbenannt", id = "1749990000001"), now))
        assertNull(JobTracker.current(jobs, serial, status("IDLE"), now))
        assertNull(JobTracker.current(jobs, serial, status("RUNNING", "Deckel"), now))
        assertSame(jobs[2], JobTracker.current(jobs, "01P00A000000002", status("PREPARE", "Deckel"), now))
        assertNull(JobTracker.current(jobs, "", status("RUNNING"), now))
    }

    private companion object {
        const val TASK = 0x0300400CL

        /** "Printing was cancelled." in the printer's list of messages (0500-0300-0001-400E) */
        val CANCEL_MESSAGE = 0x0500_0300L to 0x0001_400EL
    }
}
