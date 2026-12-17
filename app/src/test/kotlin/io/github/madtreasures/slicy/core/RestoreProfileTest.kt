package io.github.madtreasures.slicy.core

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.SlicerEngine
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Exercise Android preferences, packaged profiles and the actual native engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RestoreProfileTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun EngineRepository.awaitCatalog(): Catalog {
        val start = System.nanoTime()
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val snapshot = state.value
            if (snapshot.busy == null) {
                assertEquals(snapshot.startError, EngineStatus.READY, snapshot.status)
                return snapshot.catalog
            }
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(180)) { "Engine still busy: ${snapshot.busy}" }
            Thread.sleep(10)
        }
    }

    @Test
    fun stalePresetsFallBackAndTheNextStartRestoresTheCorrectProfileAndRacks() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val prefs = Prefs(app)
        assertTrue(prefs.profileUntouched)
        prefs.selections = Selections(
            printerModelId = "N1", nozzle = "9.9", printer = "Removed printer preset",
            bedType = "Unknown plate", process = "Removed process", processOverrides = mapOf("wall_loops" to "9"),
            filaments = listOf(FilamentChoice("Removed material", "#FF0000", 1)),
            hotends = listOf(HotendChoice("N1", 5, "", "Unknown kind", 999)),
        )
        assertFalse(prefs.profileUntouched)
        val first = EngineRepository(app, prefs)
        first.start()
        val defaults = first.awaitCatalog()
        assertEquals(16, defaults.printerModels.size)
        assertEquals("A1 mini", defaults.currentModel?.shortName)
        assertEquals("0.4", defaults.currentPrinter?.nozzle)
        assertTrue(defaults.bedTypes.any { it.key == defaults.bedType })
        assertTrue(defaults.processes.any { it.name == defaults.process })
        assertFalse(defaults.processModified)
        assertTrue(defaults.projectFilaments.all { defaults.filamentPreset(it.preset) != null })
        val warning = runBlocking { withTimeout(2000) { first.notices.first() } } as Notice.Failure
        assertEquals(R.string.profile_restored_default_info, warning.infoRes)
        assertEquals(defaults.printer, prefs.selections.printer)
        assertTrue(prefs.selections.hotends.isEmpty())

        val rack = defaults.printerModels.single { it.shortName == "H2C" }
        first.selectPrinter(rack)
        assertEquals(rack.name, first.awaitCatalog().printerModel)
        first.setNozzleType(2, "High Flow")
        assertEquals("High Flow", first.awaitCatalog().extruders.last().nozzleType)
        first.setNozzleCount(2, 3)
        assertEquals(3, first.awaitCatalog().extruders.last().nozzleCount)

        first.selectPrinter(defaults.printerModel, "0.6")
        val mini = first.awaitCatalog()
        assertEquals("0.6", mini.currentPrinter?.nozzle)
        first.selectProcess(mini.processes.first { it.name != mini.process }.name)
        val process = first.awaitCatalog().process
        first.setBedType(mini.bedTypes.first { it.key != mini.bedType }.key)
        val bed = first.awaitCatalog().bedType
        first.setFilaments(listOf(FilamentChoice(mini.projectFilaments.first().preset, "#123456", 1)))
        val materials = first.awaitCatalog().projectFilaments
        assertEquals("#123456", materials.single().color)

        // Erase the live inventory, so values can only return from Android preferences.
        runBlocking {
            SlicerEngine.run {
                selectPrinter(rack)
                setNozzleVolumeType(2, "Standard")
                setNozzleCount(2, 6)
                selectPrinter("Bambu Lab H2D 0.4 nozzle")
            }
        }
        val second = EngineRepository(app, Prefs(app))
        second.start()
        val restored = second.awaitCatalog()
        assertEquals(mini.printer, restored.printer)
        assertEquals(bed, restored.bedType)
        assertEquals(process, restored.process)
        assertEquals(materials, restored.projectFilaments)
        second.selectPrinter(rack)
        val restoredRack = second.awaitCatalog().extruders.last()
        assertEquals(3, restoredRack.nozzleCount)
        assertEquals("High Flow", restoredRack.nozzleType)
    }
}
