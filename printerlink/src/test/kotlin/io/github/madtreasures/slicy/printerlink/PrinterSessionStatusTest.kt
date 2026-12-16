package io.github.madtreasures.slicy.printerlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a session builds the status from the printer's messages. No connection is made: the
 * messages are handed to the session directly.
 */
class PrinterSessionStatusTest {
    private fun session(serial: String, model: String = "") =
        PrinterSession(PrinterEndpoint(ip = "192.168.1.50", serial = serial, accessCode = "12345678", model = model))

    private fun PrinterSession.report(print: String) = handleMessage(TestData.parse("""{"print":$print}"""))

    // A complete report of a P1S with one AMS, in the older form with single fields.
    private val p1sFull =
        """{"command":"push_status","msg":0,"sequence_id":"100","gcode_state":"RUNNING","mc_percent":20,"mc_remaining_time":50,
            "layer_num":10,"total_layer_num":100,"subtask_name":"clip","subtask_id":"77","gcode_file":"clip.gcode.3mf",
            "nozzle_temper":220.0,"nozzle_target_temper":220.0,"bed_temper":55.0,"bed_target_temper":55.0,"chamber_temper":32.0,
            "nozzle_diameter":"0.4","nozzle_type":"hardened_steel","home_flag":256,"sdcard":true,"spd_lvl":2,"flag3":90767,
            "cooling_fan_speed":"15","big_fan1_speed":"9","big_fan2_speed":"0","wifi_signal":"-50dBm","print_type":"local",
            "lights_report":[{"node":"chamber_light","mode":"on"}],
            "ipcam":{"ipcam_dev":"1","ipcam_record":"enable","resolution":"720p","timelapse":"disable"},
            "ams":{"ams":[{"id":"0","humidity":"4","temp":"26.0","tray":[
                {"id":"0","tray_type":"PLA","tray_info_idx":"GFA00","tray_sub_brands":"PLA Basic","tray_color":"FF0000FF","remain":70},
                {"id":"1","tray_type":"PETG","tray_info_idx":"GFG00","tray_sub_brands":"PETG Basic","tray_color":"00FF00FF","remain":40},
                {"id":"2"},
                {"id":"3","tray_type":"ABS","tray_info_idx":"GFB00","tray_sub_brands":"ABS","tray_color":"0000FFFF","remain":10}]}],
              "ams_exist_bits":"1","tray_exist_bits":"b","tray_now":"1","tray_tar":"1"},
            "vt_tray":{"id":"254","tray_type":"","tray_color":"00000000"},"hms":[]}"""

