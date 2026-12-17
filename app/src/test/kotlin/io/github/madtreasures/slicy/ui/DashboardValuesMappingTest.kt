package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.history.JobTracker
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.HmsEntry
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StatusParser
import io.github.madtreasures.slicy.printerlink.StorageKind
import io.github.madtreasures.slicy.printerlink.StorageState
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** From the printer's merged report to the values shared by the dashboard and full screen. */
class DashboardValuesMappingTest {
    private fun model(status: PrinterStatus, savedCode: String = ""): DashboardModel {
        val printer = SavedPrinter("a", "", "192.168.1.50", "S1", "", model = savedCode)
        return dashboardModel(PrintersState(true, listOf(printer), printer.id, LinkState.Online, status))
    }

    private fun sample(name: String): PrinterStatus {
        val directory = System.getProperty("slicy.samples")
        assumeTrue("needs -PslicySamples=<mock_data>", !directory.isNullOrBlank())
        val sample = Json.parseToJsonElement(File(directory, "MOCK-$name.json").readText()).jsonObject
        val print = sample.getValue("pushall").jsonObject.getValue("print").jsonObject
        val version = sample.getValue("get_version").jsonObject.getValue("info").jsonObject
        return StatusParser.parse(print, version)
    }

    private fun DashboardModel.readings(
        nozzles: List<Int>, bed: Int, chamber: Int?,
        partFan: Int, auxFan: Int?, chamberFan: Int?,
        medium: StorageKind, state: StorageState,
    ) {
        assertEquals(nozzles.mapIndexed { i, t -> NozzleReading(i + 1, t) }, this.nozzles)
        assertEquals(bed, bedTemperature)
        assertEquals(chamber, chamberTemperature)
        assertEquals(chamber != null, hasChamberSensor)
        assertEquals(partFan, fanPercent)
        assertEquals(auxFan, auxFanPercent)
        assertEquals(chamberFan, chamberFanPercent)
        assertEquals(medium, storageKind)
        assertEquals(state, storage)
    }

    private fun DashboardModel.printing(percent: Int, layer: Int, total: Int, minutes: Int, extruder: Int, unit: Int, slot: Int) {
        assertEquals(DashboardPhase.PRINTING, phase)
        assertEquals(percent, this.percent)
        assertEquals(percent / 100f, progress!!, 0.0001f)
        assertEquals(layer, this.layer)
        assertEquals(total, totalLayers)
        assertEquals(minutes, remainingMinutes)
        assertEquals(extruder, activeExtruder)
        assertEquals(unit, activeTray?.amsId)
        assertEquals(slot, activeTray?.slotId)
        assertEquals("PETG", activeTray?.type)
    }

    @Test
    fun a1OmitsTheDummyChamberAndShowsAmsLite() {
        val page = model(sample("A1"))
        page.readings(listOf(27), 29, null, 0, null, null, StorageKind.SD_CARD, StorageState.NORMAL)
        assertFalse(page.hasAuxFan || page.hasChamberFan)
        assertEquals("AMS lite", page.amsUnits.single().name)
        assertEquals(4, page.amsUnits.single().trays.size)
        assertNull(page.activeTray)
        assertNull(page.percent)
    }

    @Test
    fun p1pUsesOnlyTheExternalSpool() {
        val status = sample("P1PNOAMS")
        val page = model(status)
        page.readings(listOf(25), 23, null, 0, 0, 0, StorageKind.SD_CARD, StorageState.NORMAL)
        assertTrue(page.amsUnits.isEmpty())
        assertEquals(EXTERNAL_SPOOL_RIGHT, page.externalSpools.single().amsId)
        assertEquals(100, page.percent)
        assertNull(page.activeTray)
        assertEquals(page.externalSpools.single(), model(status.copy(gcodeState = "RUNNING")).activeTray)
    }

    @Test
    fun x1cKeepsTheNamesAndEmptySlotsOfMixedUnits() {
        val page = model(sample("X1CMULTIAMS"))
        page.readings(listOf(26), 23, 25, 0, 0, 0, StorageKind.SD_CARD, StorageState.NORMAL)
        assertEquals(listOf("AMS", "AMS", "AMS 2 Pro", "AMS HT"), page.amsUnits.map { it.name })
        assertEquals(listOf(4, 4, 4, 1), page.amsUnits.map { it.trays.size })
        assertFalse(page.amsUnits[2].trays.first().loaded)
        assertEquals("PA-CF", page.amsUnits.last().trays.single().type)
    }

    @Test
    fun h2cHasTwoPrintingNozzlesEvenWithARack() {
        val page = model(sample("H2C"))
        page.readings(listOf(40, 44), 53, 35, 0, 0, 0, StorageKind.USB, StorageState.NONE)
        assertEquals(DashboardPhase.FAILED, page.phase)
        assertNull(page.percent)
        assertNull(page.activeTray)
        assertEquals("AMS 2 Pro", page.amsUnits.single().name)
        assertTrue(page.amsUnits.single().trays.none { it.loaded })
    }

    @Test
    fun p2sTellsAnUnreportedChamberFanFromAnIdleAuxiliaryFan() {
        val page = model(sample("P2S"))
        page.readings(listOf(254), 70, 47, 90, 0, null, StorageKind.USB, StorageState.NORMAL)
        assertTrue(page.hasAuxFan && page.hasChamberFan)
        page.printing(64, 170, 305, 62, extruder = 1, unit = 0, slot = 3)
    }

