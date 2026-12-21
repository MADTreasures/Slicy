package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.journey.TestModels
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

/** Exercise the plate-scoped repository operations with the real engine and real project files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PlateRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun EngineRepository.await(): EngineState {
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

    private fun EngineState.assertPlates(vararg indices: Int) {
        assertEquals(indices.toSet(), slices.keys)
        val file = slices.values.first().file
        assertEquals(file.length(), slices.values.first().result.size)
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().map { it.name }.filter { it.endsWith(".gcode") }.toSet()
            assertEquals(indices.map { "Metadata/plate_${it + 1}.gcode" }.toSet(), entries)
        }
    }

    @Test
    fun copyOverflowPlateSpecificScalingAndPartialSlicingKeepTheArchiveInSync() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val app: Application = ApplicationProvider.getApplicationContext()
        val repo = EngineRepository(app, Prefs(app))
        repo.start()
        repo.await()
        val file = folder.newFile("Block.stl")
        TestModels.cube(file, 200f)
        repo.open(listOf(Uri.fromFile(file)))
        assertTrue(repo.await().scene.allInside)
        repo.setCopies(0, 2)
        assertEquals(1, repo.await().pendingCopies)
        repo.moveOutsideToNewPlates()
        val spread = repo.await()
        assertEquals(0, spread.pendingCopies)
        assertEquals(listOf(1, 1), spread.scene.plates.map { it.instances })

        repo.selectPlate(1)
        repo.await()
        repo.select(0)
        assertEquals(1, repo.await().selectedInstance)
        // A newly placed copy belongs to the source plate's scale, even if a different
        // copy of the same object lives on an earlier plate.
        repo.setScale(0, 0.95)
        assertEquals(190.0, repo.await().scene.objects.single().size.x, 0.001)
        repo.setCopies(0, 2)
        assertEquals(1, repo.await().pendingCopies)
        repo.moveOutsideToNewPlates()
        val copies = repo.await().scene.objects.single().instances
        assertEquals(0.95, copies.single { it.plate == 2 }.scale.x, 0.001)
        assertEquals(1.0, copies.single { it.plate == 0 }.scale.x, 0.001)
        repo.removePlate(2)
        assertEquals(1, repo.await().scene.currentPlate)
        repo.setScale(0, 0.05)
        assertEquals(10.0, repo.await().scene.objects.single().size.x, 0.001)
        repo.slice()
        val one = repo.await()
        one.assertPlates(1)
        val serial = one.slice!!.serial
        assertTrue(serial > 0)
        repo.selectPlate(0)
        val first = repo.await()
        assertNull(first.slice)
        assertEquals(200.0, first.scene.objects.single().size.x, 0.001)
        assertNull(first.slices.getValue(1).toolpaths)
        assertNotNull(first.slices.getValue(1).layerHeights)
        repo.setScale(0, 0.06)
        assertEquals(serial, repo.await().slices.getValue(1).serial)
        repo.sliceAll()
        val both = repo.await()
        both.assertPlates(0, 1)
        val next = both.slice!!.serial
        assertTrue(next > serial)
        assertEquals(next, both.slices.getValue(1).serial)

        // Keep the engine occupied until cancellation, so even the fastest host runs the same case.
        val bytes = both.slices.getValue(0).file.readBytes()
        val release = CountDownLatch(1)
        CoroutineScope(SlicerEngine.dispatcher).launch { release.await(60, TimeUnit.SECONDS) }
        try {
            repo.sliceAll()
            repo.cancel()
            assertTrue(repo.state.value.busy?.cancelling == true)
        } finally {
            release.countDown()
        }
        val canceled = repo.await()
        canceled.assertPlates(0, 1)
        assertEquals(next, canceled.slice!!.serial)
        assertArrayEquals(bytes, canceled.slices.getValue(0).file.readBytes())

        // The first plate can no longer be printed, but the second plate is still printable.
        repo.moveInstance(0, 0, 1_000.0, 0.0)
        repo.await().assertPlates(1)
        repo.sliceAll()
        val partial = repo.await()
        assertNotNull(partial.scene.plates.first().sliceError)
        assertNull(partial.slice)
        partial.assertPlates(1)
        repo.clearPlate()
        val cleared = repo.await()
        assertEquals(listOf(0, 1), cleared.scene.plates.map { it.instances })
        assertEquals(1, cleared.meshes.size)
        repo.sliceAll()
        val preview = repo.await()
        assertEquals(1, preview.scene.currentPlate)
        assertNotNull(preview.slice?.toolpaths)
        repo.removePlate(0)
        val last = repo.await()
        last.assertPlates(0)
        assertEquals(0, last.scene.currentPlate)
        assertEquals(10f, last.slice!!.layerHeights!!.last(), 0.001f)
    }

    /** The title says all there is to say about an empty plate; the engine's sentence below it was English only. */
    @Test
    fun anEmptyPlateIsReportedByItsTitleAlone() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val app: Application = ApplicationProvider.getApplicationContext()
        val repo = EngineRepository(app, Prefs(app))
        repo.start()
        repo.await()
        // (the engine outlives a test: whatever an earlier one left on the plate goes)
        repo.clearPlate()
        repo.await()
        repo.slice()
        repo.await()
        val failure = runBlocking { withTimeout(5_000) { repo.notices.first { it is Notice.Failure } } } as Notice.Failure
        assertEquals(R.string.error_empty_plate, failure.titleRes)
        assertEquals("", failure.detail)
    }
}
