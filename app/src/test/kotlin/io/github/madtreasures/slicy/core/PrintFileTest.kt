package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.SlicerEngine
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

    /** All that a print file holds, by the names of its parts. */
    protected fun partsOf(file: File): Map<String, ByteArray> = ZipFile(file).use { zip ->
        zip.entries().asSequence().associate { entry -> entry.name to zip.getInputStream(entry).use { it.readBytes() } }
    }

    /**
     * What the engine writes for the project as it is at this moment: the G-code of every plate with a
     * valid slice, and the model. For a project with several plates.
     */
    protected fun partsOfNow(): Map<String, ByteArray> {
        val file = File(folder.root, "now.gcode.3mf")
        runBlocking { SlicerEngine.run { exportPlates(file, withModel = true) } }
        return partsOf(file).also { file.delete() }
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
     * The print file is the one that the engine writes for the project as it is now, the model as
     * well as the G-code. What the send screen hands to the printer for a plate is that file and the
     * number of the plate in it.
     */
    protected fun EngineState.assertFileOfNow() {
        val now = partsOfNow()
        val held = partsOf(printFile)
        assertEquals(now.keys, held.keys)
        val others = now.keys.filterNot { now.getValue(it).contentEquals(held.getValue(it)) }
        assertEquals("the parts of the file that are not as the project is now", emptyList<String>(), others)
        for (plate in scene.plates) {
            val job = SendJob.of(this, plate.index) ?: continue
            assertTrue(job.printable)
            assertEquals(printFile, job.file)
            assertEquals(plate.index + 1, job.plate)
            assertTrue("Metadata/plate_${job.plate}.gcode" in held)
        }
    }

    /**
     * The model in the print file is older than the project. The results of [plates] are still
     * listed, but none of them counts as being in a file: nothing can be saved or sent. The file
     * itself still holds the G-code of exactly these plates, as their slices are now.
     */
    protected fun EngineState.assertWaiting(repo: EngineRepository, vararg plates: Int) {
        assertEquals("the plates with a result", plates.toSet(), slices.keys)
        assertNull("the plate on the screen has no result", slice)
        for (outcome in slices.values) {
            assertEquals(0L, outcome.result.size)
            assertEquals("", outcome.result.output)
        }
        for (plate in scene.plates) {
            assertFalse("plate ${plate.index + 1} can be sent", SendJob.selectable(this, plate.index))
            assertNull(SendJob.of(this, plate.index))
        }
        val target = File(folder.root, "not-saved.gcode.3mf")
        assertFalse("the file can be saved", runBlocking { repo.exportTo(Uri.fromFile(target)) })
        assertFalse(target.exists())
        assertEquals("the plates in the print file", plates.toSet(), platesInFile())
        val now = partsOfNow()
        for (plate in plates) assertArrayEquals(now.getValue("Metadata/plate_${plate + 1}.gcode"), gcodeInFile(plate))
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

/** Edits of the plates while the plate on the screen has no result: the print file waits until it is used. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrintFileEditsTest : PrintFileCase() {
    @Test
    fun editsBesideTheResultsWriteNoFileAndWhatIsSavedOrSentIsTheProjectAsItIs() {
        val repo = project(plates = 3)
        fun copyOn(plate: Int) = repo.state.value.scene.objects[0].instances.first { it.plate == plate }.index
        // The engine writes the file beside its place and the repository moves it there.
        val once = mapOf("pending.gcode.3mf" to 1, "plate.gcode.3mf" to 1)
        val nothing = emptyMap<String, Int>()
        val model = "3D/3dmodel.model"
        Appearances(output).use { files ->
            repo.slice()
            val first = repo.await()
            first.assertInFile(0)
            first.assertFileOfNow()
            val job = gcodeInFile(0)
            val before = partsOf(printFile)
            files.counted()

            // A plate without a result comes onto the screen. Its object is moved twice: no move writes
            // the file, which keeps the model of before the moves, and so nothing of it can be used.
            repo.selectPlate(1)
            repo.await().assertInFile(0)
            assertEquals(nothing, files.counted())
            val kept = printFile.readBytes()
            repeat(2) {
                repo.moveInstance(0, copyOn(1), 4.0, 0.0)
                val moved = repo.await()
                assertEquals("a move writes no file", nothing, files.counted())
                assertArrayEquals(kept, printFile.readBytes())
                moved.assertWaiting(repo, 0)
                val now = partsOfNow()
                val older = now.keys.filterNot { now.getValue(it).contentEquals(before.getValue(it)) }
                assertEquals("the parts of the file that are older than the project", listOf(model), older)
            }
            // Another plate without a result changes nothing about that.
            repo.selectPlate(2)
            repo.await().assertWaiting(repo, 0)
            assertEquals(nothing, files.counted())

            // The plate with the result is on the screen again, from where the file can be saved and
            // sent: it has been written, once, with the model as it is now and the same job.
            repo.selectPlate(0)
            val back = repo.await()
            assertEquals(once, files.counted().filterKeys { it in once })
            back.assertInFile(0)
            back.assertFileOfNow()
            assertArrayEquals("the same job", job, gcodeInFile(0))
            assertFalse("the moves are in the file", before.getValue(model).contentEquals(partsOf(printFile).getValue(model)))
            assertNotNull("the plate on the screen has its preview", back.slice!!.toolpaths)
            assertEquals("no new run", first.slice!!.serial, back.slice!!.serial)
            val saved = folder.newFile("saved.gcode.3mf")
            assertTrue(runBlocking { repo.exportTo(Uri.fromFile(saved)) })
            assertArrayEquals(printFile.readBytes(), saved.readBytes())

            // The file waits again, and the next slice writes it: once, with both jobs and the model of now.
            repo.selectPlate(2)
            repo.await().assertInFile(0)
            repo.moveInstance(0, copyOn(2), 0.0, 4.0)
            repo.await().assertWaiting(repo, 0)
            assertEquals(nothing, files.counted())
            repo.slice()
            val both = repo.await()
            assertEquals(once, files.counted().filterKeys { it in once })
            both.assertInFile(0, 2)
            both.assertFileOfNow()
            assertArrayEquals("the same job", job, gcodeInFile(0))

            // While the file waits, an edit takes the slice of the first plate away: the second plate gives
            // it its object. The job of the first plate is out of the file at once.
            repo.selectPlate(1)
            repo.await().assertInFile(0, 2)
            repo.renamePlate(0, "Left")
            repo.await().assertWaiting(repo, 0, 2)
            assertEquals(nothing, files.counted())
            repo.moveToPlate(0, copyOn(1), 0)
            val fewer = repo.await()
            assertEquals(listOf(false, false, true), fewer.scene.plates.map { it.sliced })
            assertEquals(once, files.counted().filterKeys { it in once })
            fewer.assertInFile(2)
            fewer.assertFileOfNow()

            // While the file waits, the empty second plate is removed: the plate with the result is the
            // second one now, and at once its job is in the file under that number.
            repo.addPlate()
            repo.await().assertWaiting(repo, 2)
            assertEquals(nothing, files.counted())
            repo.removePlate(1)
            val renumbered = repo.await()
            assertEquals(listOf(false, true, false), renumbered.scene.plates.map { it.sliced })
            assertEquals(once, files.counted().filterKeys { it in once })
            renumbered.assertInFile(1)
            renumbered.assertFileOfNow()

            // A change of the profile does not wait, also if it leaves the slices as they are.
            repo.renamePlate(0, "First")
            repo.await().assertWaiting(repo, 1)
            assertEquals(nothing, files.counted())
            val height = runBlocking { repo.describeSettings(EngineSession.SCOPE_PROCESS, listOf("layer_height")) }.single().value
            assertNull(runBlocking { repo.setSetting(EngineSession.SCOPE_PROCESS, "layer_height", height) })
            val same = repo.await()
            assertEquals(once, files.counted().filterKeys { it in once })
            same.assertInFile(1)
            same.assertFileOfNow()

            // While the file waits, a setting takes every slice away: no job stays in a file.
            repo.renamePlate(0, "Left")
            repo.await().assertWaiting(repo, 1)
            assertNull(runBlocking { repo.setSetting(EngineSession.SCOPE_PROCESS, "layer_height", "0.16") })
            val none = repo.await()
            assertEquals(listOf(false, false, false), none.scene.plates.map { it.sliced })
            assertEquals(emptySet<Int>(), none.slices.keys)
            assertFalse(printFile.exists())
            assertEquals(nothing, files.counted())
        }
    }
}

/** A run that was cancelled while the print file held the model of before some edits. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PrintFileCancelledAfterEditsTest : PrintFileCase() {
    @Test
    fun afterACancelNoFileWithAnOlderModelIsTakenForTheFileOfTheProject() {
        val repo = project(plates = 3)
        fun copyOn(plate: Int) = repo.state.value.scene.objects[0].instances.first { it.plate == plate }.index
        val third = app.getString(R.string.slicing_plate_progress, 3, 3)
        repo.slice()
        repo.await().assertInFile(0)
        repo.selectPlate(1)
        repo.await()
        repo.moveInstance(0, copyOn(1), 4.0, 0.0)
        repo.await().assertWaiting(repo, 0)
        repo.told()

        // The cancel comes while the third plate is about to be sliced: what is valid is written, with the model of now.
        repo.sliceAll()
        val sliced = repo.cancelAt { it.message.startsWith(third) }
        assertEquals(listOf(true, true, false), sliced.scene.plates.map { it.sliced })
        sliced.assertInFile(0, 1)
        sliced.assertFileOfNow()
        assertEquals(listOf(R.string.notice_cancelled), repo.told())

        // The file waits again, and this time the cancel comes while the file is written. The file of before
        // has the older model: it does not stay, and no result is shown that can be neither saved nor sent.
        repo.selectPlate(2)
        repo.await().assertInFile(0, 1)
        repo.moveInstance(0, copyOn(2), 0.0, 4.0)
        repo.await().assertWaiting(repo, 0, 1)
        repo.sliceAll()
        val stopped = repo.cancelAt { it.percent in 86..99 }
        assertEquals(listOf(true, true, true), stopped.scene.plates.map { it.sliced })
        assertEquals(emptySet<Int>(), stopped.slices.keys)
        assertNull(stopped.slice)
        assertFalse(printFile.exists())
        assertFalse("nothing is left of the writing", File(output, "pending.gcode.3mf").exists())
        assertEquals(listOf(R.string.notice_cancelled), repo.told())

        // The engine has kept what it sliced: the next run only writes the file.
        repo.sliceAll()
        val all = repo.await()
        all.assertInFile(0, 1, 2)
        all.assertFileOfNow()
        assertEquals(emptyList<Int>(), repo.told())
    }
}