    @Test
    fun x2dPrintsFromTheLeftNozzle() {
        val page = model(sample("X2D"))
        page.readings(listOf(250, 50), 70, 38, 80, 10, 70, StorageKind.USB, StorageState.NONE)
        page.printing(98, 129, 140, 2, extruder = 1, unit = 0, slot = 1)
    }

    @Test
    fun h2dPrintsFromTheSecondAmsOnTheRight() {
        val page = model(sample("H2D"))
        page.readings(listOf(47, 245), 70, 35, 0, 0, 30, StorageKind.USB, StorageState.NORMAL)
        assertEquals(listOf("AMS 2 Pro", "AMS 2 Pro"), page.amsUnits.map { it.name })
        page.printing(6, 1, 200, 549, extruder = 2, unit = 1, slot = 3)
    }

    @Test
    fun aPartialDualReportCannotSubstituteTheOtherNozzleOrSpool() {
        val print = Json.parseToJsonElement(
            """{"gcode_state":"RUNNING","device":{"extruder":{"state":18,"info":[{"id":0,"temp":210,"snow":65280}]}},
                "vir_slot":[{"id":255,"tray_type":"PLA"}]}""",
        ).jsonObject
        val status = StatusParser.parse(print, modelHint = "O1D")
        val page = model(status)
        assertEquals(listOf(NozzleReading(1, null), NozzleReading(2, 210)), page.nozzles)
        assertEquals(1, page.activeExtruder)
        assertNull(page.activeTray)
        assertNull(model(status.copy(activeNozzleId = null)).activeTray)
        assertTrue(page.hasChamberSensor && page.hasAuxFan && page.hasChamberFan)
        assertNull(page.bedTemperature)
        assertNull(page.chamberTemperature)
        assertNull(page.fanPercent)
        assertNull(page.auxFanPercent)
        assertNull(page.chamberFanPercent)
        assertNull(page.percent)
        assertNull(page.progress)
        assertEquals(StorageState.UNKNOWN, page.storage)
    }

    @Test
    fun aLiveStorageDeviceOverridesTheModelAndSavedHintsFilterDummyReadings() {
        val print = Json.parseToJsonElement(
            """{"gcode_state":"IDLE","device":{"storage":[{"name":"USB"}]},"chamber_temper":5,"fan_gear":0}""",
        ).jsonObject
        val page = model(StatusParser.parse(print), savedCode = "N1")
        assertEquals(StorageKind.USB, page.storageKind)
        assertNull(page.chamberTemperature)
        assertNull(page.auxFanPercent)
        assertNull(page.chamberFanPercent)
        assertEquals(0, page.fanPercent)
    }

    @Test
    fun aHotendRackKeepsItsInletsAndBuiltInAms() {
        for ((code, kind, name) in listOf(Triple("N10", 6, "AMS 3H"), Triple("N11", 7, "AMS 3P"))) {
            val print = Json.parseToJsonElement(
                """{"gcode_state":"RUNNING","device":{"extruder":{"state":1,"info":[{"id":0,"snow":64768}]}},
                    "vir_slot":[{"id":253,"tray_type":"PLA"}],
                    "ams":{"ams":[{"id":${if (kind == 6) 32 else 36},"info":"$kind","tray":[{"id":0}]}]}}""",
            ).jsonObject
            val page = model(StatusParser.parse(print, modelHint = code))
            assertEquals(name, page.amsUnits.single().name)
            assertEquals(0, page.amsUnits.single().trays.single().slotId)
            assertEquals(page.rackSpools.single(), page.activeTray)
            assertEquals(1, page.activeExtruder)
        }
    }

    @Test
    fun theFirstLayerAndCompletionUseTheSameProgressAsTheHero() {
        val running = PrinterStatus(gcodeState = "RUNNING", totalLayers = 120)
        assertEquals(0, model(running).percent)
        assertEquals(0f, model(running).progress!!, 0f)
        val finished = model(running.copy(gcodeState = "FINISH", layer = 117, percent = 99))
        assertEquals(120, finished.layer)
        assertEquals(100, finished.percent)
        assertEquals(1f, finished.progress!!, 0f)
        val stopped = running.copy(gcodeState = "FAILED", printError = JobTracker.PRINT_CANCELLED)
        assertTrue(model(stopped).cancelled)
        assertFalse(model(stopped.copy(printError = 0)).cancelled)
    }

    @Test
    fun aJobErrorWinsOverACancellationInThePrintersMessages() {
        val cancelMessage = HmsEntry(0x0500_0300L, 0x0001_400EL)
        val report = PrinterStatus(gcodeState = "FAILED", hms = listOf(cancelMessage))
        assertTrue(model(report).cancelled)
        val failure = model(report.copy(printError = 0x0700_8001))
        assertEquals(DashboardPhase.FAILED, failure.phase)
        assertFalse(failure.cancelled)
        assertTrue("0700-8001" in failure.messages)
        assertFalse(model(report.copy(gcodeState = "PREPARE", printError = JobTracker.TASK_CANCELLED)).cancelled)
    }
}
