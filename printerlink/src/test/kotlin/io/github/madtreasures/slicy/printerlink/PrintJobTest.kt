package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrintJobTest {
    @Test
    fun fileNamesAreMadeSafeForThePrinter() {
        assertEquals("Mein_Wuerfel_2.gcode.3mf", PrintJob.remoteFileName("Mein Würfel (2).stl"))
        assertEquals("benchy.gcode.3mf", PrintJob.remoteFileName("/sdcard/Download/benchy.gcode.3mf"))
        assertEquals("benchy.gcode.3mf", PrintJob.remoteFileName("C:\\Users\\x\\benchy.3MF"))
        assertEquals("print.gcode.3mf", PrintJob.remoteFileName("..."))
        assertEquals("print.gcode.3mf", PrintJob.remoteFileName(""))
        assertEquals("print.gcode.3mf", PrintJob.remoteFileName("模型.3mf"))
        assertEquals("Gross_Strasse.gcode.3mf", PrintJob.remoteFileName("Groß & Straße.stl"))
        val long = PrintJob.remoteFileName("a".repeat(200) + ".stl")
        assertEquals(60 + ".gcode.3mf".length, long.length)
        assertTrue(PrintJob.remoteFileName("a b\r\nc.stl").none { it.isWhitespace() })
    }

    @Test
    fun startCommandForTwoNozzlesWithAms() {
        val command = PrintJob.startCommand(
            sequenceId = "41000",
            fileName = "halter.gcode.3mf",
            plateIndex = 1,
            filamentCount = 4,
            sources = mapOf(0 to FilamentSource(1, 2), 2 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0), 3 to FilamentSource(128, 0)),
            options = PrintOptions(
                bedLeveling = Calibration.ON,
                flowCalibration = Calibration.OFF,
                nozzleOffsetCalibration = Calibration.AUTO,
                timelapse = true,
            ),
            dualNozzle = true,
            jobId = "123456",
        )
        assertEquals(setOf("print"), command.keys)
        val print = command.obj("print")!!
        assertEquals("project_file", print.str("command"))
        assertEquals("41000", print.str("sequence_id"))
        assertEquals("Metadata/plate_1.gcode", print.str("param"))
        assertEquals("ftp://halter.gcode.3mf", print.str("url"))
        assertEquals("halter.gcode.3mf", print.str("file"))
        assertEquals("halter", print.str("subtask_name"))
        assertEquals("", print.str("md5"))
        for (key in listOf("project_id", "subtask_id", "task_id")) assertEquals("123456", print.str(key))
        assertEquals(JsonPrimitive(true), print["timelapse"])
        assertEquals(JsonPrimitive(true), print["bed_leveling"])
        assertEquals(JsonPrimitive(1), print["auto_bed_leveling"])
        assertEquals(JsonPrimitive(false), print["flow_cali"])
        assertEquals(JsonPrimitive(0), print["extrude_cali_flag"])
        assertEquals(JsonPrimitive(2), print["nozzle_offset_cali"])
        assertEquals(JsonPrimitive(true), print["use_ams"])
        assertEquals(TestData.parse("""{"m":[6,-1,-1,128]}""")["m"], print["ams_mapping"])
        assertEquals(
            TestData.parse(
                """{"m":[{"ams_id":1,"slot_id":2},{"ams_id":255,"slot_id":255},{"ams_id":255,"slot_id":0},{"ams_id":128,"slot_id":0}]}""",
            )["m"],
            print["ams_mapping2"],
        )
    }

    @Test
    fun startCommandWithExternalSpoolsOnly() {
        val command = PrintJob.startCommand(
            sequenceId = "1",
            fileName = "a.gcode.3mf",
            plateIndex = 2,
            filamentCount = 2,
            sources = mapOf(0 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0), 1 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0)),
            options = PrintOptions(),
            dualNozzle = false,
            jobId = "7",
            urlStyle = PrintJob.UrlStyle.PATH_STYLE,
        )
        val print = command.obj("print")!!
        assertEquals("Metadata/plate_2.gcode", print.str("param"))
        assertEquals("ftp:///a.gcode.3mf", print.str("url"))
        assertEquals(JsonPrimitive(false), print["use_ams"])
        assertEquals(JsonPrimitive(0), print["nozzle_offset_cali"])
        assertEquals(JsonPrimitive(2), print["auto_bed_leveling"])
        assertEquals(JsonPrimitive(false), print["bed_leveling"])
        assertEquals(listOf(-1, -1), (print["ams_mapping"] as JsonArray).map { it.jsonPrimitive.content.toInt() })
        assertEquals(
            listOf(254 to 0, 255 to 0),
            (print["ams_mapping2"] as JsonArray).map { it.jsonObject.int("ams_id")!! to it.jsonObject.int("slot_id")!! },
        )
    }

    @Test
    fun jobNumbers() {
        assertEquals("1", PrintJob.newJobId(0))
        assertEquals("1", PrintJob.newJobId(2_147_483_647L))
        val id = PrintJob.newJobId()
        assertTrue(id.toLong() in 1..2_147_483_646L)
    }

    @Test
    fun spoolsAreSuggestedByMaterialNozzleAndColour() {
        val status = StatusParser.parse(TestData.h2dPrint())
        val filaments = listOf(
            JobFilament(0, "PLA", "#F01010", "GFA00", NOZZLE_RIGHT), // red PLA on the right: AMS 1 slot 0
            JobFilament(1, "PLA", "#FFFFFF", "GFA00", NOZZLE_LEFT), // white PLA on the left: AMS 0 slot 0
            JobFilament(2, "PETG", "#00FF00", "GFG00", NOZZLE_LEFT), // only one PETG, black: AMS 0 slot 1
            JobFilament(3, "TPU", "#FF6A13", "GFU01", NOZZLE_RIGHT), // external spool on the right
            JobFilament(4, "ABS", "#FFFFFF", "GFB00", NOZZLE_LEFT), // ABS is only available on the right
            JobFilament(5, "PLA-S", "#FFFFFF", "GFS02", NOZZLE_LEFT), // support material is not plain PLA
        )
        val sources = PrintJob.suggestSources(filaments, status)
        assertEquals(FilamentSource(1, 0), sources[0])
        assertEquals(FilamentSource(0, 0), sources[1])
        assertEquals(FilamentSource(0, 1), sources[2])
        assertEquals(FilamentSource(EXTERNAL_SPOOL_RIGHT, 0), sources[3])
        assertFalse(sources.containsKey(4))
        assertEquals(FilamentSource(0, 3), sources[5])
    }

    @Test
    fun twoFilamentsDoNotShareASpoolIfAnotherOneFits() {
        val status = StatusParser.parse(TestData.h2dPrint())
        val filaments = listOf(
            JobFilament(0, "PLA", "#F72323", "GFA00", NOZZLE_RIGHT),
            JobFilament(1, "PLA", "#F72323", "GFA00", NOZZLE_RIGHT),
        )
        val sources = PrintJob.suggestSources(filaments, status)
        assertEquals(FilamentSource(1, 0), sources[0])
        assertEquals(2, sources.values.toSet().size)
    }

    @Test
    fun colourDistance() {
        assertEquals(0.0, PrintJob.colorDistance("#FFFFFF", "ffffff"), 1e-9)
        assertTrue(PrintJob.colorDistance("#000000", "#FFFFFF") > 440)
        assertEquals(300.0, PrintJob.colorDistance(null, "#FFFFFF"), 1e-9)
        assertTrue(PrintJob.sameMaterial(" pla ", "PLA"))
        assertFalse(PrintJob.sameMaterial("PLA-S", "PLA"))
    }
}
