package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.BedSize
import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.ExtruderInfo
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.FilamentPreset
import io.github.madtreasures.slicy.engine.PrinterModel
import io.github.madtreasures.slicy.engine.PrinterModelPreset
import io.github.madtreasures.slicy.engine.PrinterPreset
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StatusParser
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PrinterSyncFamiliesTest {
    private val printers = PrinterModels.all.filterNot { it.code == "O1C" }.map {
        val sizes = listOf("0.4", "0.6")
        PrinterModel(
            it.name, it.code, it.series.name, sizes, "0.4", sizes.map { size -> PrinterModelPreset(size, "${it.name} $size nozzle") },
            it.nozzleCount, List(it.nozzleCount) { 1 }, if (it.nozzleCount == 2 && it.code != "N6") 2 else 1,
            BedSize(256.0, 256.0, 256.0), "corexy", emptyList(), "", serialPrefixes = listOf(it.serialPrefix),
        )
    }

    private fun catalog(code: String, nozzle: String = "0.4"): Catalog {
        val model = printers.single { it.modelId == code }
        return Catalog.EMPTY.copy(
            printerModels = printers,
            printer = model.presetFor(nozzle)!!,
            printerModel = model.name,
            printerModelId = model.modelId,
            printers = model.presets.map { PrinterPreset(it.name, model.name, it.nozzle) },
            extruders = (1..model.nozzleCount).map { ExtruderInfo(it, nozzle.toDouble(), "Standard", listOf("Standard", "High Flow")) },
            mainExtruder = model.mainExtruder,
            filaments = listOf("PLA", "PETG", "ABS", "ASA", "PA-CF", "PLA-S", "PETG-CF", "TPU").map {
                FilamentPreset(it, it, it, "Generic", "", false, 190, 260)
            },
        )
    }

    private fun active(code: String, status: PrinterStatus = PrinterStatus(), serial: String = "", product: String = ""): PrintersState {
        val saved = SavedPrinter("local", "", "192.168.1.15", serial, "", model = code, product = product)
        return PrintersState(true, listOf(saved), saved.id, LinkState.Online, status)
    }

    private fun sample(name: String): PrinterStatus {
        val directory = System.getProperty("slicy.samples")
        assumeTrue("needs -PslicySamples=<mock_data>", !directory.isNullOrBlank())
        val sample = Json.parseToJsonElement(File(directory, "MOCK-$name.json").readText()).jsonObject
        val print = sample.getValue("pushall").jsonObject.getValue("print").jsonObject
        val info = sample.getValue("get_version").jsonObject.getValue("info").jsonObject
        return StatusParser.parse(print, info)
    }

    @Test
    fun statusOfEachFamilyMapsToItsOwnNozzlesAndMaterials() {
        fun check(name: String, code: String, extruders: List<Int>): List<FilamentChoice> {
            val status = sample(name)
            val catalog = catalog(code)
            val state = active(code, status)
            assertEquals(name, code, PrinterSync.profileModel(state, catalog)?.modelId)
            assertNull(name, PrinterSync.profileSwitch(state, catalog))
            val setup = PrinterSync.nozzles(status, catalog)!!
            assertEquals(name, catalog.printer, setup.printerPreset)
            assertEquals(name, catalog.extruders.map { it.index }.toSet(), setup.description.keys)
            val choices = PrinterSync.filaments(status, catalog)
            assertEquals(name, extruders, choices.map { it.extruder })
            return choices
        }
        // AMS lite followed by the external spool.
        assertEquals(
            listOf("#76D9F4", "#FFF144", "#FF80FF", "#0ACC38", "#FFFFFF"),
            check("A1", "N2S", List(5) { 1 }).map { it.color },
        )
        assertEquals(FilamentChoice("PETG", "#BCBCBC", 1), check("P1PNOAMS", "C11", listOf(1)).single())
        // Three AMS units and the single slot of an AMS HT.
        assertEquals("PA-CF", check("X1CMULTIAMS", "BL-P001", List(12) { 1 }).last().preset)
        assertTrue(check("H2C", "O1C2", emptyList()).isEmpty())
        assertEquals("PETG", check("P2S", "N7", List(4) { 1 }).last().preset)
        assertEquals("PLA", check("X2D", "N6", List(4) { 1 }).first().preset)
        assertEquals("PETG-CF", check("H2D", "O1D", List(4) { 1 } + List(4) { 2 })[6].preset)
        assertEquals(listOf("TPU", "PLA"), check("H2DEXTSPOOLACTIVE", "O1D", List(12) { 1 } + listOf(2, 2, 2, 1)).takeLast(2).map { it.preset })
    }

    @Test
    fun onlyLoadedRackInletsAreAddedToTheSingleExtruder() {
        val status = sample("H3C")
        val catalog = catalog("N10")
        assertEquals(7, status.rackSpools.size)
        assertEquals(2, PrinterSync.filaments(status, catalog).size)
        val loaded = status.rackSpools.first().copy(loaded = true, type = "PLA", color = "#123456")
        val withRack = status.copy(rackSpools = listOf(loaded) + status.rackSpools.drop(1))
        val choices = PrinterSync.filaments(withRack, catalog)
        assertEquals(3, choices.size)
        assertEquals(FilamentChoice("PLA", "#123456", 1), choices.last())
    }

    @Test
    fun anUnassignedAmsUsesTheModelsMainExtruder() {
        val tray = FilamentTray(0, 0, true, "PLA", "", "", "#FF0000", -1)
        val status = PrinterStatus(amsUnits = listOf(AmsUnit(0, 1, null, null, listOf(tray))))
        assertEquals(1, PrinterSync.filaments(status, catalog("N6")).single().extruder)
        assertEquals(2, PrinterSync.filaments(status, catalog("O1D")).single().extruder)
    }

    @Test
    fun modelAliasesAndSavedDataResolveBeforeAStatusArrives() {
        val h2d = catalog("O1D")
        assertNull(PrinterSync.profileSwitch(PrintersState(), h2d))
        assertNull(PrinterSync.profileSwitch(active("O1D-V2"), h2d))
        assertNull(PrinterSync.profileSwitch(active("unknown"), h2d))
        assertEquals("N2S", PrinterSync.modelCode(active("A11", product = "Bambu Lab H2D")))
        assertEquals("O1C2", PrinterSync.modelCode(active("O1C")))
        assertEquals("BL-P001", PrinterSync.modelCode(active("3DPrinter-X1-Carbon")))
        assertEquals("N1", PrinterSync.profileModel(active("", serial = "03000000000"), h2d)?.modelId)
        assertEquals("N6", PrinterSync.profileModel(active("", product = "Bambu Lab X2D"), h2d)?.modelId)
        assertEquals(ProfileSwitch("Bambu Lab H2C", "0.4"), PrinterSync.profileSwitch(active("O1C2-V2"), h2d))
    }

    @Test
    fun theLivePrinterWinsAndCanAlsoOfferJustADiameterChange() {
        val status = sample("P2S")
        val printer = active("O1D", status)
        assertEquals(ProfileSwitch("Bambu Lab P2S", "0.4"), PrinterSync.profileSwitch(printer, catalog("O1D")))
        val oldCatalog = catalog("N6").copy(printerModels = printers.filterNot { it.modelId == "N7" })
        assertNull(PrinterSync.profileSwitch(printer, oldCatalog))
        assertEquals(ProfileSwitch("Bambu Lab P2S", "0.4"), PrinterSync.profileSwitch(printer, catalog("N7", "0.6")))
        val larger = status.copy(nozzles = listOf(status.nozzles.single().copy(diameter = 0.6)))
        assertEquals(ProfileSwitch("Bambu Lab P2S", "0.6"), PrinterSync.profileSwitch(active("O1D", larger), catalog("O1D")))
        val mixed = PrinterStatus(nozzles = listOf(0.4, 0.6).mapIndexed { i, size -> Nozzle(i, size, "", "", null, null, null, null) })
        assertNull(PrinterSync.profileSwitch(active("O1D", mixed), catalog("O1D")))
    }
}