    @Test
    fun partialReportsOfTheP1SeriesAreMergedIntoTheLastKnownState() {
        val session = session("01P00A123456789")
        val seen = ArrayList<PrinterStatus>()
        session.addListener(object : SessionListener {
            override fun onStatus(status: PrinterStatus) {
                seen.add(status)
            }
        })
        session.report(p1sFull)
        val full = session.status
        assertEquals("C12", full.model.code)
        assertEquals(StatusFormat.FLAT, full.statusFormat)
        assertEquals(20, full.percent)
        assertEquals(220, full.nozzles.single().temperature)
        // reported, but not measured: the P1S description has "support_chamber_temp_display": false
        assertNull(full.chamberTemperature)
        assertEquals("PETG", full.activeTray!!.type)
        assertEquals(100, full.partFanPercent)
        assertEquals(60, full.auxFanPercent)
        assertEquals(0, full.chamberFanPercent)
        assertEquals(true, full.chamberLight)
        assertEquals(CameraKind.JPEG_STREAM, full.camera.kind)
        assertEquals(true, full.acceptsLanCommands)

        // progress only
        session.report("""{"command":"push_status","msg":1,"sequence_id":"101","mc_percent":21,"mc_remaining_time":49,"layer_num":11}""")
        val progress = session.status
        assertEquals(21, progress.percent)
        assertEquals(49, progress.remainingMinutes)
        assertEquals(11, progress.layer)
        assertEquals(full.copy(percent = 21, remainingMinutes = 49, layer = 11), progress)

        // temperatures only: the targets stay
        session.report("""{"command":"push_status","msg":1,"nozzle_temper":218.5,"bed_temper":54.9}""")
        val cooler = session.status
        assertEquals(218, cooler.nozzles.single().temperature)
        assertEquals(220, cooler.nozzles.single().targetTemperature)
        assertEquals(54, cooler.bedTemperature)
        assertEquals(55, cooler.bedTargetTemperature)
        assertEquals("RUNNING", cooler.gcodeState)
        assertEquals("clip", cooler.jobName)
        assertEquals("clip.gcode.3mf", cooler.gcodeFile)
        assertEquals(progress.amsUnits, cooler.amsUnits)
        assertEquals(progress.externalSpools, cooler.externalSpools)
        assertEquals(progress.camera, cooler.camera)
        assertEquals(true, cooler.chamberLight)
        assertEquals(2, cooler.speedLevel)
        assertEquals(StorageState.NORMAL, cooler.storage)
        assertEquals(true, cooler.acceptsLanCommands)
        assertEquals("PETG", cooler.activeTray!!.type)

        // one field of the filament system: its units stay
        session.report("""{"command":"push_status","msg":1,"ams":{"tray_now":"0"}}""")
        assertEquals("PLA", session.status.activeTray!!.type)
        assertEquals(cooler.amsUnits, session.status.amsUnits)

        // the spool in slot 1 is taken out: the printer sends the list of units again
        session.report(
            """{"command":"push_status","msg":1,"ams":{"ams":[{"id":"0","humidity":"3","temp":"26.4","tray":[
                {"id":"0","tray_type":"PLA","tray_info_idx":"GFA00","tray_sub_brands":"PLA Basic","tray_color":"FF0000FF","remain":69},
                {"id":"1"},{"id":"2"},
                {"id":"3","tray_type":"ABS","tray_info_idx":"GFB00","tray_sub_brands":"ABS","tray_color":"0000FFFF","remain":10}]}],
                "tray_exist_bits":"9","tray_now":"255"}}""",
        )
        val changed = session.status
        assertEquals(listOf(true, false, false, true), changed.amsUnits.single().trays.map { it.loaded })
        assertEquals(69, changed.tray(0, 0)!!.remaining)
        assertEquals("", changed.tray(0, 1)!!.type)
        assertNull(changed.tray(0, 1)!!.color)
        assertEquals(3, changed.amsUnits.single().humidityLevel)
        assertNull(changed.activeTray)
        assertEquals(218, changed.nozzles.single().temperature)

        // light and end of the job
        session.report("""{"command":"push_status","msg":1,"lights_report":[{"node":"chamber_light","mode":"off"}]}""")
        session.report("""{"command":"push_status","msg":1,"gcode_state":"FINISH","mc_percent":100,"mc_remaining_time":0}""")
        val done = session.status
        assertEquals(false, done.chamberLight)
        assertEquals("FINISH", done.gcodeState)
        assertTrue(done.isReadyForJob)
        assertEquals(100, done.percent)
        assertEquals("clip", done.jobName)
        assertEquals(changed.amsUnits, done.amsUnits)
        assertEquals(100, done.partFanPercent)

        // every report was passed on
        assertEquals(7, seen.size)
        assertEquals(done, seen.last())
    }

    @Test
    fun partialReportBeforeTheFirstFullOne() {
        val session = session("03900A123456789")
        assertEquals(PrinterStatus(), session.status)
        // nothing reported yet: what the serial number tells about the model
        assertEquals("N2S", session.capabilities.model.code)
        assertEquals(StorageKind.SD_CARD, session.capabilities.storage)
        assertEquals(CameraKind.JPEG_STREAM, session.capabilities.camera)

        session.report("""{"command":"push_status","msg":1,"mc_percent":5,"wifi_signal":"-60dBm"}""")
        assertEquals(5, session.status.percent)
        assertEquals("", session.status.gcodeState)
        assertEquals(StatusFormat.UNKNOWN, session.status.statusFormat)
        assertTrue(session.status.nozzles.isEmpty())
        assertEquals("N2S", session.capabilities.model.code)
        assertEquals(1, session.capabilities.nozzleCount)

        // the full report that follows fills in the rest and keeps what came before it
        session.report("""{"command":"push_status","msg":0,"gcode_state":"IDLE","nozzle_temper":25.0,"nozzle_diameter":"0.4","chamber_temper":5}""")
        assertEquals("IDLE", session.status.gcodeState)
        assertEquals("-60dBm", session.status.wifiSignal)
        assertEquals(StatusFormat.FLAT, session.status.statusFormat)
        // an A1 has no chamber sensor
        assertNull(session.status.chamberTemperature)
        assertEquals(CalibrationChoice.ON_OFF, session.capabilities.flowCalibration)
    }

