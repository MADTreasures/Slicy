package io.github.madtreasures.slicy.printerlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusParserTest {
    private val status = StatusParser.parse(TestData.h2dPrint(), TestData.h2dVersion())

    @Test
    fun jobProgress() {
        assertEquals("RUNNING", status.gcodeState)
        assertTrue(status.isPrinting)
        assertFalse(status.isReadyForJob)
        assertEquals(42, status.percent)
        assertEquals(95, status.remainingMinutes)
        assertEquals(84, status.layer)
        assertEquals(200, status.totalLayers)
        assertEquals("Halterung", status.jobName)
        assertEquals("1712345678", status.jobId)
        assertEquals(100, status.preparePercent)
        assertEquals(0, status.stage)
        assertEquals("local", status.printType)
        assertEquals("-48dBm", status.wifiSignal)
    }

    @Test
    fun versionInfo() {
        assertEquals("Bambu Lab H2D", status.productName)
        assertEquals("01.02.00.00", status.firmware)
        assertEquals("", StatusParser.parse(TestData.h2dPrint(), null).productName)
    }

    @Test
    fun temperatures() {
        assertEquals(65, status.bedTemperature)
        assertEquals(65, status.bedTargetTemperature)
        assertEquals(38, status.chamberTemperature)
    }

    @Test
    fun twoNozzles() {
        assertTrue(status.isDualNozzle)
        assertEquals(NOZZLE_RIGHT, status.activeNozzleId)
        val right = status.nozzle(NOZZLE_RIGHT)!!
        assertEquals(0.4, right.diameter!!, 1e-9)
        assertEquals("HS01", right.typeCode)
        assertEquals("Standard", right.flowType)
        assertEquals(220, right.temperature)
        assertEquals(220, right.targetTemperature)
        assertEquals(1, right.loadedAmsId)
        assertEquals(2, right.loadedSlotId)
        val left = status.nozzle(NOZZLE_LEFT)!!
        assertEquals("High Flow", left.flowType)
        assertEquals(45, left.temperature)
        assertEquals(0, left.targetTemperature)
        assertNull(left.loadedAmsId)
        assertNull(left.loadedSlotId)
    }

    @Test
    fun extruderNumbering() {
        assertEquals(NOZZLE_LEFT, slicerExtruderToNozzle(1))
        assertEquals(NOZZLE_RIGHT, slicerExtruderToNozzle(2))
        assertEquals(1, nozzleToSlicerExtruder(NOZZLE_LEFT))
        assertEquals(2, nozzleToSlicerExtruder(NOZZLE_RIGHT))
    }

    @Test
    fun filamentSystems() {
        assertEquals(2, status.amsUnits.size)
        val first = status.amsUnits[0]
        assertEquals(0, first.id)
        assertEquals(3, first.kind)
        assertEquals(NOZZLE_LEFT, first.nozzleId)
        assertEquals(4, first.humidityLevel)
        assertEquals(4, first.trays.size)
        assertEquals(
            FilamentTray(amsId = 0, slotId = 0, loaded = true, type = "PLA", filamentId = "GFA00", name = "PLA Basic", color = "#FFFFFF", remaining = 80),
            first.trays[0],
        )
        assertFalse(first.trays[2].loaded)
        assertNull(first.trays[2].color)
        assertEquals(NOZZLE_RIGHT, status.amsUnits[1].nozzleId)
        assertEquals("#F72323", status.tray(1, 0)!!.color)
        assertEquals(-1, status.tray(1, 3)!!.remaining)
        assertNull(status.tray(2, 0))
    }

    @Test
    fun externalSpools() {
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        val right = status.tray(EXTERNAL_SPOOL_RIGHT, 0)!!
        assertTrue(right.loaded)
        assertTrue(right.isExternal)
        assertEquals("TPU", right.type)
        assertEquals("#FF6A13", right.color)
        assertFalse(status.tray(EXTERNAL_SPOOL_LEFT, 0)!!.loaded)
    }

    @Test
    fun traysByNozzle() {
        val left = status.traysForNozzle(NOZZLE_LEFT)
        assertEquals(listOf(0, 0, 0, 0, EXTERNAL_SPOOL_LEFT), left.map { it.amsId })
        val right = status.traysForNozzle(NOZZLE_RIGHT)
        assertEquals(listOf(1, 1, 1, 1, EXTERNAL_SPOOL_RIGHT), right.map { it.amsId })
    }

    @Test
    fun storageAndDeveloperMode() {
        assertEquals(StorageState.NORMAL, status.storage)
        assertEquals(true, status.acceptsLanCommands)

        val locked = StatusParser.parse(mergeJson(TestData.h2dPrint(), TestData.parse("""{"fun":"1AFFF9CFF","aux":"2000004"}""")))
        assertEquals(false, locked.acceptsLanCommands)
        assertEquals(StorageState.NONE, locked.storage)

        val readOnly = StatusParser.parse(mergeJson(TestData.h2dPrint(), TestData.parse("""{"aux":"2003004"}""")))
        assertEquals(StorageState.READ_ONLY, readOnly.storage)
    }

    @Test
    fun rejectedCommandIsRecognisedByItsHmsCode() {
        // 0500-0500-0001-0007: "MQTT command verification failed"
        val print = mergeJson(TestData.h2dPrint(), TestData.parse("""{"hms":[{"attr":83887360,"code":65543}]}"""))
        val parsed = StatusParser.parse(print)
        assertEquals(listOf("0500-0500-0001-0007"), parsed.hms.map { it.text })
        assertEquals(false, parsed.acceptsLanCommands)
    }

    @Test
    fun partialUpdatesAreMergedIntoTheFullReport() {
        var print = TestData.h2dPrint()
        print = mergeJson(print, TestData.parse("""{"command":"push_status","mc_percent":43,"device":{"extruder":{"state":18}}}"""))
        val updated = StatusParser.parse(print)
        assertEquals(43, updated.percent)
        assertEquals(NOZZLE_LEFT, updated.activeNozzleId)
        assertEquals(2, updated.nozzles.size)
        assertEquals("Halterung", updated.jobName)
        assertEquals(2, updated.amsUnits.size)
    }

    @Test
    fun externalSpoolLoadedInTheNozzle() {
        // "snow" 0xFF00: external spool; 0xFFFF and 0xFEFF: nothing loaded
        val print = mergeJson(
            TestData.h2dPrint(),
            TestData.parse("""{"device":{"extruder":{"info":[{"id":0,"hnow":0,"snow":65280,"temp":23},{"id":1,"hnow":1,"snow":65535,"temp":23}]}}}"""),
        )
        val parsed = StatusParser.parse(print)
        assertEquals(EXTERNAL_SPOOL_RIGHT, parsed.nozzle(NOZZLE_RIGHT)!!.loadedAmsId)
        assertEquals(0, parsed.nozzle(NOZZLE_RIGHT)!!.loadedSlotId)
        assertNull(parsed.nozzle(NOZZLE_LEFT)!!.loadedAmsId)
    }

    @Test
    fun olderSingleNozzlePrinter() {
        val print = TestData.parse(
            """{"gcode_state":"IDLE","nozzle_diameter":"0.4","nozzle_type":"hardened_steel","nozzle_temper":31.5,
               "nozzle_target_temper":0,"bed_temper":28.2,"bed_target_temper":0,"chamber_temper":27,"home_flag":256,
               "ams":{"ams":[{"id":"0","humidity":"3","tray":[{"id":"0","tray_type":"PLA","tray_color":"112233FF"}]}]},
               "vt_tray":{"id":"254","tray_type":"PETG","tray_color":"00FF00FF"}}""",
        )
        val parsed = StatusParser.parse(print)
        assertTrue(parsed.isReadyForJob)
        assertFalse(parsed.isDualNozzle)
        assertEquals(1, parsed.nozzles.size)
        assertEquals(31, parsed.nozzles[0].temperature)
        assertEquals(28, parsed.bedTemperature)
        assertEquals(27, parsed.chamberTemperature)
        assertEquals(StorageState.NORMAL, parsed.storage)
        assertNull(parsed.acceptsLanCommands)
        assertNull(parsed.activeNozzleId)
        // without the nozzle information every AMS and the single external spool feed the only nozzle
        assertEquals(listOf(0, EXTERNAL_SPOOL_RIGHT), parsed.traysForNozzle(NOZZLE_RIGHT).map { it.amsId })
        assertEquals("#112233", parsed.tray(0, 0)!!.color)
    }

    @Test
    fun emptyReport() {
        val parsed = StatusParser.parse(TestData.parse("{}"))
        assertEquals("", parsed.gcodeState)
        assertFalse(parsed.isReadyForJob)
        assertFalse(parsed.isPrinting)
        assertEquals(StorageState.UNKNOWN, parsed.storage)
        assertTrue(parsed.nozzles.isEmpty())
    }

    @Test
    fun flowTypeFromHotendCode() {
        assertEquals("Standard", StatusParser.flowType("HS01"))
        assertEquals("High Flow", StatusParser.flowType("HH01"))
        assertEquals("TPU High Flow", StatusParser.flowType("HU01"))
        assertEquals("", StatusParser.flowType("stainless_steel"))
        assertEquals("", StatusParser.flowType(""))
    }
}
