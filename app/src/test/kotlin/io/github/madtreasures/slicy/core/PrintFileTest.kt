package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.journey.TestModels
import io.github.madtreasures.slicy.ui.SendJob
import java.io.Closeable
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The print file with the real engine: when it is written and what it holds then. Every class has
 * its own process and so its own engine.
 */
abstract class PrintFileCase {
    @get:Rule val folder = TemporaryFolder()

    protected val app: Application get() = ApplicationProvider.getApplicationContext()
    protected val output: File get() = File(app.filesDir, "output")
    protected val printFile: File get() = File(output, "plate.gcode.3mf")

    protected fun EngineRepository.await(): EngineState {
        val start = System.nanoTime()
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val current = state.value
            if (current.busy == null) {
                assertEquals(current.startError, EngineStatus.READY, current.status)
                return current
            }
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(180)) { "Engine still busy: ${current.busy}" }
            Thread.sleep(10)
        }
    }

    /** A project with a small cube on each of [plates] plates. The first plate is the current one. */
    protected fun project(plates: Int): EngineRepository {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val repo = EngineRepository(app, Prefs(app))
        repo.start()
        repo.await()
        val file = folder.newFile("Cube.stl")
        TestModels.cube(file, 10f)
        repo.open(listOf(Uri.fromFile(file)))
        repo.await()
        repo.spread(plates)
        return repo
    }

    /** Gives the only plate of the project, with its one cube, [plates] - 1 more plates with a copy of the cube each. */
    protected fun EngineRepository.spread(plates: Int) {
        if (plates > 1) {
            setCopies(0, plates)
            await()
            for (copy in 1 until plates) {
                moveToPlate(0, copy)
                await()
            }
        }
        val state = await()
        assertEquals(List(plates) { 1 }, state.scene.plates.map { it.instances })
        assertEquals(0, state.scene.currentPlate)
    }

    /** The plates (0-based) whose G-code the print file holds. */
    protected fun platesInFile(): Set<Int> = ZipFile(printFile).use { zip ->
        zip.entries().asSequence().map { it.name }.filter { it.endsWith(".gcode") }
            .map { it.removePrefix("Metadata/plate_").removeSuffix(".gcode").toInt() - 1 }.toSet()
    }

    /** The G-code of a plate (0-based) as the print file holds it. */
    protected fun gcodeInFile(plate: Int): ByteArray = ZipFile(printFile).use { zip ->
        zip.getInputStream(zip.getEntry("Metadata/plate_${plate + 1}.gcode")).use { it.readBytes() }
    }

    /**
     * The results on the screen are those of [plates] and no others, and each of them is in the
     * print file: it can be saved, and it can be sent if the plate may be printed.
     */
    protected fun EngineState.assertInFile(vararg plates: Int) {
        assertEquals("the plates with a result", plates.toSet(), slices.keys)
        assertTrue("the print file is there", printFile.isFile)
        assertEquals("the plates in the print file", plates.toSet(), platesInFile())
        for (outcome in slices.values) {
            assertEquals(printFile, outcome.file)
            assertEquals(printFile.length(), outcome.result.size)
        }
        for (plate in scene.plates) assertEquals("plate ${plate.index + 1} can be sent", plate.index in plates, SendJob.selectable(this, plate.index))
        assertEquals(scene.currentPlate in plates, slice != null)
        assertFalse("nothing is left of the writing", File(output, "pending.gcode.3mf").exists())
    }

    /**
     * Cancels the running task from this thread, as the user interface does, at the first progress for
     * which [moment] holds. The engine waits in its report until the cancel has been asked for: the
     * same case on every machine.
     */
    protected fun EngineRepository.cancelAt(moment: (Busy) -> Boolean): EngineState {
        val caller = Thread.currentThread()
        val reached = CountDownLatch(1)
        val asked = CountDownLatch(1)
        // Not dispatched: this runs where the state changes, which is inside the report of the engine.
        val watcher = CoroutineScope(Dispatchers.Unconfined).launch {
            state.first { it.busy?.let(moment) == true }
            reached.countDown()
            if (Thread.currentThread() !== caller) asked.await(60, TimeUnit.SECONDS)
        }
        try {
            val start = System.nanoTime()
            while (reached.count > 0) {
                shadowOf(Looper.getMainLooper()).idle()
                check(state.value.busy != null || reached.count == 0L) { "The task was over before the moment to cancel it came" }
                check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(180)) { "Engine still busy: ${state.value.busy}" }
                Thread.sleep(1)
            }
            cancel()
            assertTrue(state.value.busy?.cancelling == true)
        } finally {
            asked.countDown()
            watcher.cancel()
        }
        return await()
    }

    /** What the user has been told since the last question: the texts of the remarks and the titles of the failures. */
    protected fun EngineRepository.told(): List<Int> = runBlocking {
        buildList {
            while (true) {
                val notice = withTimeoutOrNull(100) { notices.first() } ?: break
                add(
                    when (notice) {
                        is Notice.Message -> notice.textRes
                        is Notice.Failure -> notice.titleRes
                    },
                )
            }
        }
    }

    /** Counts the files that appear in a directory. A file that gets its name by being renamed appears as well. */
    protected class Appearances(private val directory: File) : Closeable {
        private val service = FileSystems.getDefault().newWatchService()

        init {
            directory.mkdirs()
            directory.toPath().register(service, StandardWatchEventKinds.ENTRY_CREATE)
        }

        /** How often each name has appeared since the last question. The engine writes a file under other names first. */
        fun counted(): Map<String, Int> {
            // The system reports in order: once the mark is here, everything before it is here as well.
            val mark = File(directory, "mark-${System.nanoTime()}")
            mark.createNewFile()
            mark.delete()
            val seen = HashMap<String, Int>()
            while (true) {
                val key = checkNotNull(service.poll(30, TimeUnit.SECONDS)) { "no word about ${mark.name}" }
                val events = key.pollEvents()
                key.reset()
                for (event in events) {
                    check(event.kind() == StandardWatchEventKinds.ENTRY_CREATE) { "lost count: ${event.kind()}" }
                    val name = event.context().toString()
                    if (name == mark.name) return seen
                    seen.merge(name, event.count(), Int::plus)
                }
            }
        }

        override fun close() = service.close()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrintFileWritesTest : PrintFileCase() {
    @Test
    fun slicingAPlateWritesThePrintFileOnceAlsoWhenTheProjectHasSeveralPlates() {
        val repo = project(plates = 2)
        // The engine writes the file beside its place and the repository moves it there.
        val once = mapOf("pending.gcode.3mf" to 1, "plate.gcode.3mf" to 1)
        Appearances(output).use { files ->
            // One plate of two: the file of all plates is the only one that is written.
            repo.slice()
            val first = repo.await()
            assertEquals(setOf(0), first.slices.keys)
            assertEquals(printFile.length(), first.slices.getValue(0).result.size)
            assertEquals(setOf(0), platesInFile())
            assertEquals(once, files.counted().filterKeys { it in once })

            repo.selectPlate(1)
            repo.await()
            assertEquals(emptyMap<String, Int>(), files.counted())
            repo.slice()
            val second = repo.await()
            assertEquals(setOf(0, 1), second.slices.keys)
            assertEquals(setOf(0, 1), platesInFile())
            assertEquals(once, files.counted().filterKeys { it in once })

            // The only plate of a project: the file that the slice itself writes is the print file.
            repo.removePlate(1)
            repo.await()
            files.counted()
            repo.slice()
            val only = repo.await()
            assertEquals(setOf(0), only.slices.keys)
            assertEquals(printFile.length(), only.slices.getValue(0).result.size)
            assertEquals(setOf(0), platesInFile())
            assertEquals(once, files.counted().filterKeys { it in once })
        }
    }
}

/** The finished plates of a run that was cancelled while it sliced. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrintFileCancelledSlicingTest : PrintFileCase() {
    @Test
    fun whatWasSlicedBeforeTheCancelIsWrittenAndShownWithItsPreview() {
        val repo = project(plates = 3)
        val third = app.getString(R.string.slicing_plate_progress, 3, 3)
        repo.told()

        // Nothing has been sliced yet. The cancel comes when the third plate is about to be sliced.
        repo.sliceAll()
        val fresh = repo.cancelAt { it.message.startsWith(third) }
        assertEquals(listOf(true, true, false), fresh.scene.plates.map { it.sliced })
        fresh.assertInFile(0, 1)
        assertNotNull("the plate on the screen has its preview", fresh.slice!!.toolpaths)
        assertNotNull(fresh.slices.getValue(1).layerHeights)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())

        // The first plate is ready to be sent and the second has been changed since. The cancel comes
        // after the second plate has been sliced again.
        repo.selectPlate(1)
        repo.await()
        repo.setScale(0, 1.2)
        repo.await().assertInFile(0)
        val ready = gcodeInFile(0)
        repo.sliceAll()
        val again = repo.cancelAt { it.message.startsWith(third) }
        assertEquals(listOf(true, true, false), again.scene.plates.map { it.sliced })
        again.assertInFile(0, 1)
        assertArrayEquals("the plate that was ready is the same job", ready, gcodeInFile(0))
        assertNotNull("the plate on the screen has its preview", again.slice!!.toolpaths)
        assertEquals(12.0, again.slice!!.result.height, 0.5)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())
    }
}

/** A run that was cancelled while it wrote the print file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrintFileCancelledWritingTest : PrintFileCase() {
    @Test
    fun aCancelWhileTheFileIsWrittenLeavesTheFileOfBeforeAndShowsNoResultWithoutAFile() {
        val repo = project(plates = 3)
        repo.told()

        // Nothing was sliced before. The cancel comes while the file of the three plates is written.
        repo.sliceAll()
        val none = repo.cancelAt { it.percent in 86..99 }
        assertEquals(listOf(true, true, true), none.scene.plates.map { it.sliced })
        assertEquals("no result is shown that can be neither saved nor sent", emptySet<Int>(), none.slices.keys)
        assertNull(none.slice)
        assertFalse(printFile.exists())
        assertFalse("nothing is left of the writing", File(output, "pending.gcode.3mf").exists())
        assertEquals(listOf(R.string.notice_cancelled), repo.told())

        // The engine has kept what it sliced: the next run only writes the file.
        repo.sliceAll()
        val all = repo.await()
        all.assertInFile(0, 1, 2)
        assertNotNull("the plate on the screen has its preview", all.slice!!.toolpaths)
        assertEquals(emptyList<Int>(), repo.told())

        // The first plate stays as it is and the other two are changed: the file holds the first one.
        for (plate in 1..2) {
            repo.selectPlate(plate)
            repo.await()
            repo.setScale(0, 1.2)
            repo.await()
        }
        repo.selectPlate(0)
        repo.await().assertInFile(0)
        val ready = printFile.readBytes()

        // The two are sliced again, and the cancel comes while the file of all three is written.
        repo.sliceAll()
        val stopped = repo.cancelAt { it.percent in 86..99 }
        assertEquals(listOf(true, true, true), stopped.scene.plates.map { it.sliced })
        stopped.assertInFile(0)
        assertArrayEquals("the file that was ready is untouched", ready, printFile.readBytes())
        assertNotNull("the plate on the screen has its preview", stopped.slice!!.toolpaths)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())

        repo.sliceAll()
        val again = repo.await()
        again.assertInFile(0, 1, 2)
        assertTrue(again.slice!!.serial > stopped.slice!!.serial)
        assertEquals(emptyList<Int>(), repo.told())
    }
}

/** A cancel that comes when the slicing is done. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrintFileLateCancelTest : PrintFileCase() {
    @Test
    fun aCancelAfterTheSlicingLeavesTheWholeResultWithItsPreview() {
        val repo = project(plates = 1)
        repo.told()

        // The only plate of a project: the cancel comes while the slice writes its file, which nothing stops.
        repo.slice()
        val only = repo.cancelAt { it.percent in 96..99 }
        only.assertInFile(0)
        assertNotNull("the plate on the screen has its preview", only.slice!!.toolpaths)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())

        // Three plates, the last one on the screen. The file of all of them has been written, and the cancel
        // comes before the previews are read: that of the plate on the screen is the last of them.
        repo.spread(3)
        repo.selectPlate(2)
        repo.await()
        repo.sliceAll()
        var written = false
        val all = repo.cancelAt { busy ->
            if (busy.percent == 100) written = true
            written && busy.percent < 0
        }
        all.assertInFile(0, 1, 2)
        assertNotNull("the plate on the screen has its preview", all.slice!!.toolpaths)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())
    }
}
