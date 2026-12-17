package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.history.JobEntry
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.core.history.JobPrinter
import io.github.madtreasures.slicy.core.history.JobRecord
import io.github.madtreasures.slicy.engine.ToolpathData
import io.github.madtreasures.slicy.gl.JobProgress
import io.github.madtreasures.slicy.gl.JobScene
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JobHeroTest {
    private val record = JobRecord(
        id = "1", name = "Holder", sentAt = 1L, printer = JobPrinter("1", "Desk", "O1D", "S1"),
        plate = 2, estimate = JobEstimate(), fileName = "Holder.gcode.3mf", jobId = "12",
    )
    private val entry = JobEntry(record, null, File("print.gcode.3mf"), File("scene.bin"))

    @Test
    fun loadsOffTheCallingThreadOnceAndKeepsTheRunningSceneAcrossModeChanges() = runBlocking {
        val caller = Thread.currentThread()
        var reads = 0
        val cache = JobSceneCache {
            assertNotSame(caller, Thread.currentThread())
            reads++
            JobScene()
        }
        cache.update(entry, visible = false)
        assertEquals(0, reads)
        cache.update(entry, visible = true)
        val first = cache[entry] as JobSceneState.Ready
        val printing = entry.copy(record = record.copy(outcome = JobOutcome.PRINTING), printFile = null)
        cache.update(printing, visible = true)
        cache.update(printing, visible = false)
        cache.update(printing, visible = true)
        val finished = printing.copy(record = record.copy(outcome = JobOutcome.FINISHED))
        cache.update(finished, visible = true)
        assertSame(first, cache[finished])
        assertEquals(1, reads)
        cache.update(finished, visible = false)
        assertNull(cache[entry])
    }

    @Test
    fun aNewPrinterPlateOrJobCannotShowThePreviousSceneEvenBeforeLoadingStarts() = runBlocking {
        val cache = JobSceneCache { JobScene() }
        val changes = listOf(
            entry.copy(record = record.copy(printer = record.printer.copy(serial = "S2"))),
            entry.copy(record = record.copy(plate = 1)),
            entry.copy(record = record.copy(id = "2")),
            entry.copy(snapshot = File("other.bin")),
            entry.copy(snapshot = null),
        )
        for (other in changes) {
            cache.update(entry, visible = true)
            assertTrue(cache[entry] is JobSceneState.Ready)
            assertNull(cache[other])
            cache.update(other, visible = false)
            assertNull(cache[entry])
            assertNull(cache[other])
        }
        cache.update(entry, visible = true)
        cache.update(null, visible = true)
        assertNull(cache[entry])
    }

    @Test
    fun cancellingTheEffectDiscardsEvenAReadThatFinishesAfterTheJobWasDeleted() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val cache = JobSceneCache {
            started.complete(Unit)
            assertTrue(finish.await(10, TimeUnit.SECONDS))
            JobScene()
        }
        val read = launch { cache.update(entry, visible = true) }
        withTimeout(10_000) { started.await() }
        read.cancel()
        cache.update(null, visible = true)
        finish.countDown()
        read.join()
        assertNull(cache[entry])
    }

    @Test
    fun unreadableSnapshotDoesNotRetryEveryStatusUpdate() = runBlocking {
        var attempts = 0
        val cache = JobSceneCache {
            attempts++
            null
        }
        repeat(3) { cache.update(entry, visible = true) }
        assertEquals(1, attempts)
        assertSame(JobSceneState.Failed, cache[entry])
        cache.update(entry, visible = false)
        cache.update(entry, visible = true)
        assertEquals(2, attempts)
    }

    @Test
    fun toolpathsUseTheSameLayerProgressWithTheirOwnOrSuppliedHeights() {
        val paths = ToolpathData(
            floatArrayOf(1f, 2f, 0.2f, 3f, 4f, 0.2f, 3f, 4f, 0.4f, 5f, 6f, 0.4f),
            ByteArray(4), ByteArray(4), intArrayOf(0, 1, -1, 2, 3), intArrayOf(3, 5), floatArrayOf(0.2f, 0.4f),
        )
        val progress = JobProgress.layer(1, 2)
        val original = JobSceneState.toolpaths(paths).scene
        assertSame(paths, original.toolpaths)
        assertEquals(0.2f to true, progress.resolve(original))
        val supplied = JobSceneState.toolpaths(paths, floatArrayOf(0.25f, 0.44f)).scene
        assertSame(paths, supplied.toolpaths)
        assertEquals(0.25f to true, progress.resolve(supplied))
        assertEquals(0.44f to false, JobProgress.DONE.resolve(supplied))
    }
}
