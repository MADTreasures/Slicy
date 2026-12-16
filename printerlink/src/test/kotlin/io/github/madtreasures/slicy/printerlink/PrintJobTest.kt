package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

    // ---- all printer families ----

    private fun printer(code: String, amsKinds: Map<Int, Int> = emptyMap()) =
        PrinterCapabilities.of(PrinterModels.byCode(code)).copy(amsKinds = amsKinds)

    private fun start(
        printer: PrinterCapabilities,
        sources: Map<Int, FilamentSource> = mapOf(0 to FilamentSource(0, 1)),
        options: PrintOptions = PrintOptions(),
        filamentCount: Int = sources.keys.maxOrNull()?.plus(1) ?: 0,
        plateIndex: Int? = null,
    ) = (
        if (plateIndex == null) {
            PrintJob.startCommand("5", "cube.gcode.3mf", filamentCount, sources, options, printer, "9")
        } else {
            PrintJob.startCommand("5", "cube.gcode.3mf", filamentCount, sources, options, printer, "9", plateIndex)
        }
        ).obj("print")!!

    private fun flatMapping(print: JsonObject) = (print["ams_mapping"] as JsonArray).map { it.jsonPrimitive.content.toInt() }

    private fun detailedMapping(print: JsonObject) =
        (print["ams_mapping2"] as JsonArray).map { it.jsonObject.int("ams_id")!! to it.jsonObject.int("slot_id")!! }

    private val h2dSources = mapOf(0 to FilamentSource(1, 2), 2 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0), 3 to FilamentSource(128, 0))
    private val h2dOptions = PrintOptions(Calibration.ON, Calibration.OFF, Calibration.AUTO, timelapse = true)

    // What an H2D gets, character by character.
    private val h2dCommand =
        """{"print":{"sequence_id":"41000","command":"project_file","param":"Metadata/plate_1.gcode",""" +
            """"url":"ftp://halter.gcode.3mf","file":"halter.gcode.3mf","md5":"","bed_type":"auto","timelapse":true,""" +
            """"bed_leveling":true,"auto_bed_leveling":1,"flow_cali":false,"extrude_cali_flag":0,"extrude_cali_manual_mode":0,""" +
            """"nozzle_offset_cali":2,"vibration_cali":false,"layer_inspect":true,"use_ams":true,"subtask_name":"halter",""" +
            """"profile_id":"0","project_id":"123456","subtask_id":"123456","task_id":"123456","ams_mapping":[6,-1,-1,128],""" +
            """"ams_mapping2":[{"ams_id":1,"slot_id":2},{"ams_id":255,"slot_id":255},{"ams_id":255,"slot_id":0},{"ams_id":128,"slot_id":0}]}}"""

    @Test
    fun h2dCommandKeepsItsExactForm() {
        val command = PrintJob.startCommand("41000", "halter.gcode.3mf", 1, 4, h2dSources, h2dOptions, dualNozzle = true, jobId = "123456")
        assertEquals(h2dCommand, command.toString())
    }

    @Test
    fun h2dGetsTheSameCommandFromItsCapabilities() {
        val reported = StatusParser.parse(TestData.h2dPrint(), TestData.h2dVersion()).capabilities
        val fromTable = PrinterCapabilities.of(PrinterModels.byCode("O1D"))
        for (printer in listOf(reported, fromTable)) {
            val command = PrintJob.startCommand("41000", "halter.gcode.3mf", 4, h2dSources, h2dOptions, printer, "123456")
            assertEquals(h2dCommand, command.toString())
        }
        // and for every other choice of options and spools
        val sources = mapOf(0 to FilamentSource(0, 3), 1 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0), 4 to FilamentSource(1, 0), 5 to FilamentSource(129, 0))
        for (bed in Calibration.values()) for (flow in Calibration.values()) for (offset in Calibration.values()) for (timelapse in listOf(false, true)) {
            val options = PrintOptions(bed, flow, offset, timelapse)
            for (plate in 1..3) {
                val old = PrintJob.startCommand("7", "a b.gcode.3mf", plate, 7, sources, options, dualNozzle = true, jobId = "11")
                val new = PrintJob.startCommand("7", "a b.gcode.3mf", 7, sources, options, reported, "11", plate)
                assertEquals(old.toString(), new.toString())
            }
        }
    }

    @Test
    fun h2dCommandStaysTheSameWithANozzleMapping() {
        // The H2D has no hotend rack: Bambu Studio neither asks it for a nozzle mapping nor
        // sends one to it (SelectMachine.cpp), so a table given by mistake changes nothing.
        val reported = StatusParser.parse(TestData.h2dPrint(), TestData.h2dVersion()).capabilities
        val fromTable = PrinterCapabilities.of(PrinterModels.byCode("O1D"))
        for (printer in listOf(reported, fromTable)) {
            for (mapping in listOf(null, emptyList(), listOf(16, 17), List(40) { it })) {
                val command = PrintJob.startCommand("41000", "halter.gcode.3mf", 4, h2dSources, h2dOptions, printer, "123456", nozzleMapping = mapping)
                assertEquals(h2dCommand, command.toString())
                val onPlate = PrintJob.startCommand("41000", "halter.gcode.3mf", 4, h2dSources, h2dOptions, printer, "123456", 1, mapping)
                assertEquals(h2dCommand, onPlate.toString())
            }
        }
    }

    @Test
    fun plateNumber() {
        assertEquals("Metadata/plate_1.gcode", start(printer("O1D")).str("param"))
        assertEquals("Metadata/plate_1.gcode", start(printer("N2S")).str("param"))
        assertEquals("Metadata/plate_3.gcode", start(printer("N2S"), plateIndex = 3).str("param"))
        assertEquals("Metadata/plate_12.gcode", start(printer("O1D"), plateIndex = 12).str("param"))
        // there is no plate 0
        assertEquals("Metadata/plate_1.gcode", start(printer("O1D"), plateIndex = 0).str("param"))
        assertEquals("Metadata/plate_1.gcode", start(printer("O1D"), plateIndex = -4).str("param"))
    }

    @Test
    fun firstGenerationPrintersGetOnOrOff() {
        for (code in listOf("BL-P001", "BL-P002", "C13", "N1", "N2S")) {
            val automatic = start(printer(code))
            assertEquals(code, JsonPrimitive(true), automatic["bed_leveling"])
            assertEquals(code, JsonPrimitive(1), automatic["auto_bed_leveling"])
            assertEquals(code, JsonPrimitive(true), automatic["flow_cali"])
            assertEquals(code, JsonPrimitive(1), automatic["extrude_cali_flag"])
            assertEquals(code, JsonPrimitive(0), automatic["nozzle_offset_cali"])

            val off = start(printer(code), options = PrintOptions(Calibration.OFF, Calibration.OFF, Calibration.ON))
            assertEquals(code, JsonPrimitive(false), off["bed_leveling"])
            assertEquals(code, JsonPrimitive(0), off["auto_bed_leveling"])
            assertEquals(code, JsonPrimitive(false), off["flow_cali"])
            assertEquals(code, JsonPrimitive(0), off["extrude_cali_flag"])
            assertEquals(code, JsonPrimitive(0), off["nozzle_offset_cali"])
        }
    }

    @Test
    fun p1SeriesHasNoFlowCalibration() {
        for (code in listOf("C11", "C12")) {
            for (wanted in Calibration.values()) {
                val print = start(printer(code), options = PrintOptions(Calibration.ON, wanted, Calibration.AUTO))
                assertEquals(JsonPrimitive(false), print["flow_cali"])
                assertEquals(JsonPrimitive(0), print["extrude_cali_flag"])
                assertEquals(JsonPrimitive(true), print["bed_leveling"])
                assertEquals(JsonPrimitive(1), print["auto_bed_leveling"])
                assertEquals(JsonPrimitive(0), print["nozzle_offset_cali"])
            }
        }
    }

    @Test
    fun newerPrintersCanDecideThemselves() {
        for (code in listOf("O1D", "O1E", "O1S", "N7", "O1C2", "N6", "N9", "N10", "N11")) {
            val automatic = start(printer(code))
            assertEquals(code, JsonPrimitive(false), automatic["bed_leveling"])
            assertEquals(code, JsonPrimitive(2), automatic["auto_bed_leveling"])
            assertEquals(code, JsonPrimitive(false), automatic["flow_cali"])
            assertEquals(code, JsonPrimitive(2), automatic["extrude_cali_flag"])
            val on = start(printer(code), options = PrintOptions(Calibration.ON, Calibration.ON, Calibration.ON))
            assertEquals(code, JsonPrimitive(true), on["bed_leveling"])
            assertEquals(code, JsonPrimitive(1), on["auto_bed_leveling"])
            assertEquals(code, JsonPrimitive(true), on["flow_cali"])
            assertEquals(code, JsonPrimitive(1), on["extrude_cali_flag"])
        }
    }

    @Test
    fun nozzleOffsetCalibrationOnlyWhereThePrinterHasIt() {
        val options = PrintOptions(nozzleOffsetCalibration = Calibration.ON)
        for (code in listOf("O1D", "O1E", "O1C2", "N6", "N10", "N11")) {
            assertEquals(code, JsonPrimitive(1), start(printer(code), options = options)["nozzle_offset_cali"])
            assertEquals(code, JsonPrimitive(2), start(printer(code))["nozzle_offset_cali"])
        }
        for (code in listOf("BL-P001", "BL-P002", "C13", "C11", "C12", "N1", "N2S", "O1S", "N7", "N9", "Q9Z")) {
            assertEquals(code, JsonPrimitive(0), start(printer(code), options = options)["nozzle_offset_cali"])
        }
    }

    @Test
    fun everyFamilyGetsTheSameFieldsAndAddress() {
        val expected = listOf(
            "sequence_id", "command", "param", "url", "file", "md5", "bed_type", "timelapse", "bed_leveling", "auto_bed_leveling",
            "flow_cali", "extrude_cali_flag", "extrude_cali_manual_mode", "nozzle_offset_cali", "vibration_cali", "layer_inspect",
            "use_ams", "subtask_name", "profile_id", "project_id", "subtask_id", "task_id", "ams_mapping", "ams_mapping2",
        )
        for (model in PrinterModels.all + PrinterModels.generic("Q9Z")) {
            val print = start(PrinterCapabilities.of(model))
            assertEquals(model.code, expected, print.keys.toList())
            assertEquals(model.code, "project_file", print.str("command"))
            assertEquals(model.code, "ftp://cube.gcode.3mf", print.str("url"))
            assertEquals(model.code, "cube.gcode.3mf", print.str("file"))
            assertEquals(model.code, "cube", print.str("subtask_name"))
            assertEquals(model.code, "auto", print.str("bed_type"))
            assertEquals(model.code, JsonPrimitive(false), print["vibration_cali"])
            assertEquals(model.code, JsonPrimitive(true), print["layer_inspect"])
            assertEquals(model.code, JsonPrimitive(true), print["use_ams"])
            assertEquals(model.code, listOf(1), flatMapping(print))
            assertEquals(model.code, listOf(0 to 1), detailedMapping(print))
            for (key in listOf("project_id", "subtask_id", "task_id")) assertEquals("9", print.str(key))
        }
    }

    @Test
    fun otherAddressFormsCanBeChosen() {
        assertEquals("ftp://a.gcode.3mf", PrintJob.fileUrl("a.gcode.3mf", PrintJob.UrlStyle.HOST_STYLE))
        assertEquals("ftp:///a.gcode.3mf", PrintJob.fileUrl("a.gcode.3mf", PrintJob.UrlStyle.PATH_STYLE))
        assertEquals("file:///sdcard/a.gcode.3mf", PrintJob.fileUrl("a.gcode.3mf", PrintJob.UrlStyle.SD_CARD_FILE))
        val card = printer("C12").copy(urlStyle = PrintJob.UrlStyle.SD_CARD_FILE)
        assertEquals("file:///sdcard/cube.gcode.3mf", start(card).str("url"))
        assertEquals("cube.gcode.3mf", start(card).str("file"))
        val path = printer("N7").copy(urlStyle = PrintJob.UrlStyle.PATH_STYLE)
        assertEquals("ftp:///cube.gcode.3mf", start(path).str("url"))
    }

    @Test
    fun uploadGoesToTheRootOfTheStorage() {
        for (model in PrinterModels.all + PrinterModels.generic()) assertEquals("/cube.gcode.3mf", PrintJob.uploadPath("cube.gcode.3mf", model))
    }

    @Test
    fun externalSpoolOfSingleNozzlePrintersIsAlways255() {
        // these printers report their only spool holder as 254, but a job has to name it 255
        for (code in listOf("BL-P001", "C11", "C12", "N1", "N2S", "O1S", "N7", "N9", "Q9Z")) {
            val print = start(printer(code), sources = mapOf(0 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0)), filamentCount = 2)
            assertEquals(code, listOf(-1, -1), flatMapping(print))
            assertEquals(code, listOf(255 to 0, 255 to 255), detailedMapping(print))
            assertEquals(code, JsonPrimitive(false), print["use_ams"])
        }
        // with two nozzles 254 is the left spool holder
        for (code in listOf("O1D", "O1E", "O1C2", "N6")) {
            val print = start(printer(code), sources = mapOf(0 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0), 1 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0)))
            assertEquals(code, listOf(-1, -1), flatMapping(print))
            assertEquals(code, listOf(254 to 0, 255 to 0), detailedMapping(print))
            assertEquals(code, JsonPrimitive(false), print["use_ams"])
        }
    }

    @Test
    fun amsSlotsOfTheOlderPrinters() {
        // up to four units of four slots: unit * 4 + slot
        val sources = mapOf(0 to FilamentSource(0, 0), 1 to FilamentSource(0, 3), 2 to FilamentSource(1, 0), 3 to FilamentSource(3, 3))
        for (code in listOf("BL-P001", "C12", "N2S")) {
            val print = start(printer(code, mapOf(0 to AmsUnit.KIND_AMS, 1 to AmsUnit.KIND_AMS, 3 to AmsUnit.KIND_AMS_LITE)), sources)
            assertEquals(code, listOf(0, 3, 4, 15), flatMapping(print))
            assertEquals(code, listOf(0 to 0, 0 to 3, 1 to 0, 3 to 3), detailedMapping(print))
            assertEquals(code, JsonPrimitive(true), print["use_ams"])
        }
        // mixed with the external spool, and a filament of the project that is not printed
        val mixed = start(printer("C12"), mapOf(0 to FilamentSource(0, 2), 3 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0)))
        assertEquals(listOf(2, -1, -1, -1), flatMapping(mixed))
        assertEquals(listOf(0 to 2, 255 to 255, 255 to 255, 255 to 0), detailedMapping(mixed))
        assertEquals(JsonPrimitive(true), mixed["use_ams"])
        // an AMS HT is named by its own number
        val dryer = start(printer("BL-P001", mapOf(128 to AmsUnit.KIND_AMS_HT, 129 to AmsUnit.KIND_AMS_HT)), mapOf(0 to FilamentSource(129, 0)))
        assertEquals(listOf(129), flatMapping(dryer))
        assertEquals(listOf(129 to 0), detailedMapping(dryer))
    }

    @Test
    fun amsSlotsOfTheNewerFilamentSystems() {
        // the AMS lite of the A2L counts from 24
        val a2l = start(printer("N9", mapOf(16 to AmsUnit.KIND_AMS_LITE_A2)), mapOf(0 to FilamentSource(16, 0), 1 to FilamentSource(16, 3)))
        assertEquals(listOf(24, 27), flatMapping(a2l))
        assertEquals(listOf(16 to 0, 16 to 3), detailedMapping(a2l))
        // the nine slots of the H3C from 28
        val h3c = start(printer("N10", mapOf(32 to AmsUnit.KIND_AMS_3H)), mapOf(0 to FilamentSource(32, 0), 1 to FilamentSource(32, 8)))
        assertEquals(listOf(28, 36), flatMapping(h3c))
        assertEquals(listOf(32 to 0, 32 to 8), detailedMapping(h3c))
        // the seven slots of the P3C from 37
        val p3c = start(printer("N11", mapOf(36 to AmsUnit.KIND_AMS_3P)), mapOf(0 to FilamentSource(36, 0), 1 to FilamentSource(36, 6)))
        assertEquals(listOf(37, 43), flatMapping(p3c))
        assertEquals(listOf(36 to 0, 36 to 6), detailedMapping(p3c))
        assertEquals(JsonPrimitive(true), p3c["use_ams"])

        assertEquals(25, PrintJob.mappingTrayId(16, 1, AmsUnit.KIND_AMS_LITE_A2))
        assertEquals(30, PrintJob.mappingTrayId(32, 2, AmsUnit.KIND_AMS_3H))
        assertEquals(40, PrintJob.mappingTrayId(36, 3, AmsUnit.KIND_AMS_3P))
        assertEquals(130, PrintJob.mappingTrayId(130, 0, AmsUnit.KIND_AMS_HT))
        assertEquals(9, PrintJob.mappingTrayId(2, 1, AmsUnit.KIND_AMS_2_PRO))
        assertEquals(9, PrintJob.mappingTrayId(2, 1, AmsUnit.KIND_UNKNOWN))
    }

    @Test
    fun inletsOfARackPrinterKeepTheirNumber() {
        // on these printers 254 is an inlet of its own, not the left spool holder
        val sources = mapOf(0 to FilamentSource(250, 0), 1 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0), 2 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))
        for (code in listOf("N10", "N11")) {
            val print = start(printer(code), sources)
            assertEquals(code, listOf(250, -1, -1), flatMapping(print))
            assertEquals(code, listOf(250 to 0, 254 to 0, 255 to 0), detailedMapping(print))
            assertEquals(code, JsonPrimitive(true), print["use_ams"])
        }
    }

    @Test
    fun capabilitiesReportedByThePrinterDecide() {
        // an X1 Carbon that reports in the newer way with an AMS 2 Pro and an AMS HT
        val status = StatusParser.parse(
            TestData.parse(
                """{"gcode_state":"IDLE","fun":"11A30F9CFB","aux":"280100C","cfg":"100","stat":"0",
                   "device":{"extruder":{"info":[{"id":0,"hnow":0,"snow":65535,"temp":26}],"state":1},"nozzle":{"info":[{"id":0,"diameter":0.4,"type":"HX01"}]}},
                   "ams":{"ams":[{"id":"2","info":"1003","tray":[{"id":"0","tray_type":"PLA"}]},{"id":"128","info":"2004","tray":[{"id":"0","tray_type":"PA-CF"}]}],
                          "tray_exist_bits":"10100"}}""",
            ),
            TestData.parse("""{"module":[{"name":"ota","product_name":"Bambu Lab X1-Carbon","sw_ver":"01.09.00.01"}]}"""),
        )
        assertEquals("BL-P001", status.model.code)
        assertEquals(listOf(true, true), status.amsUnits.map { it.trays.single().loaded })
        val print = start(status.capabilities, mapOf(0 to FilamentSource(2, 0), 1 to FilamentSource(128, 0)))
        assertEquals(listOf(8, 128), flatMapping(print))
        assertEquals(listOf(2 to 0, 128 to 0), detailedMapping(print))
        // still a first generation printer: on or off
        assertEquals(JsonPrimitive(1), print["auto_bed_leveling"])
        assertEquals(JsonPrimitive(1), print["extrude_cali_flag"])
        assertEquals(JsonPrimitive(0), print["nozzle_offset_cali"])

        // an unknown printer that reports two nozzles is treated as one with two nozzles
        val unknown = StatusParser.parse(TestData.h2dPrint()).capabilities
        val two = start(unknown, mapOf(0 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0)), PrintOptions(nozzleOffsetCalibration = Calibration.ON))
        assertEquals(listOf(254 to 0), detailedMapping(two))
        assertEquals(JsonPrimitive(1), two["nozzle_offset_cali"])
        assertEquals(JsonPrimitive(2), two["auto_bed_leveling"])
    }

    @Test
    fun calibrationChoices() {
        for (wanted in Calibration.values()) {
            assertEquals(Calibration.OFF, PrintJob.allowed(wanted, CalibrationChoice.NONE))
            assertEquals(wanted, PrintJob.allowed(wanted, CalibrationChoice.ON_OFF_AUTO))
        }
        assertEquals(Calibration.OFF, PrintJob.allowed(Calibration.OFF, CalibrationChoice.ON_OFF))
        assertEquals(Calibration.ON, PrintJob.allowed(Calibration.ON, CalibrationChoice.ON_OFF))
        assertEquals(Calibration.ON, PrintJob.allowed(Calibration.AUTO, CalibrationChoice.ON_OFF))
    }

    @Test
    fun noMoreFilamentsThanThePrintersAccept() {
        val sources = (0 until 40).associateWith { FilamentSource(0, it % 4) }
        val print = start(printer("O1D"), sources, filamentCount = 40)
        assertEquals(32, flatMapping(print).size)
        assertEquals(32, detailedMapping(print).size)
        assertTrue(flatMapping(start(printer("N2S"), emptyMap(), filamentCount = 0)).isEmpty())
        assertEquals(JsonPrimitive(false), start(printer("N2S"), emptyMap(), filamentCount = 3)["use_ams"])
    }

    @Test
    fun placesToLookForThePrintFileOfAJob() {
        val sent = PrintJob.printFileCandidates("cube", "cube.gcode.3mf")
        // most likely first: the root, with the name the job was sent under
        assertEquals("/cube.gcode.3mf", sent.first())
        assertEquals(
            listOf(
                "/cube.gcode.3mf", "/cube.3mf", "/cache/cube.gcode.3mf", "/cache/cube.3mf", "/model/cube.gcode.3mf", "/model/cube.3mf",
                "/data/cube.gcode.3mf", "/data/cube.3mf", "/data/Metadata/cube.gcode.3mf", "/data/Metadata/cube.3mf",
            ),
            sent,
        )
        // the G-code inside the print file tells nothing about the file
        assertEquals(sent, PrintJob.printFileCandidates("cube", "/data/Metadata/plate_1.gcode"))
        assertEquals(sent, PrintJob.printFileCandidates("cube", ""))
        // a job name that already is a file name
        assertEquals(listOf("/a.3mf", "/cache/a.3mf", "/model/a.3mf", "/data/a.3mf", "/data/Metadata/a.3mf"), PrintJob.printFileCandidates("a.3mf", ""))
        assertEquals("/b.gcode.3mf", PrintJob.printFileCandidates("", "/sdcard/b.gcode.3mf").first())
        assertEquals(listOf("/c.gcode.3mf", "/c.3mf"), PrintJob.printFileCandidates("", "c.gcode").take(2))
        // both names, the job name first
        val both = PrintJob.printFileCandidates("Job", "other.gcode.3mf").take(3)
        assertEquals(listOf("/Job.gcode.3mf", "/Job.3mf", "/other.gcode.3mf"), both)
        // slicers replace spaces
        val spaced = PrintJob.printFileCandidates("my part", "").take(4)
        assertEquals(listOf("/my part.gcode.3mf", "/my part.3mf", "/my_part.gcode.3mf", "/my_part.3mf"), spaced)
    }

    @Test
    fun namesFromThePrinterCannotLeaveTheirDirectoryOrBreakACommand() {
        assertTrue(PrintJob.printFileCandidates("", "").isEmpty())
        assertTrue(PrintJob.printFileCandidates("  ", "plate_1.gcode").isEmpty())
        assertTrue(PrintJob.printFileCandidates("..", ".").isEmpty())
        assertTrue(PrintJob.printFileCandidates("a\r\nDELE x", "b\u0000c").isEmpty())
        assertTrue(PrintJob.printFileCandidates("x".repeat(201), "").isEmpty())
        // only the last part of a path is used
        val candidates = PrintJob.printFileCandidates("../../etc/passwd", "C:\\dir\\evil.3mf")
        assertEquals("/passwd.gcode.3mf", candidates.first())
        assertTrue(candidates.contains("/evil.3mf"))
        for (path in candidates) {
            assertTrue(path, path.startsWith("/"))
            assertFalse(path, path.contains(".."))
            assertFalse(path, path.contains('\\'))
            assertTrue(path, path.substringAfterLast('/').let { it == "passwd.gcode.3mf" || it == "passwd.3mf" || it == "evil.3mf" })
        }
    }
}
