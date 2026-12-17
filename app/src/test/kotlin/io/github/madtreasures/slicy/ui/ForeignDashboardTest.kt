package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.Busy
import io.github.madtreasures.slicy.core.BusyKind
import io.github.madtreasures.slicy.core.EngineState
import io.github.madtreasures.slicy.core.EngineStatus
import io.github.madtreasures.slicy.core.ImportedFile
import io.github.madtreasures.slicy.core.PaintSurface
import io.github.madtreasures.slicy.core.Painting
import io.github.madtreasures.slicy.core.PendingImport
import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.foreign.ForeignFailure
import io.github.madtreasures.slicy.core.foreign.ForeignJob
import io.github.madtreasures.slicy.core.foreign.ForeignProblem
import io.github.madtreasures.slicy.core.initialBrush
import io.github.madtreasures.slicy.engine.ImportInfo
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintSessionInfo
import io.github.madtreasures.slicy.gl.JobScene
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ForeignDashboardTest {
    private val running = PrinterStatus(gcodeState = "RUNNING", jobName = "Holder", jobId = "20")
    private val a = SavedPrinter("a", "Printer", "192.168.1.2", "S1", "")
    private val state = PrintersState(true, listOf(a), a.id, LinkState.Online, running)
    private val missing = JobDisplay(missing = true)
    private val job = ForeignJob("a", "S1", "20", "Holder", "", 1)

    @Test
    fun selectsTheReportedPlateOnlyForRunningAndPausedJobsWithNoLocalGeometry() {
        assertEquals(job, state.foreignJob(missing))
        assertNull(state.foreignJob(JobDisplay()))
        assertNull(state.foreignJob(JobDisplay(loading = true)))
        assertNull(state.copy(link = LinkState.Connecting).foreignJob(missing))
        for (phase in listOf("PREPARE", "SLICING", "FAILED", "FINISH", "IDLE", "")) {
            assertNull(state.copy(status = running.copy(gcodeState = phase)).foreignJob(missing))
        }
        val paused = running.copy(gcodeState = "PAUSE", layer = 52, totalLayers = 120)
        assertEquals(job, state.copy(status = paused).foreignJob(missing))
        val plate = paused.copy(gcodeFile = "/data/Metadata/PLATE_03.GCODE")
        val third = job.copy(gcodeFile = plate.gcodeFile, plate = 3)
        assertEquals(third, state.copy(status = plate).foreignJob(missing))
        assertTrue(third.matches(plate))
        assertFalse(third.matches(plate.copy(plateIndex = 2)))
        assertEquals(2, state.copy(status = plate.copy(plateIndex = 2)).foreignJob(missing)?.plate)
        assertEquals(1, state.copy(status = running.copy(gcodeFile = "Holder.gcode")).foreignJob(missing)?.plate)
        for (changed in listOf(running.copy(jobId = "21"), running.copy(jobName = "Clip"), plate)) {
            assertNotEquals(job, state.copy(status = changed).foreignJob(missing))
            assertFalse(job.matches(changed))
        }
        assertNotEquals(job, state.copy(printers = listOf(a.copy(serial = "S2"))).foreignJob(missing))
    }

    @Test
    fun allProjectWorkHasPriorityIncludingTheOpenEditors() {
        val ready = EngineState(EngineStatus.READY, busy = null)
        assertTrue(ready.availableForPreview)
        for (kind in BusyKind.entries) assertFalse(ready.copy(busy = Busy(kind)).availableForPreview)
        for (status in listOf(EngineStatus.STARTING, EngineStatus.FAILED)) {
            assertFalse(ready.copy(status = status).availableForPreview)
        }
        val edit = PaintSessionInfo(0, PaintKind.COLOR, 2, emptyList(), 0, 0, false, false, 0, 0, false, false, 0.1, 10.0)
        val paint = Painting(edit, 0, edit.initialBrush(1), PaintSurface())
        assertFalse(ready.copy(paint = paint).availableForPreview)
        val file = ImportedFile(File("model.step"), "model.step")
        assertFalse(ready.copy(pendingStep = file).availableForPreview)
        val info = ImportInfo(false, "", 1, 120, emptyList(), emptyList(), emptyList(), "", "", "", null)
        assertFalse(ready.copy(pendingImport = PendingImport(info, file, true)).availableForPreview)
    }

    @Test
    fun aPauseParksTheReadAndAnOldCallbackCanNeverReplaceTheNextScene() = runBlocking {
        val cache = ForeignCache(this)
        var attempts = 0
        var stopped = 0
        val callbacks = mutableListOf<(ForeignState) -> Unit>()
        val result = JobSceneState.Ready(JobScene())
        val load: PreviewLoader = { _, _, publish ->
            callbacks += publish
            if (++attempts < 3) {
                try {
                    publish(ForeignState(ForeignStage.READ, 38))
                    awaitCancellation()
                } finally {
                    stopped++
                }
            }
            result
        }
        cache.update(job, 2, true, load)
        val item = checkNotNull(cache.current)
        yield()
        assertEquals(0, attempts)
        cache.foreground = true
        yield()
        yield()
        assertEquals(38, item.state.percent)
        cache.foreground = false
        yield()
        assertEquals(1, stopped)
        cache.foreground = true
        yield()
        cache.update(job, 2, false, load)
        yield()
        assertEquals(2, stopped)
        cache.update(job, 2, true, load)
        yield()
        assertSame(result, item.state.scene)
        callbacks.forEach { it(ForeignState(ForeignStage.EXTRACT)) }
        yield()
        cache.update(job, 2, false, load)
        cache.update(job, 2, true, load)
        yield()
        assertSame(result, item.state.scene)
        assertEquals(3, attempts)
        cache.update(null, 2, false, load)
        assertNull(item.state.scene)
        assertNull(cache.current)
    }

    @Test
    fun evictsAfterTimeAwayOrImmediatelyOnAChangeOfPrinterConnectionOrPlate() = runBlocking {
        val cache = ForeignCache(this, retentionMs = 5)
        cache.foreground = true
        var reads = 0
        val load: PreviewLoader = { _, _, _ -> reads++; JobSceneState.Ready(JobScene()) }
        cache.update(job, 1, true, load)
        yield()
        val first = checkNotNull(cache.current)
        assertEquals(ForeignStage.READY, first.state.stage)
        cache.update(job, 1, false, load)
        withTimeout(2000) { while (first.state.scene != null) delay(2) }
        assertEquals(1, reads)
        cache.update(job, 1, true, load)
        yield()
        cache.update(job, 2, true, load)
        assertNull(first.state.scene)
        yield()
        val previous = checkNotNull(cache.current)
        cache.update(job.copy(plate = 2), 2, true, load)
        assertNull(previous.state.scene)
        yield()
        assertEquals(4, reads)
        assertEquals(2, cache.current?.job?.plate)
    }

    @Test
    fun approvalAndExplicitCancellationPersistOnlyForTheCurrentPrint() = runBlocking {
        val cache = ForeignCache(this)
        cache.foreground = true
        val requests = mutableListOf<Boolean>()
        val load: PreviewLoader = { _, approved, _ ->
            requests += approved
            if (!approved) throw ForeignFailure(ForeignProblem.CONFIRM, 300_000_000)
            if (requests.size == 2) awaitCancellation()
            JobSceneState.Ready(JobScene())
        }
        cache.update(job, 1, true, load)
        val item = checkNotNull(cache.current)
        yield()
        assertEquals(ForeignStage.CONFIRM, item.state.stage)
        assertEquals(300_000_000L, item.state.bytes)
        item.retry()
        yield()
        item.cancel()
        cache.update(job, 1, false, load)
        repeat(3) { cache.update(job, 1, true, load) }
        yield()
        assertEquals(ForeignStage.CANCELLED, item.state.stage)
        assertEquals(listOf(false, true), requests)
        item.retry()
        yield()
        assertEquals(ForeignStage.READY, item.state.stage)
        cache.update(job.copy(id = "21"), 1, true, load)
        yield()
        assertEquals(listOf(false, true, true, false), requests)
        assertEquals(ForeignStage.CONFIRM, cache.current?.state?.stage)
    }

    @Test
    fun failureIsStableUntilTheUserRequestsAnotherAttempt() = runBlocking {
        val cache = ForeignCache(this)
        cache.foreground = true
        var reads = 0
        val load: PreviewLoader = { _, _, _ ->
            if (++reads == 1) throw ForeignFailure(ForeignProblem.MISSING)
            throw ForeignFailure(ForeignProblem.STORAGE)
        }
        repeat(4) {
            cache.update(job, 1, true, load)
            yield()
            cache.update(job, 1, false, load)
        }
        assertEquals(1, reads)
        assertEquals(ForeignStage.MISSING, cache.current?.state?.stage)
        cache.update(job, 1, true, load)
        checkNotNull(cache.current).retry()
        yield()
        assertEquals(2, reads)
        assertEquals(ForeignStage.STORAGE, cache.current?.state?.stage)
    }
}