    @Test
    fun modelGivenByTheCallerWinsOverTheSerialNumberAndThePrinterOverBoth() {
        val session = session("01P00A123456789", model = "N7")
        assertEquals("N7", session.capabilities.model.code)
        assertEquals(StorageKind.USB, session.capabilities.storage)
        session.report("""{"command":"push_status","gcode_state":"IDLE","nozzle_temper":25.0}""")
        assertEquals("N7", session.status.model.code)

        session.handleMessage(
            TestData.parse(
                """{"info":{"command":"get_version","sequence_id":"3","module":[{"name":"ota","product_name":"Bambu Lab P1P","sw_ver":"01.08.02.00"}]}}""",
            ),
        )
        assertEquals("C11", session.status.model.code)
        assertEquals("01.08.02.00", session.status.firmware)
        assertEquals("C11", session.capabilities.model.code)
        assertEquals(StorageKind.SD_CARD, session.capabilities.storage)
        // and stays so with the next report
        session.report("""{"command":"push_status","mc_percent":1}""")
        assertEquals("C11", session.status.model.code)
        assertEquals("IDLE", session.status.gcodeState)
    }

    @Test
    fun codeThatIsNotInTheTableDoesNotHideTheSerialNumber() {
        // The X1 announce the "printer_type" of their description instead of their code.
        assertEquals("BL-P001", session("ZZZ00A123456789", model = "3DPrinter-X1-Carbon").capabilities.model.code)
        assertEquals("BL-P002", session("ZZZ00A123456789", model = "3DPrinter-X1").capabilities.model.code)
        // Any other code that is not known: the serial number tells the model.
        val x1 = session("00M00A123456789", model = "Q9Z")
        assertEquals("BL-P001", x1.capabilities.model.code)
        assertEquals(StorageKind.SD_CARD, x1.capabilities.storage)
        assertEquals(CalibrationChoice.ON_OFF, x1.capabilities.bedLeveling)
        // so a job started before the first report only asks for what an X1 can do
        val print = PrintJob.startCommand(
            "1", "a.gcode.3mf", 1, mapOf(0 to FilamentSource(0, 0)), PrintOptions(), x1.capabilities, "9",
        ).obj("print")!!
        assertEquals(1, print.int("auto_bed_leveling"))
        assertEquals(1, print.int("extrude_cali_flag"))
        // the first report keeps the model
        x1.report("""{"command":"push_status","msg":0,"gcode_state":"IDLE","nozzle_temper":25.0}""")
        assertEquals("BL-P001", x1.status.model.code)
        // neither the code nor the serial number is known
        val unknown = session("ZZZ00A123456789", model = "Q9Z")
        assertFalse(unknown.capabilities.model.known)
        assertEquals("Q9Z", unknown.capabilities.model.code)
    }

    @Test
    fun partialFirstReportDoesNotTakeANozzleAway() {
        val session = session("0940000000000001")
        assertTrue(session.capabilities.isDualNozzle)
        // An H2D that only reports what changed, and nothing but its nozzle temperature at first:
        // the single nozzle fields do not mean that it has one nozzle.
        session.report("""{"nozzle_temper":79,"nozzle_target_temper":0,"command":"push_status","msg":1}""")
        assertEquals(StatusFormat.FLAT, session.status.statusFormat)
        assertEquals("O1D", session.capabilities.model.code)
        assertEquals(2, session.capabilities.nozzleCount)
        assertTrue(session.capabilities.isDualNozzle)
        // so the left external spool stays the left one in a job
        fun spoolInJob(): Int = PrintJob.startCommand(
            "1", "a.gcode.3mf", 1, mapOf(0 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0)), PrintOptions(), session.capabilities, "9",
        ).obj("print")!!.arr("ams_mapping2")!![0].asObject()!!.int("ams_id")!!
        assertEquals(EXTERNAL_SPOOL_LEFT, spoolInJob())

