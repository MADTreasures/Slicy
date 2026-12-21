package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.journey.TestModels
import java.io.Closeable
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.StandardWatchEventKinds
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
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
        if (plates > 1) {
            repo.setCopies(0, plates)
            repo.await()
            for (copy in 1 until plates) {
                repo.moveToPlate(0, copy)
                repo.await()
            }
        }
        val state = repo.await()
        assertEquals(List(plates) { 1 }, state.scene.plates.map { it.instances })
        assertEquals(0, state.scene.currentPlate)
        return repo
    }

    /** The plates (0-based) whose G-code the print file holds. */
    protected fun platesInFile(): Set<Int> = ZipFile(printFile).use { zip ->
        zip.entries().asSequence().map { it.name }.filter { it.endsWith(".gcode") }
            .map { it.removePrefix("Metadata/plate_").removeSuffix(".gcode").toInt() - 1 }.toSet()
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
