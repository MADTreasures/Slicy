package io.github.madtreasures.slicy.core.foreign

import android.app.ActivityManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.ResourceInstaller
import io.github.madtreasures.slicy.engine.Brush
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.engine.PaintTool
import io.github.madtreasures.slicy.engine.Ray
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.engine.Vec3
import io.github.madtreasures.slicy.journey.TestModels
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ForeignPathsTest {
    @get:Rule val folder = TemporaryFolder()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val mib = 1024L * 1024

    @Test
    fun bothSystemMemoryAndFreeHeapLimitTheLoader() {
        val info = ActivityManager.MemoryInfo()
        assertEquals(128 * mib, foreignLoadBudget(info, 256 * mib))
        info.availMem = 3072 * mib
        assertEquals(2048 * mib, foreignLoadBudget(info, 300 * mib))
        assertEquals(256 * mib, foreignLoadBudget(info, 48 * mib))
        assertEquals(0L, foreignLoadBudget(info, 15 * mib))
        info.threshold = 3000 * mib
        assertEquals(8 * mib, foreignLoadBudget(info, 300 * mib))
        info.lowMemory = true
        assertEquals(0L, foreignLoadBudget(info, 300 * mib))
    }

    private suspend fun refused(file: File, problem: ForeignProblem) {
        try {
            loadForeignPaths(app, file) {}
            fail("Accepted ${file.name}")
        } catch (failure: ForeignFailure) {
            assertEquals(problem, failure.problem)
        }
    }

    @Test
    fun sizeAndMemoryChecksRejectBeforeParsing() = runBlocking {
        val file = folder.newFile("job.gcode")
        refused(file, ForeignProblem.BROKEN)
        RandomAccessFile(file, "rw").use { it.setLength(MAX_FOREIGN_GCODE_BYTES + 1) }
        refused(file, ForeignProblem.TOO_LARGE)
        file.writeText("G1 X1 Y1")
        val manager = checkNotNull(app.getSystemService(ActivityManager::class.java))
        shadowOf(manager).setMemoryInfo(ActivityManager.MemoryInfo().apply { lowMemory = true })
        refused(file, ForeignProblem.TOO_LARGE)
    }

    @Test
    fun foreignReadsFailuresAndCancellationLeaveTheOpenProjectSliceAndPaintAlone() = runBlocking {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val resources = ResourceInstaller.install(app)
        val box = folder.newFile("Local.stl").also { TestModels.cube(it, 14f) }
        val archive = folder.newFile("Local.gcode.3mf")
        val other = folder.newFile("Other.gcode").apply {
            writeText(
                "G28\nG90\nM83\nG1 Z0.2 F600\nG1 X10 Y10 F3000\nG1 X50 Y10 E2 F1200\nG1 X50 Y50 E2\n" +
                    "G1 Z0.4\nG1 X10 Y50 E2\nG1 X10 Y10 E2\nG1 Z0.6\nG1 X30 Y30 E1\n",
            )
        }
        val copy = SlicerEngine.run {
            initialize(resources, File(app.filesDir, "engine/data"), "en", logLevel = 1, threads = 2)
            selectPrinter("Bambu Lab H2D 0.4 nozzle")
            setFilaments(listOf(FilamentChoice("Bambu PLA Basic @BBL H2D", "#00AE42", 1)))
            openFile(box)
            importPending().objects.single().instances.single()
        }

        // Cancel a dashboard load while it is still behind a real slice on the engine queue.
        // The global cancel flag must not be set for that slice.
        val slicing = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val local = async {
            SlicerEngine.run {
                slice(archive) { _, _ ->
                    if (slicing.complete(Unit)) resume.await(10, TimeUnit.SECONDS)
                }
            }
        }
        withTimeout(30_000) { slicing.await() }
        val queued = launch(start = CoroutineStart.UNDISPATCHED) { loadForeignPaths(app, other) {} }
        queued.cancel()
        resume.countDown()
        assertTrue(local.await().printable)
        queued.join()
        assertTrue(queued.isCancelled)

        val original = archive.readBytes()
        val cut = folder.newFile("Cut.gcode")
        ZipFile(archive).use { zip ->
            val bytes = zip.getInputStream(zip.getEntry("Metadata/plate_1.gcode")).use { it.readBytes() }
            cut.writeBytes(bytes.copyOf(bytes.size - 100))
        }
        val (paths, marks) = SlicerEngine.run {
            val paths = toolpaths()
            assertTrue(paths.layerCount > 3)
            beginPainting(0, PaintKind.SEAM)
            val ray = Ray(Vec3(copy.min.x + 5, copy.min.y + 6, copy.max.z + 5), Vec3(0.0, 0.0, -1.0))
            assertTrue(paintStroke(0, ray, Brush(PaintTool.SPHERE, 1.5, 1), start = true).changed)
            assertTrue(endStroke())
            paths to paintDisplay().also { assertTrue(it.triangleCount > 0) }
        }

        refused(cut, ForeignProblem.BROKEN)
        refused(folder.newFile("Text.gcode").apply { writeText("not a print\n") }, ForeignProblem.BROKEN)

        // A cancellation while loading should stop the native reader, and should not leak
        // into the next operation. Wait at the native progress callback so the race is real.
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val active = launch {
            loadForeignPaths(app, other) { if (reading.complete(Unit)) release.await(10, TimeUnit.SECONDS) }
        }
        withTimeout(30_000) { reading.await() }
        active.cancel()
        release.countDown()
        active.join()
        assertTrue(active.isCancelled)

        val progress = mutableListOf<Int>()
        val foreign = loadForeignPaths(app, other) { progress.add(it) }
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f), foreign.layerZ, 0.00001f)
        assertEquals(0, progress.first())
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })

        SlicerEngine.run {
            assertArrayEquals(copy.matrix, scene().objects.single().instances.single().matrix, 0f)
            assertTrue(plates().plates.single().sliced)
            assertEquals(0, plates().toolpathsPlate)
            val after = toolpaths()
            assertArrayEquals(paths.positions, after.positions, 0f)
            assertArrayEquals(paths.layerZ, after.layerZ, 0f)
            assertArrayEquals(paths.indices, after.indices)
            val paint = checkNotNull(paintState())
            assertEquals(PaintKind.SEAM, paint.kind)
            assertEquals(1, paint.undoSteps)
            val display = paintDisplay()
            assertEquals(marks.revision, display.revision)
            assertArrayEquals(marks.positions, display.positions, 0f)
            assertArrayEquals(marks.indices, display.indices)
            assertArrayEquals(marks.ranges, display.ranges)
            assertTrue(paintUndo())
            endPainting(false)
        }
        assertArrayEquals(original, archive.readBytes())
    }
}