        // the full report, then a change that lists one extruder only
        session.handleMessage(TestData.json("h2d_status.json"))
        assertEquals(2, session.status.nozzles.size)
        session.report("""{"command":"push_status","msg":1,"device":{"extruder":{"info":[{"id":1,"temp":13107400}]}}}""")
        assertEquals(1, session.status.nozzles.size)
        assertTrue(session.capabilities.isDualNozzle)
        assertEquals(EXTERNAL_SPOOL_LEFT, spoolInJob())
    }

    @Test
    fun statusKeepsBothNozzlesWhenAChangeListsOneExtruder() {
        val session = session(TestData.SERIAL)
        session.handleMessage(TestData.json("h2d_status.json"))
        val full = session.status
        assertTrue(full.isDualNozzle)
        // AMS 0 feeds the left nozzle, AMS 1 the right one
        assertEquals(listOf(0, 0, 0, 0, EXTERNAL_SPOOL_LEFT), full.traysForNozzle(NOZZLE_LEFT).map { it.amsId })
        assertEquals(listOf(1, 1, 1, 1, EXTERNAL_SPOOL_RIGHT), full.traysForNozzle(NOZZLE_RIGHT).map { it.amsId })

        // a change that lists the left extruder only
        session.report("""{"command":"push_status","msg":1,"device":{"extruder":{"info":[{"id":1,"temp":13107400}]}}}""")
        val status = session.status
        // the list of nozzles shows what the reports listed last ...
        assertEquals(listOf(NOZZLE_LEFT), status.nozzles.map { it.id })
        assertEquals(200, status.nozzle(NOZZLE_LEFT)!!.temperature)
        // ... but the printer still has two, and the status says the same as its capabilities
        assertEquals(2, status.capabilities.nozzleCount)
        assertEquals(status.capabilities, session.capabilities)
        assertTrue(status.isDualNozzle)
        assertEquals(full.traysForNozzle(NOZZLE_LEFT), status.traysForNozzle(NOZZLE_LEFT))
        assertEquals(full.traysForNozzle(NOZZLE_RIGHT), status.traysForNozzle(NOZZLE_RIGHT))
        assertTrue(status.traysForNozzle(NOZZLE_LEFT).any { it.amsId == EXTERNAL_SPOOL_LEFT })
        assertFalse(status.traysForNozzle(NOZZLE_RIGHT).any { it.amsId == EXTERNAL_SPOOL_LEFT })
        // and the sources it suggests for a job are the same
        val filaments = listOf(JobFilament(0, "PLA", "#FFFFFF", "GFA00", NOZZLE_LEFT), JobFilament(1, "PLA", "#F72323", "GFA00", NOZZLE_RIGHT))
        assertEquals(PrintJob.suggestSources(filaments, full), PrintJob.suggestSources(filaments, status))
        assertEquals(mapOf(0 to FilamentSource(0, 0), 1 to FilamentSource(1, 0)), PrintJob.suggestSources(filaments, status))
    }

    @Test
    fun aStatusBuiltByHandCountsTheNozzlesItLists() {
        val nozzle = Nozzle(NOZZLE_RIGHT, 0.4, "HS01", "Standard", null, null, null, null)
        val one = listOf(nozzle)
        val both = listOf(nozzle, nozzle.copy(id = NOZZLE_LEFT))
        val two = PrinterStatus(nozzles = both)
        assertTrue(two.isDualNozzle)
        assertFalse(PrinterStatus(nozzles = one).isDualNozzle)
        assertFalse(PrinterStatus().isDualNozzle)
        // such a status has the capabilities of a printer that has reported nothing
        assertEquals(PrinterCapabilities.of(PrinterModels.generic()), PrinterStatus().capabilities)
        assertEquals(PrinterCapabilities.of(PrinterModels.generic()), two.capabilities)

        // also a copy counts what it lists, as before the status followed its capabilities
        assertTrue(PrinterStatus().copy(nozzles = both).isDualNozzle)
        val single = two.copy(nozzles = one)
        assertFalse(single.isDualNozzle)
        assertEquals(listOf(0, 0, EXTERNAL_SPOOL_RIGHT), single.copy(amsUnits = listOf(unit(0, NOZZLE_LEFT)), externalSpools = spools).traysForNozzle(NOZZLE_LEFT).map { it.amsId })
        val dual = PrinterStatus().copy(nozzles = both, amsUnits = listOf(unit(0, NOZZLE_LEFT)), externalSpools = spools)
        assertEquals(listOf(0, 0, EXTERNAL_SPOOL_LEFT), dual.traysForNozzle(NOZZLE_LEFT).map { it.amsId })
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT), dual.traysForNozzle(NOZZLE_RIGHT).map { it.amsId })

        // capabilities that are given win over the list, also in a copy
        val rack = PrinterCapabilities.of(PrinterModels.byCode("N10"))
        assertFalse(PrinterStatus(nozzles = both, capabilities = rack).isDualNozzle)
        assertTrue(PrinterStatus(capabilities = PrinterCapabilities.of(PrinterModels.byCode("O1D"))).isDualNozzle)
        assertTrue(PrinterStatus(capabilities = PrinterCapabilities.of(PrinterModels.byCode("O1D"))).copy(nozzles = one).isDualNozzle)
        assertFalse(PrinterStatus(nozzles = both, capabilities = rack).copy(nozzles = both).isDualNozzle)
        // and so does a status that says it comes from a report
        assertFalse(PrinterStatus(nozzles = both, statusFormat = StatusFormat.DEVICE_TREE).isDualNozzle)

        // A status from the reports keeps its capabilities in a copy: the H2D stays a printer
        // with two nozzles whatever the copy lists, until it is given other capabilities.
        val session = session(TestData.SERIAL)
        session.handleMessage(TestData.json("h2d_status.json"))
        val h2d = session.status
        assertTrue(h2d.copy(nozzles = one).isDualNozzle)
        assertTrue(h2d.copy(nozzles = emptyList()).isDualNozzle)
        assertFalse(h2d.copy(nozzles = one, capabilities = h2d.capabilities.copy(nozzleCount = 1)).isDualNozzle)
    }

    private fun unit(id: Int, nozzleId: Int) = AmsUnit(
        id, 1, nozzleId, 2,
        listOf(FilamentTray(id, 0, true, "PLA", "GFA00", "PLA Basic", "#FFFFFF", 50), FilamentTray(id, 1, false, "", "", "", null, -1)),
    )

    private val spools = listOf(
        FilamentTray(EXTERNAL_SPOOL_LEFT, 0, false, "", "", "", null, -1),
        FilamentTray(EXTERNAL_SPOOL_RIGHT, 0, false, "", "", "", null, -1),
    )

    @Test
    fun nozzleMappingNeedsASpoolForEveryFilamentOfThePlate() {
        // Bambu Studio asks only once every filament of the plate has a spool in a slot that the
        // printer has (DevMappingUtil::is_valid_mapping_result). Without a connection, a request
        // that would be sent ends as Disconnected.
        val session = session("31BTEST000000001")
        session.handleMessage(TestData.json("h2c_status.json"))
        session.handleMessage(TestData.parse("""{"info":${TestData.h2cVersion()}}"""))
        assertTrue(session.capabilities.needsNozzleMapping)
        fun ask(sources: Map<Int, FilamentSource>, plate: NozzleSliceContext = TestData.h2cPlate) =
            session.requestNozzleMapping(plate, sources, timeoutMs = 1_000)
        val missing = NozzleMappingResult.NotSent(NozzleMappingResult.Problem.SOURCES_MISSING)

        // a filament without a spool
        assertEquals(missing, ask(mapOf(0 to FilamentSource(0, 0))))
        assertEquals(missing, ask(mapOf(1 to FilamentSource(0, 1))))
        assertEquals(missing, ask(mapOf(0 to FilamentSource(0, 0), 2 to FilamentSource(0, 1))))
        // also one that only the change sequence names
        assertEquals(missing, ask(TestData.h2cSources, TestData.h2cPlate.copy(filamentChangeSequence = listOf(0, 1, 2))))
        // a spool in a slot that the printer does not report
        for (slot in listOf(FilamentSource(1, 0), FilamentSource(0, 4), FilamentSource(EXTERNAL_SPOOL_FIRST, 0))) {
            assertEquals("$slot", missing, ask(mapOf(0 to FilamentSource(0, 0), 1 to slot)))
        }

        // every filament has a spool the printer reports, also an empty slot or an external spool
        val sent = NozzleMappingResult.Disconnected
        assertEquals(sent, ask(TestData.h2cSources))
        assertEquals(sent, ask(mapOf(0 to FilamentSource(0, 3), 1 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))))
        // a spool for a filament that the plate does not use is not asked about
        assertEquals(sent, ask(TestData.h2cSources + (5 to FilamentSource(7, 3))))
        // version 1 describes no spools
        assertEquals(sent, ask(emptyMap(), TestData.h2cPlate.copy(supportDynamicNozzleMap = true)))

        // a printer that refuses unsigned commands is not asked
        session.report("""{"command":"push_status","hms":[{"attr":83887360,"code":65543}]}""")
        assertEquals(false, session.status.acceptsLanCommands)
        assertEquals(NozzleMappingResult.NotSigned, ask(TestData.h2cSources))
        assertEquals(NozzleMappingResult.NotSigned, ask(emptyMap(), TestData.h2cPlate.copy(supportDynamicNozzleMap = true)))
    }

    @Test
    fun externalSpoolsAreMergedByTheirNumber() {
        val session = session(TestData.SERIAL)
        session.handleMessage(TestData.json("h2d_status.json"))
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), session.status.externalSpools.map { it.amsId })
        val right = session.status.externalSpools.first { it.amsId == EXTERNAL_SPOOL_RIGHT }
        assertEquals("TPU", right.type)

        // a spool is put on the left holder: only that one is reported
        session.report(
            """{"command":"push_status","msg":1,"vir_slot":[{"id":"254","tray_type":"PETG","tray_info_idx":"GFG00",
                "tray_sub_brands":"PETG Basic","tray_color":"FFFFFFFF","remain":80}]}""",
        )
        val spools = session.status.externalSpools
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), spools.map { it.amsId })
        assertEquals(right, spools.first { it.amsId == EXTERNAL_SPOOL_RIGHT })
        val left = spools.first { it.amsId == EXTERNAL_SPOOL_LEFT }
        assertEquals("PETG", left.type)
        assertEquals("#FFFFFF", left.color)
        assertTrue(left.loaded)
        assertEquals(listOf(right), session.status.traysForNozzle(NOZZLE_RIGHT).filter { it.isExternal })
        assertEquals(listOf(left), session.status.traysForNozzle(NOZZLE_LEFT).filter { it.isExternal })

        // the entry of a spool always comes whole: one without a material is empty
        session.report("""{"command":"push_status","msg":1,"vir_slot":[{"id":"254"}]}""")
        assertFalse(session.status.externalSpools.first { it.amsId == EXTERNAL_SPOOL_LEFT }.loaded)
        assertEquals(right, session.status.externalSpools.first { it.amsId == EXTERNAL_SPOOL_RIGHT })
    }

    @Test
    fun completeReportKeepsWhatItLeavesOut() {
        // Bambu Studio keeps a value until a report names it again, also over a complete report
        // ("msg": 0), so the session does the same.
        val session = session("01P00A123456789")
        session.report(p1sFull)
        session.report("""{"command":"push_status","msg":1,"lights_report":[{"node":"chamber_light","mode":"off"}],"spd_lvl":3}""")
        session.report("""{"command":"push_status","msg":0,"gcode_state":"FINISH","mc_percent":100,"nozzle_temper":30.0}""")
        val status = session.status
        assertEquals("FINISH", status.gcodeState)
        assertEquals(30, status.nozzles.single().temperature)
        assertEquals(false, status.chamberLight)
        assertEquals(3, status.speedLevel)
        assertEquals("clip", status.jobName)
        assertEquals(4, status.amsUnits.single().trays.size)
    }

    @Test
    fun unknownPrinterIsDescribedByItsReports() {
        val session = session("ZZZ00A123456789")
        assertFalse(session.capabilities.model.known)
        assertEquals(1, session.capabilities.nozzleCount)
        assertEquals(StorageKind.UNKNOWN, session.capabilities.storage)

        session.handleMessage(TestData.json("h2d_status.json"))
        assertFalse(session.status.model.known)
        assertEquals(2, session.capabilities.nozzleCount)
        assertTrue(session.capabilities.nozzleOffsetCalibration)
        assertEquals(2, session.capabilities.amsMappingVersion)

        // a later report with one part of the "device" tree keeps the other parts
        session.report("""{"command":"push_status","device":{"bed":{"info":{"temp":3932220}}}}""")
        assertEquals(60, session.status.bedTemperature)
        assertEquals(60, session.status.bedTargetTemperature)
        assertEquals(2, session.status.nozzles.size)
        assertEquals(38, session.status.chamberTemperature)
        assertEquals(2, session.status.amsUnits.size)
    }

    @Test
    fun answersToCommandsDoNotTouchTheStatus() {
        val session = session("01P00A123456789")
        session.report(p1sFull)
        val before = session.status
        val replies = ArrayList<CommandReply>()
        session.addListener(object : SessionListener {
            override fun onReply(reply: CommandReply) {
                replies.add(reply)
            }
        })
        session.report("""{"command":"pause","sequence_id":"7","result":"success","reason":"","mc_percent":99}""")
        assertEquals(before, session.status)
        assertEquals(listOf(CommandReply("pause", "7", "success", "", null)), replies)
    }
}
