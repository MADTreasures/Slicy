package io.github.madtreasures.slicy.core

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.SlicerEngine
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /**
     * A 0.2 mm nozzle is not made for high flow, so that size does not offer the kind and the engine refuses it. The
     * kind of a rack, which is kept for every nozzle size, waits there and is back with a size that has it. A
     * printer with high flow hotends is taken over in one step from the 0.2 mm profile, and a kind that the size
     * of the printer does not have is left out. Nothing of it is reported as a failure.
     */
    @Test
    fun aKindOfHotendThatANozzleSizeLacksIsNeitherLostNorReported() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val repository = EngineRepository(app, Prefs(app))
        repository.start()
        val models = repository.awaitCatalog().printerModels
        val rack = models.single { it.shortName == "H2C" }
        val dual = models.single { it.shortName == "H2D" }
        fun quiet() = assertNull(runBlocking { withTimeoutOrNull(300) { repository.notices.first() } })
        try {
            repository.selectPrinter(rack, "0.4")
            repository.awaitCatalog()
            repository.setNozzleType(2, "High Flow")
            assertEquals("High Flow", repository.awaitCatalog().extruders.last().nozzleType)
            repository.selectPrinter(rack, "0.2")
            val fine = repository.awaitCatalog()
            assertEquals("0.2", fine.currentPrinter?.nozzle)
            assertEquals(listOf("Standard"), fine.extruders.last().nozzleTypes)
            assertEquals("Standard", fine.extruders.last().nozzleType)
            repository.selectPrinter(rack, "0.4")
            assertEquals("High Flow", repository.awaitCatalog().extruders.last().nozzleType)
            quiet()

            repository.selectPrinter(dual, "0.2")
            assertEquals(listOf("Standard", "Standard"), repository.awaitCatalog().extruders.map { it.nozzleType })
            repository.applyPrinterSetup(dual.presetFor("0.4")!!, mapOf(2 to "High Flow", 1 to "Standard"), null)
            val taken = repository.awaitCatalog()
            assertEquals("0.4", taken.currentPrinter?.nozzle)
            assertEquals(listOf("Standard", "High Flow"), taken.extruders.map { it.nozzleType })
            repository.applyPrinterSetup(dual.presetFor("0.2")!!, mapOf(2 to "High Flow", 1 to "Standard"), null)
            val left = repository.awaitCatalog()
            assertEquals("0.2", left.currentPrinter?.nozzle)
            assertEquals(listOf("Standard", "Standard"), left.extruders.map { it.nozzleType })
            quiet()
        } finally {
            runBlocking {
                SlicerEngine.run {
                    selectPrinter(dual.presetFor("0.4")!!)
                    setNozzleVolumeType(2, "Standard")
                    selectPrinter(rack.presetFor("0.4")!!)
                    setNozzleVolumeType(2, "Standard")
                }
            }
        }
    }

    /**
     * An older version took and saved a layer height of zero. The engine does not take it anymore: the start goes on
     * with the value of the profile, keeps what else was saved and says that something was reset.
     */
    @Test
    fun aSavedValueThatIsNotTakenAnymoreDoesNotBlockTheStart() {
        assumeTrue("needs -PslicyHostLib", !System.getProperty("slicy.hostLib").isNullOrBlank())
        val process = EngineSession.SCOPE_PROCESS
        val filament = EngineSession.filamentScope(0)
        val first = EngineRepository(app, Prefs(app))
        first.start()
        first.selectPrinter(first.awaitCatalog().printerModels.single { it.shortName == "A1 mini" })
        first.awaitCatalog()
        first.resetSettings(process)
        first.awaitCatalog()
        first.resetSettings(filament)
        first.awaitCatalog()
        try {
            val layerHeight = runBlocking { first.describeSettings(process, listOf("layer_height")) }.single().default
            val temperature = runBlocking { first.describeSettings(filament, listOf("nozzle_temperature")) }.single().default.toInt() + 5
            val prefs = Prefs(app)
            assertTrue(prefs.selections.filaments.isNotEmpty())
            prefs.selections = prefs.selections.copy(
                processOverrides = mapOf("layer_height" to "0", "wall_loops" to "5"),
                filamentOverrides = listOf(mapOf("filament_max_volumetric_speed" to "0", "nozzle_temperature" to "$temperature")),
            )

            val second = EngineRepository(app, prefs)
            second.start()
            second.awaitCatalog()
            val restored = runBlocking { second.describeSettings(process, listOf("layer_height", "wall_loops")) }
            assertEquals(layerHeight, restored[0].value)
            assertFalse(restored[0].modified)
            assertEquals("5", restored[1].value)
            val material = runBlocking { second.describeSettings(filament, listOf("filament_max_volumetric_speed", "nozzle_temperature")) }
            assertFalse(material[0].modified)
            assertEquals("$temperature", material[1].value)
            val warning = runBlocking { withTimeout(2000) { second.notices.first() } } as Notice.Failure
            assertEquals(R.string.profile_restored_default_info, warning.infoRes)
            // saved again without what was not taken
            assertEquals(mapOf("wall_loops" to "5"), prefs.selections.processOverrides)
            assertEquals(listOf(mapOf("nozzle_temperature" to "$temperature")), prefs.selections.filamentOverrides)

            // setting it again is refused with the app's own text, and the profile's value stays
            assertEquals(app.getString(R.string.settings_out_of_range), runBlocking { second.setSetting(process, "layer_height", "0") })
            assertEquals(layerHeight, runBlocking { second.describeSettings(process, listOf("layer_height")) }.single().value)
            assertEquals(null, runBlocking { second.setSetting(process, "layer_height", "0.12") })
            assertEquals("0.12", runBlocking { second.describeSettings(process, listOf("layer_height")) }.single().value)
        } finally {
            runBlocking {
                SlicerEngine.run {
                    resetSettings(process)
                    resetSettings(filament)
                }
            }
        }
    }
}
