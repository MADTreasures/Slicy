package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.history.HistoryState
import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.core.history.JobTracker
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.gl.JobScene
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JobDisplayTest {
    private val tracker = JobDisplayTracker()
    private val now = 1_750_000_000_000L
    private val printer = SavedPrinter("a", "Desk", "192.168.1.80", "S1", "")
    private val second = printer.copy(id = "b", serial = "S2")
    private val printers = PrintersState(true, listOf(printer, second), printer.id, LinkState.Online)
    private val record = JobRecord(
        id = "local-1", name = "Bracket", sentAt = now - 1000,
        printer = JobPrinter("saved-before", "Office", "O1D", printer.serial),
        plate = 2, estimate = JobEstimate(layers = 4), fileName = "Bracket.gcode.3mf", jobId = "456",
    )
    private val job = JobEntry(record, null, null, File("scene.bin"), mapOf(1 to File("scene_1.bin")))
    private val running = PrinterStatus(gcodeState = "RUNNING", layer = 2, totalLayers = 4, jobName = "Bracket", jobId = "456")

    private fun show(status: PrinterStatus, vararg entries: JobEntry, state: PrintersState = printers, at: Long = now) =
        tracker.update(state.copy(status = status), HistoryState(true, entries.toList()), at)

    @Test
    fun followsLayersFromPreparationThroughPausesAndFinish() {
        val scene = JobScene(layerHeights = floatArrayOf(0.28f, 0.42f, 0.55f, 0.71f))
        for (state in listOf("SLICING", "PREPARE")) {
            val display = show(running.copy(gcodeState = state, layer = 4), job)
            assertSame(job, display.entry)
            assertFalse(display.missing)
            assertEquals(JobProgress.NONE, display.progress)
        }
        for (stage in listOf(2, 7, 49, 54, 58, 63)) {
            assertEquals(JobProgress.NONE, show(running.copy(stage = stage), job).progress)
        }
        assertEquals(JobProgress.NONE, show(running.copy(layer = 0), job).progress)
        assertEquals(0.28f to true, show(running.copy(layer = 1), job).progress.resolve(scene))
        val half = show(running, job)
        assertEquals(JobProgress.layer(2, 4), half.progress)
        assertEquals(0.42f to true, half.progress.resolve(scene)) // actual Z, not half the model height
        assertEquals(half, show(running.copy(gcodeState = "PAUSE", layer = 0), job))
        assertEquals(half, show(running.copy(stage = 7, layer = 0), job)) // reheating on resume
        assertEquals(JobProgress.layer(3, 4), show(running.copy(gcodeState = "PAUSE", layer = 3), job).progress)
        assertEquals(JobProgress.layer(4, 4), show(running.copy(layer = 10), job).progress)
        val finished = show(running.copy(gcodeState = "FINISH", layer = 2), job)
        assertEquals(JobProgress.DONE, finished.progress)
        assertEquals(0.71f to false, finished.progress.resolve(scene))
        assertEquals(JobProgress.NONE, show(running.copy(stage = 2), job).progress)
    }

    @Test
    fun failureAndCancelFreezeTheLastLayerEvenIfLaterReportsChangeIt() {
        for (code in listOf(0x03008001L, JobTracker.TASK_CANCELLED, JobTracker.PRINT_CANCELLED)) {
            val live = show(running, job)
            val failed = running.copy(gcodeState = "FAILED", layer = 0, totalLayers = 0, printError = code)
            assertEquals(live, show(failed, job))
            assertEquals(live, show(failed, job))
            val outcome = if (JobTracker.isCancel(code)) JobOutcome.CANCELLED else JobOutcome.FAILED
            val updated = job.copy(record = record.copy(outcome = outcome, idSeen = true))
            assertEquals(live.progress, show(failed.copy(layer = 4, printError = 0), updated).progress)
            assertEquals(JobProgress.NONE, show(running.copy(gcodeState = "PREPARE"), job).progress)
            assertEquals(JobProgress.NONE, show(failed.copy(layer = 4), updated).progress)
        }
    }

    @Test
    fun aReconnectHidesTheOldSceneButKeepsTheLayerForTheSameJob() {
        val live = show(running, job)
        assertEquals(JobDisplay(), show(running, job, state = printers.copy(link = LinkState.Connecting)))
        assertEquals(JobDisplay(), show(PrinterStatus(), job))
        val failed = running.copy(gcodeState = "FAILED", layer = 0, jobName = "")
        assertEquals(live, show(failed, job, state = printers.copy(connectionId = 2)))
        assertEquals(JobDisplay(), show(running.copy(gcodeState = "IDLE"), job))
        assertEquals(JobDisplay(job), show(failed, job))
    }

    @Test
    fun aColdStartCanUseAReportedLayerAndMissingTotalsUseTheSnapshot() {
        val failed = running.copy(gcodeState = "FAILED", totalLayers = 0)
        assertEquals(JobProgress.layer(2, 4), show(failed, job).progress)
        val unknown = job.copy(record = record.copy(estimate = JobEstimate()))
        val progress = show(running.copy(totalLayers = 0), unknown).progress
        assertEquals(JobProgress.layer(2, 0), progress)
        assertEquals(0.3f to true, progress.resolve(JobScene(layerHeights = floatArrayOf(0.2f, 0.3f, 0.6f))))
    }

    @Test
    fun newJobPrinterOrPlateNeverInheritsTheLastHeight() {
        val failed = running.copy(gcodeState = "FAILED", layer = 0)
        val replacement = job.copy(record = record.copy(id = "new", jobId = "789"))
        show(running, job)
        assertEquals(JobDisplay(replacement), show(failed.copy(jobId = "789"), replacement, job))
        show(running, job)
        assertEquals(JobDisplay(missing = true), show(failed.copy(plateIndex = 3), job))
        show(running, job)
        assertEquals(JobDisplay(job, plate = 1), show(failed.copy(plateIndex = 1), job))
        show(running, job)
        assertEquals(JobDisplay(missing = true), show(failed, job, state = printers.copy(activeId = second.id)))
        show(running, job)
        assertEquals(JobDisplay(missing = true), show(failed.copy(jobName = "From PC", jobId = "890"), job))
        assertEquals(JobDisplay(job), show(running.copy(gcodeState = "PAUSE", layer = 0), job))
    }

    @Test
    fun anotherPlateOfTheSameFileIsShownFromItsOwnSnapshotWhileThePrinterNamesTheJob() {
        assertSame(job, show(running, job).sent) // no plate reported: use the one sent
        assertSame(job, show(running.copy(plateIndex = 2), job).sent)
        assertSame(job, show(running.copy(gcodeFile = "/data/Metadata/plate_2.gcode"), job).sent)
        assertEquals(2, show(running, job).plate)
        // Started on the printer's own screen, perhaps without the job's number.
        for (status in listOf(
            running.copy(plateIndex = 1),
            running.copy(plateIndex = 1, gcodeFile = "Metadata/plate_2.gcode"),
            running.copy(gcodeFile = "/data/Metadata/plate_1.gcode"),
            running.copy(plateIndex = 0, gcodeFile = "PLATE_01.GCODE"),
            running.copy(plateIndex = 1, jobName = "", jobId = "0", gcodeFile = "/sdcard/Bracket.gcode.3mf"),
        )) {
            val other = show(status, job)
            assertSame(job, other.entry)
            assertEquals(1, other.plate)
            assertNull(other.sent)
            assertFalse(other.missing)
            assertEquals(JobProgress.layer(2, 4), other.progress)
        }
        // The estimate in the history is that of the plate that was sent: without the printer's total, the snapshot
        // of the other plate finds the layer by itself.
        assertEquals(JobProgress.layer(2, 4), show(running.copy(plateIndex = 2, totalLayers = 0), job).progress)
        assertEquals(JobProgress.layer(2, 0), show(running.copy(plateIndex = 1, totalLayers = 0), job).progress)
        // Without a snapshot of that plate, or with only the job's number in common, the paths come from the printer.
        for ((status, entry) in listOf(
            running.copy(plateIndex = 3) to job,
            running.copy(plateIndex = 1) to job.copy(otherSnapshots = emptyMap()),
            running.copy(plateIndex = 1, jobName = "Pyramid", gcodeFile = "/sdcard/Pyramid.gcode.3mf") to job,
        )) {
            val mismatch = show(status, entry)
            assertNull(mismatch.entry)
            assertTrue(mismatch.missing)
            assertEquals(JobProgress.layer(2, 4), mismatch.progress)
        }
    }

    @Test
    fun matchBySerialIdOrPlausibleNameLikeHistory() {
        assertSame(job, show(running.copy(jobName = "renamed"), job).entry)
        val noId = running.copy(jobName = "", jobId = "0", gcodeFile = "/cache/Bracket.gcode.3mf")
        assertSame(job, show(noId, job).entry)
        assertTrue(show(noId, job, at = JobTracker.plausibleUntil(record) + 1).missing)
        val echoed = job.copy(record = record.copy(idSeen = true))
        assertTrue(show(running.copy(jobId = "other"), echoed).missing)
        assertTrue(show(running, job, state = printers.copy(activeId = second.id)).missing)
    }

    @Test
    fun loadingIsDistinctFromAMissingSnapshotOrForeignJob() {
        val loading = tracker.update(printers.copy(status = running), HistoryState(), now)
        assertTrue(loading.loading)
        assertFalse(loading.missing)
        val retained = job.copy(snapshot = null)
        val missing = show(running, retained)
        assertSame(retained, missing.entry)
        assertTrue(missing.missing)
        assertFalse(missing.loading)
        val foreign = show(running.copy(jobName = "foreign", jobId = "012"), job)
        assertTrue(foreign.missing)
        assertNull(foreign.entry)
        assertEquals(loading.progress, foreign.progress)
        assertFalse(show(running, job).missing)
    }

    @Test
    fun idleShowsOnlyThisPrintersMostRecentJobIfItFinished() {
        val idle = running.copy(gcodeState = "IDLE")
        val finished = job.copy(record = record.copy(outcome = JobOutcome.FINISHED))
        val elsewhere = finished.copy(record = finished.record.copy(printer = record.printer.copy(serial = second.serial)))
        assertEquals(JobDisplay(finished, JobProgress.DONE), show(idle, elsewhere, finished))
        assertEquals(JobDisplay(), show(idle, elsewhere))
        assertEquals(JobDisplay(), show(idle, finished.copy(snapshot = null)))
        for (outcome in JobOutcome.entries - JobOutcome.FINISHED) {
            val latest = job.copy(record = record.copy(id = "new", outcome = outcome))
            assertEquals(JobDisplay(), show(idle, latest, finished))
        }
        assertEquals(JobDisplay(), show(running, job, state = printers.copy(link = LinkState.Closed)))
        assertEquals(JobDisplay(), show(running.copy(gcodeState = ""), finished))
        assertEquals(JobDisplay(), show(running, job, state = printers.copy(activeId = "")))
    }
}
