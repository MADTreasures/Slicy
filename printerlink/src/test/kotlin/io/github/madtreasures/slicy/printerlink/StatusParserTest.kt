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

    // ---- all printer families ----

    /** A report in the older form with single fields, as the first printers send it. */
    private fun flat(extra: String = "", hint: String? = null, version: String? = null): PrinterStatus {
        val print = TestData.parse(
            """{"gcode_state":"RUNNING","nozzle_diameter":"0.4","nozzle_type":"stainless_steel","nozzle_temper":215.4,
               "nozzle_target_temper":220,"bed_temper":60.0,"bed_target_temper":60,"chamber_temper":5,"sdcard":true,
               "ams":{"ams":[{"id":"0","humidity":"3","tray":[
                   {"id":"0","tray_type":"PLA","tray_info_idx":"GFA00","tray_color":"112233FF","remain":70},
                   {"id":"1","tray_type":"PETG","tray_info_idx":"GFG00","tray_color":"445566FF","remain":40},
                   {"id":"2"},
                   {"id":"3","tray_type":"ABS","tray_info_idx":"GFB00","tray_color":"778899FF","remain":10}]}],
                 "ams_exist_bits":"1","tray_exist_bits":"b","tray_now":"255"},
               "vt_tray":{"id":"254","tray_type":"TPU","tray_info_idx":"GFU00","tray_color":"00FF00FF"}}""",
        )
        val changes = if (extra.isEmpty()) print else mergeJson(print, TestData.parse(extra))
        return StatusParser.parse(changes, version?.let { TestData.parse(it) }, hint)
    }

    private fun h2d(changes: String, hint: String? = null): PrinterStatus =
        StatusParser.parse(mergeJson(TestData.h2dPrint(), TestData.parse(changes)), TestData.h2dVersion(), hint)

    @Test
    fun theTwoWaysOfReporting() {
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals(StatusFormat.FLAT, flat().statusFormat)
        assertEquals(StatusFormat.UNKNOWN, StatusParser.parse(TestData.parse("{}")).statusFormat)
        assertEquals(StatusFormat.UNKNOWN, PrinterStatus().statusFormat)
    }

    @Test
    fun modelIsTakenFromTheVersionInfoThenFromTheHint() {
        assertEquals("O1D", status.model.code)
        assertTrue(status.model.known)

        // the printer's own name wins over what was known before
        val named = flat(hint = "O1D", version = """{"module":[{"name":"ota","product_name":"Bambu Lab P1P","sw_ver":"01.08.02.00"}]}""")
        assertEquals("C11", named.model.code)
        assertEquals("01.08.02.00", named.firmware)

        // some printers do not send a product name but the model code of their parts
        val coded = flat(version = """{"module":[{"name":"ota","sw_ver":"01.05.00.00"},{"name":"mc","project_name":"N2S"}]}""")
        assertEquals("N2S", coded.model.code)
        assertEquals("", coded.productName)

        assertEquals("N7", flat(hint = "N7").model.code)
        assertEquals("N7", flat(hint = "n7", version = """{"module":[{"name":"ota","product_name":"Bambu Lab Z9"}]}""").model.code)

        val unknown = flat(version = """{"module":[{"name":"ota","product_name":"Bambu Lab Z9"}]}""")
        assertFalse(unknown.model.known)
        assertEquals("Bambu Lab Z9", unknown.productName)
        assertEquals("Q7", flat(hint = "Q7").model.code)
        assertFalse(flat(hint = "Q7").model.known)
    }

    @Test
    fun olderReportNamesTheFilamentInUse() {
        fun active(trayNow: String) = flat("""{"ams":{"tray_now":$trayNow}}""")

        val none = active("\"255\"")
        assertNull(none.activeAmsId)
        assertNull(none.activeTray)
        assertNull(none.nozzles.single().loadedAmsId)

        val second = active("\"1\"")
        assertEquals(0, second.activeAmsId)
        assertEquals(1, second.activeSlotId)
        assertEquals("PETG", second.activeTray!!.type)
        assertEquals("#445566", second.activeTray!!.color)
        assertEquals(0, second.nozzles.single().loadedAmsId)
        assertEquals(1, second.nozzles.single().loadedSlotId)

        // unit 1, slot 2: no such unit in this report
        val other = active("6")
        assertEquals(1, other.activeAmsId)
        assertEquals(2, other.activeSlotId)
        assertNull(other.activeTray)

        // 254: the external spool, which this module calls 255 on every printer
        val external = active("254")
        assertEquals(EXTERNAL_SPOOL_RIGHT, external.activeAmsId)
        assertEquals("TPU", external.activeTray!!.type)

        // an AMS HT is named by its own number
        val dryer = flat(
            """{"ams":{"tray_now":"128","ams":[{"id":"128","tray":[{"id":"0","tray_type":"PA-CF","tray_color":"101010FF"}]}]}}""",
        )
        assertEquals(128, dryer.activeAmsId)
        assertEquals(0, dryer.activeSlotId)
        assertEquals("PA-CF", dryer.activeTray!!.type)
    }

    @Test
    fun filamentInUseOfPrintersWithSeveralNozzles() {
        // right nozzle active, fed from unit 1 slot 2
        assertEquals(1, status.activeAmsId)
        assertEquals(2, status.activeSlotId)
        assertEquals(FilamentTray(1, 2, true, "PLA", "GFA00", "PLA Basic", "#00AE42", 64), status.activeTray)

        // left nozzle active: it holds no filament
        val left = h2d("""{"device":{"extruder":{"state":18}}}""")
        assertEquals(NOZZLE_LEFT, left.activeNozzleId)
        assertNull(left.activeAmsId)
        assertNull(left.activeTray)

        val external = h2d("""{"device":{"extruder":{"info":[{"id":0,"hnow":0,"snow":65280,"temp":23},{"id":1,"hnow":1,"snow":65535,"temp":23}]}}}""")
        assertEquals(EXTERNAL_SPOOL_RIGHT, external.activeAmsId)
        assertEquals("TPU", external.activeTray!!.type)
    }

    @Test
    fun signatureRequirementOfPrintersWithoutTheFunField() {
        // values of a P1S: switching the developer mode on clears bit 4 of "flag3"
        assertEquals(false, flat("""{"flag3":90783}""").acceptsLanCommands)
        assertEquals(true, flat("""{"flag3":90767}""").acceptsLanCommands)
        // an empty "fun" counts as absent
        assertEquals(false, flat("""{"fun":"","flag3":65552}""").acceptsLanCommands)
        assertEquals(true, flat("""{"fun":"","flag3":65536}""").acceptsLanCommands)
        // "fun" decides where it is reported
        assertEquals(true, flat("""{"fun":"10000000","flag3":65552}""").acceptsLanCommands)
        assertEquals(false, flat("""{"fun":"20000000","flag3":65536}""").acceptsLanCommands)
        assertNull(flat().acceptsLanCommands)
    }

    @Test
    fun fanSpeedsOfTheAirDuct() {
        val parsed = h2d(
            """{"fan_gear":255,"device":{"airduct":{"parts":[
                {"id":16,"state":30,"func":0,"range":6553600},{"id":32,"state":100},{"id":48,"state":321},{"id":96,"state":50},
                {"id":17,"state":90}]}}}""",
        )
        assertEquals(30, parsed.partFanPercent)
        assertEquals(100, parsed.auxFanPercent)
        // only the low byte is the speed
        assertEquals(65, parsed.chamberFanPercent)

        // a printer whose air duct has no such fan
        val partOnly = h2d("""{"device":{"airduct":{"parts":[{"id":16,"state":80}]}}}""")
        assertEquals(80, partOnly.partFanPercent)
        assertNull(partOnly.auxFanPercent)
        assertNull(partOnly.chamberFanPercent)
    }

    @Test
    fun fanSpeedsOfOlderPrinters() {
        // one byte per fan: 255, 178 and 45 of 255
        val bytes = flat("""{"fan_gear":2994943,"cooling_fan_speed":"3","big_fan1_speed":"3","big_fan2_speed":"3"}""")
        assertEquals(100, bytes.partFanPercent)
        assertEquals(70, bytes.auxFanPercent)
        assertEquals(18, bytes.chamberFanPercent)

        // steps 0..15
        val steps = flat("""{"cooling_fan_speed":"15","big_fan1_speed":"10","big_fan2_speed":"2"}""")
        assertEquals(100, steps.partFanPercent)
        assertEquals(60, steps.auxFanPercent)
        assertEquals(10, steps.chamberFanPercent)
        assertEquals(0, flat("""{"cooling_fan_speed":"1"}""").partFanPercent)
        assertEquals(100, flat("""{"cooling_fan_speed":99}""").partFanPercent)

        val nothing = flat()
        assertNull(nothing.partFanPercent)
        assertNull(nothing.auxFanPercent)
        assertNull(nothing.chamberFanPercent)

        // the A1 reports numbers for fans it does not have
        val a1 = flat("""{"fan_gear":2994943}""", hint = "N2S")
        assertEquals(100, a1.partFanPercent)
        assertNull(a1.auxFanPercent)
        assertNull(a1.chamberFanPercent)
    }

    @Test
    fun cameraWithAnRtspAddress() {
        val parsed = h2d("""{"ipcam":{"ipcam_dev":"1","rtsp_url":"rtsps://192.168.2.45:322/streaming/live/1","resolution":"1080p"}}""")
        assertEquals(
            CameraInfo(present = true, kind = CameraKind.RTSPS, rtspUrl = "rtsps://192.168.2.45:322/streaming/live/1", liveViewDisabled = false, resolution = "1080p"),
            parsed.camera,
        )
        assertEquals("/streaming/live/1", parsed.camera.streamPath)
        assertEquals(CameraKind.RTSPS, parsed.capabilities.camera)

        val plain = flat("""{"ipcam":{"rtsp_url":"rtsp://192.168.2.45/live"}}""").camera
        assertEquals(CameraKind.RTSP, plain.kind)
        assertNull(plain.present)
        assertEquals("/live", plain.streamPath)
    }

    @Test
    fun cameraSwitchedOffOrMissing() {
        val off = h2d("""{"ipcam":{"ipcam_dev":"1","rtsp_url":"disable"}}""").camera
        assertTrue(off.liveViewDisabled)
        assertEquals(CameraKind.RTSPS, off.kind)
        assertEquals("disable", off.rtspUrl)
        assertNull(off.streamPath)

        // a printer of an unknown model that reports an RTSP address field has an RTSP camera
        val unknownOff = flat("""{"ipcam":{"rtsp_url":"disable"}}""").camera
        assertTrue(unknownOff.liveViewDisabled)
        assertEquals(CameraKind.RTSPS, unknownOff.kind)

        val none = h2d("""{"ipcam":{"ipcam_dev":"0","rtsp_url":""}}""").camera
        assertEquals(CameraKind.NONE, none.kind)
        assertEquals(false, none.present)
        assertFalse(none.liveViewDisabled)

        // an address that is not one (some recordings are made unreadable): the model decides
        val hidden = h2d("""{"ipcam":{"rtsp_url":"**REDACTED**"}}""").camera
        assertEquals(CameraKind.RTSPS, hidden.kind)
        assertNull(hidden.streamPath)
    }

    @Test
    fun cameraOfPrintersWithoutRtsp() {
        // P1 and A1 report no address; their cameras send single pictures
        for (code in listOf("C11", "C12", "N1", "N2S", "N9")) {
            val camera = flat("""{"ipcam":{"ipcam_dev":"1","ipcam_record":"enable","resolution":"720p"}}""", hint = code).camera
            assertEquals(code, CameraKind.JPEG_STREAM, camera.kind)
            assertEquals(true, camera.present)
            assertFalse(camera.liveViewDisabled)
            assertEquals("", camera.rtspUrl)
        }
        // nothing reported at all: what the model says
        assertEquals(CameraInfo(kind = CameraKind.JPEG_STREAM), flat(hint = "C12").camera)
        assertEquals(CameraInfo(kind = CameraKind.RTSPS), flat(hint = "O1S").camera)
        assertEquals(CameraInfo(kind = CameraKind.UNKNOWN), flat().camera)

        // the printer can also name the kind itself
        fun local(value: String) = flat("""{"ipcam":{"liveview":{"local":"$value"}}}""").camera
        assertEquals(CameraKind.JPEG_STREAM, local("local").kind)
        assertEquals(CameraKind.RTSPS, local("rtsps").kind)
        assertEquals(CameraKind.RTSP, local("rtsp").kind)
        assertEquals(CameraKind.NONE, local("none").kind)
        assertTrue(local("disabled").liveViewDisabled)
        assertEquals(CameraKind.UNKNOWN, local("disabled").kind)
    }

    @Test
    fun cameraAddressIsReducedToWhatAClientMayUse() {
        fun camera(url: String) = flat("""{"ipcam":{"rtsp_url":"$url"}}""").camera
        // the host of the report is never needed: a client connects to the printer it was set up for
        assertEquals("/streaming/live/1", camera("rtsps://203.0.113.9:322/streaming/live/1?token=1#x").streamPath)
        assertEquals("/", camera("rtsps://192.168.1.5:322").streamPath)
        assertNull(camera("rtsps://192.168.1.5/a b").streamPath)
        assertNull(camera("http://192.168.1.5/live").streamPath)
        // a user name or password does not get into the status
        val secret = camera("rtsps://bblp:12@34:5678@192.168.1.5:322/streaming/live/1")
        assertEquals("rtsps://192.168.1.5:322/streaming/live/1", secret.rtspUrl)
        assertEquals("/streaming/live/1", secret.streamPath)
        assertEquals(CameraKind.RTSPS, secret.kind)
        // A password with '/', '?' or '#' in it ends the host part early. What is left must be
        // host[:port] with nothing like "user:pass@" after it, so an '@' in the path is not kept
        // either: "rtsps://h/x@y" and "rtsps://bblp:12/cd@h/s" (password "12/cd") look alike.
        for (value in listOf(
            "rtsps://bblp:ab#cd@192.168.1.5/s",
            "rtsps://bblp:ab?cd@192.168.1.5/s",
            "rtsps://bblp:ab/cd@192.168.1.5/s",
            "rtsps://bblp:12/cd@192.168.1.5/s",
            "rtsps://bblp:12?cd@192.168.1.5/s",
            "rtsps://bblp:12#cd@192.168.1.5/s",
            "rtsps://u:p@bblp:ab/s",
            "rtsps://192.168.1.5/x@y",
            "rtsps://192.168.1.5:322/streaming/live/1?user=u@x",
            "rtsps://bblp:ab",
            "rtsps://192.168.1.5:123456/s",
            "rtsps://u:p@/s",
            "rtsps:///s",
            "rtsps://h/s\r\nu:p@x",
            "rtsps://h/s\nx",
            "rtsps://h\u0000/s",
            "rtsps://u:p\t@h/s",
        )) {
            assertEquals(value, "", CameraInfo.withoutCredentials(value))
            assertEquals(value, "", camera(value.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t").replace("\u0000", "\\u0000")).rtspUrl)
        }
        // what a printer reports, and other plain forms, stay as they are
        for (value in listOf(
            "rtsps://192.168.1.5:322/streaming/live/1",
            "rtsp://192.168.1.5/live",
            "rtsps://printer.local:322/streaming/live/1?x=1#y",
            "rtsps://[fe80::1]:322/s",
            "rtsps://192.168.1.5",
        )) {
            assertEquals(value, value, CameraInfo.withoutCredentials(value))
        }
        assertEquals("rtsps://[fe80::1]:322/s", CameraInfo.withoutCredentials("rtsps://u:p@[fe80::1]:322/s"))
        // also with spaces around it
        val spaced = camera(" rtsps://u:p@192.168.1.5:322/streaming/live/1 ")
        assertEquals("rtsps://192.168.1.5:322/streaming/live/1", spaced.rtspUrl)
        assertEquals("/streaming/live/1", spaced.streamPath)
        assertEquals(CameraKind.RTSPS, spaced.kind)
        assertEquals("rtsps://h/s", CameraInfo.withoutCredentials("\t rtsps://user:secret@h/s\r\n"))
        // what is not an address of the form scheme://host/path can hide a password anywhere
        val odd = camera("rtsps:u:p@192.168.1.5/s")
        assertEquals("", odd.rtspUrl)
        assertNull(odd.streamPath)
        for (value in listOf("u:p@192.168.1.5/s", "//u:p@h/s", "**REDACTED**", "rtsps:/u:p@h/s")) {
            assertEquals(value, "", CameraInfo.withoutCredentials(value))
        }
        // nothing reported, or watching switched off on the printer
        assertEquals("", CameraInfo.withoutCredentials("  "))
        assertEquals("disable", camera(" disable").rtspUrl)
        assertTrue(camera(" disable").liveViewDisabled)
    }

    @Test
    fun chamberLight() {
        fun light(mode: String) = flat("""{"lights_report":[{"node":"work_light","mode":"flashing"},{"node":"chamber_light","mode":"$mode"}]}""").chamberLight
        assertEquals(true, light("on"))
        assertEquals(false, light("off"))
        assertEquals(true, light("flashing"))
        assertNull(flat().chamberLight)
        assertNull(flat("""{"lights_report":[{"node":"work_light","mode":"on"}]}""").chamberLight)

        // without the list the newer printers still tell it in bit 7 of "cfg"
        assertEquals(true, status.chamberLight)
        assertEquals(false, h2d("""{"cfg":"3C5FDA59"}""").chamberLight)
        assertEquals(false, h2d("""{"lights_report":[{"node":"chamber_light","mode":"off"}]}""").chamberLight)
    }

    @Test
    fun speedLevel() {
        assertEquals(0, flat().speedLevel)
        assertEquals(1, flat("""{"spd_lvl":1}""").speedLevel)
        assertEquals(4, flat("""{"spd_lvl":"4"}""").speedLevel)
        // bits 8 to 10 of "cfg"
        assertEquals(2, status.speedLevel)
        assertEquals(3, h2d("""{"cfg":"3C5FDBD9"}""").speedLevel)
        assertEquals(1, h2d("""{"cfg":"3C5FDBD9","spd_lvl":1}""").speedLevel)
    }

    @Test
    fun currentFileAndPlate() {
        assertEquals("", status.gcodeFile)
        assertNull(status.plateIndex)
        assertNull(status.plateCount)

        val third = h2d("""{"gcode_file":"/data/Metadata/plate_3.gcode","plate_idx":3,"plate_cnt":4,"plate_id":3}""")
        assertEquals("/data/Metadata/plate_3.gcode", third.gcodeFile)
        assertEquals(3, third.plateIndex)
        assertEquals(4, third.plateCount)

        // older printers only name the G-code inside the print file
        assertEquals(2, flat("""{"gcode_file":"/data/Metadata/plate_2.gcode"}""").plateIndex)
        assertEquals(12, flat("""{"gcode_file":"Metadata/plate_12.gcode","plate_idx":"0"}""").plateIndex)
        assertEquals(5, flat("""{"gcode_file":"/data/Metadata/plate_1.gcode","plate_idx":"5"}""").plateIndex)

        val whole = flat("""{"gcode_file":"cube.gcode.3mf","plate_idx":0,"plate_cnt":0}""")
        assertEquals("cube.gcode.3mf", whole.gcodeFile)
        assertNull(whole.plateIndex)
        assertNull(whole.plateCount)
        assertNull(StatusParser.plateOfFile("plate_0.gcode"))
        assertNull(StatusParser.plateOfFile("my_plate_2.gcode.3mf"))
        assertNull(StatusParser.plateOfFile(""))
    }

    @Test
    fun chamberTemperatureOnlyWhereItIsMeasured() {
        // printers without a sensor report a fixed number
        assertNull(flat(hint = "N2S").chamberTemperature)
        assertNull(flat(hint = "N1").chamberTemperature)
        assertNull(flat(hint = "C11").chamberTemperature)
        assertNull(flat(hint = "N9").chamberTemperature)
        // The P1S description has "support_chamber" but also "support_chamber_temp_display":
        // false (C12.json), and Bambu Studio shows no chamber temperature for it.
        assertNull(flat(hint = "C12").chamberTemperature)
        assertNull(flat(version = """{"command":"get_version","module":[{"name":"ota","product_name":"Bambu Lab P1S"}]}""").chamberTemperature)
        assertEquals(5, flat(hint = "BL-P001").chamberTemperature)
        assertEquals(5, flat(hint = "C13").chamberTemperature)
        assertEquals(5, flat().chamberTemperature)
    }

    @Test
    fun capabilitiesOfAKnownModel() {
        val capabilities = status.capabilities
        assertEquals("O1D", capabilities.model.code)
        assertEquals(2, capabilities.nozzleCount)
        assertTrue(capabilities.isDualNozzle)
        assertFalse(capabilities.nozzleRack)
        assertEquals(StorageKind.USB, capabilities.storage)
        assertEquals(CameraKind.RTSPS, capabilities.camera)
        assertEquals(2, capabilities.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, capabilities.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, capabilities.flowCalibration)
        assertTrue(capabilities.nozzleOffsetCalibration)
        assertEquals(PrintJob.UrlStyle.HOST_STYLE, capabilities.urlStyle)
        assertEquals(mapOf(0 to AmsUnit.KIND_AMS_2_PRO, 1 to AmsUnit.KIND_AMS_2_PRO), capabilities.amsKinds)
    }

    @Test
    fun capabilitiesOfAnUnknownModelComeFromItsReport() {
        // the H2D report without anything that names the model
        val twoNozzles = StatusParser.parse(TestData.h2dPrint()).capabilities
        assertFalse(twoNozzles.model.known)
        assertEquals(2, twoNozzles.nozzleCount)
        assertTrue(twoNozzles.nozzleOffsetCalibration)
        assertFalse(twoNozzles.nozzleRack)
        assertEquals(2, twoNozzles.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, twoNozzles.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, twoNozzles.flowCalibration)
        assertEquals(StorageKind.UNKNOWN, twoNozzles.storage)
        assertEquals(CameraKind.UNKNOWN, twoNozzles.camera)

        fun unknown(changes: String) = StatusParser.parse(mergeJson(TestData.h2dPrint(), TestData.parse(changes))).capabilities
        // bit 7 of "fun": the printer can calibrate the flow
        assertEquals(CalibrationChoice.NONE, unknown("""{"fun":"18FFF9C7F"}""").flowCalibration)
        // bit 60 of "fun": hotend rack
        val rack = unknown("""{"fun":"100000018FFF9CFF"}""")
        assertTrue(rack.nozzleRack)
        assertTrue(rack.nozzleOffsetCalibration)
        // the list of storage devices
        assertEquals(StorageKind.USB, unknown("""{"device":{"storage":[{"name":"usb","total":"1","used":"0"}]}}""").storage)
        assertEquals(StorageKind.SD_CARD, unknown("""{"device":{"storage":[{"name":"sdcard"}]}}""").storage)

        // an unknown printer that reports in the older way gets what every older printer can do
        val old = flat().capabilities
        assertEquals(1, old.nozzleCount)
        assertFalse(old.nozzleOffsetCalibration)
        assertEquals(CalibrationChoice.ON_OFF, old.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF, old.flowCalibration)
        assertEquals(mapOf(0 to AmsUnit.KIND_UNKNOWN), old.amsKinds)
    }

    @Test
    fun theReportWinsOverTheModelTable() {
        // said to be an H2D, and it reports a memory card
        val withCard = flat("""{"device":{"storage":[{"name":"sdcard"}]}}""", hint = "O1D").capabilities
        assertEquals("O1D", withCard.model.code)
        assertEquals(StorageKind.SD_CARD, withCard.storage)
        // The single nozzle fields of the older form do not tell the number of nozzles (the
        // printers with two send them as well); the extruder state does (bits 0 to 3).
        assertEquals(2, withCard.nozzleCount)
        val single = h2d("""{"device":{"extruder":{"state":1}}}""", hint = "O1D").capabilities
        assertEquals("O1D", single.model.code)
        assertEquals(1, single.nozzleCount)
        assertFalse(single.isDualNozzle)

        // an A2L with a USB stick
        assertEquals(StorageKind.USB, flat("""{"device":{"storage":[{"name":"usb"}]}}""", hint = "N9").capabilities.storage)
        assertEquals(StorageKind.SD_CARD, flat(hint = "N9").capabilities.storage)

        // camera: the reported address decides
        assertEquals(CameraKind.RTSPS, flat("""{"ipcam":{"rtsp_url":"rtsps://10.0.0.2:322/streaming/live/1"}}""", hint = "C12").capabilities.camera)
        assertEquals(CameraKind.JPEG_STREAM, flat(hint = "C12").capabilities.camera)

        // a first generation printer whose firmware knows the newer AMS units needs the detailed mapping
        assertEquals(1, flat(hint = "BL-P001").capabilities.amsMappingVersion)
        val newerAms = flat("""{"ams":{"ams":[{"id":"0","info":"1003","tray":[]},{"id":"128","info":"2004","tray":[]}]}}""", hint = "BL-P001")
        assertEquals(2, newerAms.capabilities.amsMappingVersion)
        assertEquals(mapOf(0 to AmsUnit.KIND_AMS_2_PRO, 128 to AmsUnit.KIND_AMS_HT), newerAms.capabilities.amsKinds)
    }

    @Test
    fun calibrationChoicesByFamily() {
        // first generation: on or off
        val x1 = flat(hint = "BL-P001").capabilities
        assertEquals(CalibrationChoice.ON_OFF, x1.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF, x1.flowCalibration)
        assertFalse(x1.nozzleOffsetCalibration)
        // the P1 series has no flow calibration, whatever its bit fields say
        assertEquals(CalibrationChoice.NONE, flat(hint = "C12").capabilities.flowCalibration)
        val p1 = flat("""{"fun":"3FF","aux":"1004","cfg":"100","stat":"0"}""", hint = "C11").capabilities
        assertEquals(CalibrationChoice.NONE, p1.flowCalibration)
        assertEquals(CalibrationChoice.ON_OFF, p1.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF, flat(hint = "N2S").capabilities.flowCalibration)
        // an X1 whose firmware says that it cannot calibrate the flow
        assertEquals(CalibrationChoice.NONE, flat("""{"fun":"37F","aux":"1004","cfg":"100","stat":"0"}""", hint = "BL-P001").capabilities.flowCalibration)
        // newer printers: on, off or automatic
        for (code in listOf("O1S", "N7", "N9")) {
            val capabilities = flat(hint = code).capabilities
            assertEquals(code, CalibrationChoice.ON_OFF_AUTO, capabilities.bedLeveling)
            assertEquals(code, CalibrationChoice.ON_OFF_AUTO, capabilities.flowCalibration)
            assertFalse(code, capabilities.nozzleOffsetCalibration)
        }
        for (code in listOf("O1D", "O1E", "O1C2", "N6", "N10", "N11")) assertTrue(code, flat(hint = code).capabilities.nozzleOffsetCalibration)
    }

    @Test
    fun flowCalibrationOfPrintersWithoutTheBitFieldsFollowsTheirHomeFlag() {
        // bit 16 of "home_flag" (Bambu Studio, parse_home_flag); the recorded A1 reports 863847839
        val able = 863847839L
        val unable = able and (1L shl 16).inv()
        fun flow(homeFlag: Long, hint: String? = null) = flat("""{"home_flag":$homeFlag}""", hint).capabilities.flowCalibration
        assertEquals(CalibrationChoice.ON_OFF, flow(able, "N2S"))
        assertEquals(CalibrationChoice.NONE, flow(unable, "N2S"))
        assertEquals(CalibrationChoice.NONE, flow(unable, "BL-P001"))
        assertEquals(CalibrationChoice.NONE, flow(unable, "N1"))
        // an unknown printer that reports in the older form
        assertEquals(CalibrationChoice.ON_OFF, flow(able))
        assertEquals(CalibrationChoice.NONE, flow(unable))
        // the flags come as a signed number (the recorded X1 Carbon: -1067070064)
        assertEquals(CalibrationChoice.ON_OFF, flow(-1067070064L, "BL-P001"))
        assertEquals(CalibrationChoice.NONE, flow(-1067070064L - 65536, "BL-P001"))
        // the P1 series never, whatever the bit says
        assertEquals(CalibrationChoice.NONE, flow(able, "C11"))
        // where the newer bit fields are reported, bit 7 of "fun" decides (Bambu Studio reads it last)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, h2d("""{"home_flag":$unable}""").capabilities.flowCalibration)

        // the start command of an A1 that cannot calibrate the flow does not ask for it
        fun command(capabilities: PrinterCapabilities) = PrintJob.startCommand(
            "1", "a.gcode.3mf", 1, mapOf(0 to FilamentSource(0, 0)), PrintOptions(flowCalibration = Calibration.ON), capabilities, "9",
        ).obj("print")!!
        val unableA1 = command(flat("""{"home_flag":$unable}""", hint = "N2S").capabilities)
        assertEquals(false, unableA1.bool("flow_cali"))
        assertEquals(0, unableA1.int("extrude_cali_flag"))
        val ableA1 = command(flat("""{"home_flag":$able}""", hint = "N2S").capabilities)
        assertEquals(true, ableA1.bool("flow_cali"))
        assertEquals(1, ableA1.int("extrude_cali_flag"))
    }

    @Test
    fun numberOfNozzlesComesFromTheExtruderState() {
        // bits 0 to 3 of the extruder state, at most two (Bambu Studio, DevExtruderSystem.cpp)
        assertEquals(2, status.capabilities.nozzleCount)
        assertEquals(2, h2d("""{"device":{"extruder":{"state":3}}}""").capabilities.nozzleCount)
        assertEquals(1, h2d("""{"device":{"extruder":{"state":17}}}""").capabilities.nozzleCount)
        // a state without a number leaves it to the table
        assertEquals(2, h2d("""{"device":{"extruder":{"state":16}}}""").capabilities.nozzleCount)
        // more than two inlets of its own: a hotend rack, from which one extruder prints
        val rack = h2d("""{"vir_slot":[{"id":"255"},{"id":"254"},{"id":"253"}]}""")
        assertEquals(1, rack.capabilities.nozzleCount)

        // A report that names one extruder of two, or only the single nozzle fields, does not
        // make a two-nozzle printer a one-nozzle printer.
        val oneOfTwo = StatusParser.parse(
            TestData.parse("""{"device":{"extruder":{"info":[{"id":0,"temp":13107400}]}}}"""),
            TestData.h2dVersion(),
        )
        assertEquals(StatusFormat.DEVICE_TREE, oneOfTwo.statusFormat)
        assertEquals(2, oneOfTwo.capabilities.nozzleCount)
        val singleFields = StatusParser.parse(TestData.parse("""{"nozzle_temper":79,"nozzle_target_temper":0}"""), null, "O1D")
        assertEquals(StatusFormat.FLAT, singleFields.statusFormat)
        assertTrue(singleFields.capabilities.isDualNozzle)

        // an unknown printer without the state: the extruders it lists
        fun unknown(info: String) = StatusParser.parse(TestData.parse("""{"device":{"extruder":{"info":$info}}}""")).capabilities.nozzleCount
        assertEquals(2, unknown("""[{"id":0},{"id":1}]"""))
        assertEquals(1, unknown("""[{"id":0}]"""))
    }

    @Test
    fun kindsOfFilamentSystems() {
        fun units(ams: String, hint: String? = null) = flat("""{"ams":$ams}""", hint).amsUnits

        val lite = units("""{"ams":[{"id":"16","info":"30001005","tray":[
            {"id":"0","tray_type":"PLA","tray_color":"FFFFFFFF"},{"id":"1","tray_type":"PETG","tray_color":"0ACC38FF","state":3}]}],
            "tray_exist_bits":"2000000"}""").single()
        assertEquals(AmsUnit.KIND_AMS_LITE_A2, lite.kind)
        assertEquals("AMS lite", lite.name)
        assertEquals(NOZZLE_RIGHT, lite.nozzleId)
        // the slots of this unit are bits 24 to 27
        assertEquals(listOf(false, true), lite.trays.map { it.loaded })

        val nine = units("""{"ams":[{"id":"32","info":"240002006","tray":[
            {"id":"0","tray_type":"PLA"},{"id":"1","tray_type":"PLA"},{"id":"2","tray_type":"PLA"},{"id":"8","tray_type":"PLA"}]}],
            "tray_exist_bits":"1030000000"}""").single()
        assertEquals(AmsUnit.KIND_AMS_3H, nine.kind)
        assertEquals("AMS 3H", nine.name)
        // bits 28 to 36
        assertEquals(listOf(true, true, false, true), nine.trays.map { it.loaded })

        val seven = units("""{"ams":[{"id":"36","info":"240002007","tray":[
            {"id":"0","tray_type":"PLA"},{"id":"1","tray_type":"PLA"},{"id":"2","tray_type":"PLA"}]}],
            "tray_exist_bits":"6000000000"}""").single()
        assertEquals(AmsUnit.KIND_AMS_3P, seven.kind)
        assertEquals("AMS 3P", seven.name)
        // bits 37 to 43
        assertEquals(listOf(true, true, false), seven.trays.map { it.loaded })

        val dryers = units("""{"ams":[{"id":"129","info":"2104","tray":[{"id":"0","tray_type":"PA"}]},
            {"id":"128","info":"2004","tray":[{"id":"0","tray_type":"PA"}]},
            {"id":"2","info":"E03","tray":[{"id":"1","tray_type":"PLA"},{"id":"0","tray_type":"PLA"}]}],"tray_exist_bits":"20200"}""")
        assertEquals(listOf(2, 128, 129), dryers.map { it.id })
        assertEquals(listOf("AMS 2 Pro", "AMS HT", "AMS HT"), dryers.map { it.name })
        // not connected to a nozzle, right, left
        assertEquals(listOf(null, NOZZLE_RIGHT, NOZZLE_LEFT), dryers.map { it.nozzleId })
        // unit 2 has the bits 8 to 11, the dryers one bit each from 16
        assertEquals(listOf(true, false), dryers[0].trays.map { it.loaded })
        assertFalse(dryers[1].trays.single().loaded)
        assertTrue(dryers[2].trays.single().loaded)
    }

    @Test
    fun filamentSystemsOfOlderFirmware() {
        // without "info" the kind is only known for the A1 series and for the number range of the AMS HT
        assertEquals(AmsUnit.KIND_UNKNOWN, flat().amsUnits.single().kind)
        assertEquals("AMS", flat().amsUnits.single().name)
        assertEquals(AmsUnit.KIND_AMS_LITE, flat(hint = "N2S").amsUnits.single().kind)
        assertEquals("AMS lite", flat(hint = "N1").amsUnits.single().name)
        // slots 0, 1 and 3 hold a spool; the empty slot 2 is reported without any content
        assertEquals(listOf(true, true, false, true), flat().amsUnits.single().trays.map { it.loaded })
        // a slot whose bit is not set is empty, whatever it is still reported with
        assertEquals(listOf(true, false, false, false), flat("""{"ams":{"tray_exist_bits":"1"}}""").amsUnits.single().trays.map { it.loaded })

        // an AMS HT without "info": its place in the bit field is not certain, so its own data decides
        val dryer = flat("""{"ams":{"ams":[{"id":"128","tray":[{"id":"0","tray_type":"PLA","tray_color":"F7D959FF"}]}],"tray_exist_bits":"f"}}""")
        assertEquals(AmsUnit.KIND_AMS_HT, dryer.amsUnits.single().kind)
        assertTrue(dryer.amsUnits.single().trays.single().loaded)
    }

    @Test
    fun slotStateTellsWhetherThereIsASpool() {
        fun loaded(tray: String) = flat("""{"ams":{"ams":[{"id":"0","info":"1003","tray":[$tray]}],"tray_exist_bits":"1"}}""").amsUnits.single().trays.single().loaded
        assertTrue(loaded("""{"id":"0","tray_type":"PLA","state":11}"""))
        assertTrue(loaded("""{"id":"0","tray_type":"PLA","state":3}"""))
        assertTrue(loaded("""{"id":"0","tray_type":"PLA"}"""))
        // bit 0 of the state is the spool
        assertFalse(loaded("""{"id":"0","tray_type":"PLA","state":10}"""))
        assertFalse(loaded("""{"id":"0","state":11}"""))
        assertFalse(loaded("""{"id":"0"}"""))
    }

    @Test
    fun slotNumbersInTheBitFields() {
        assertEquals(3, AmsUnit.trayBit(0, 3, AmsUnit.KIND_AMS))
        assertEquals(9, AmsUnit.trayBit(2, 1, AmsUnit.KIND_AMS_2_PRO))
        assertEquals(6, AmsUnit.trayBit(1, 2, AmsUnit.KIND_AMS_LITE))
        assertEquals(15, AmsUnit.trayBit(3, 3, AmsUnit.KIND_UNKNOWN))
        assertEquals(16, AmsUnit.trayBit(128, 0, AmsUnit.KIND_AMS_HT))
        assertEquals(19, AmsUnit.trayBit(131, 0, AmsUnit.KIND_UNKNOWN))
        assertEquals(26, AmsUnit.trayBit(16, 2, AmsUnit.KIND_AMS_LITE_A2))
        assertEquals(36, AmsUnit.trayBit(32, 8, AmsUnit.KIND_AMS_3H))
        assertEquals(43, AmsUnit.trayBit(36, 6, AmsUnit.KIND_AMS_3P))
    }

    @Test
    fun inletsOfARackPrinterAreKeptApartFromTheExternalSpools() {
        val slots = (247..255).joinToString(",") { id ->
            if (id == 250) """{"id":"$id","tray_type":"PLA","tray_info_idx":"GFA00","tray_color":"FF0000FF"}"""
            else """{"id":"$id","tray_type":"","tray_color":"00000000"}"""
        }
        val parsed = h2d("""{"vir_slot":[$slots,{"id":"100","tray_type":"PLA"},{"tray_type":"PLA"}]}""")
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), parsed.externalSpools.map { it.amsId })
        assertEquals(listOf(253, 252, 251, 250, 249, 248, 247), parsed.rackSpools.map { it.amsId })
        val inlet = parsed.tray(250, 0)!!
        assertTrue(inlet.loaded)
        assertTrue(inlet.isExternal)
        assertEquals("#FF0000", inlet.color)
        assertFalse(parsed.tray(249, 0)!!.loaded)
        assertNull(parsed.tray(100, 0))
        // More than two inlets mean one extruder (Bambu Studio, DevExtruderSystem.cpp ParseV2_0),
        // whatever the extruder list holds: every AMS feeds it, and of the inlets that are not
        // AMS slots only the right external spool, never one of the rack.
        assertEquals(2, parsed.nozzles.size)
        assertEquals(1, parsed.capabilities.nozzleCount)
        assertFalse(parsed.isDualNozzle)
        assertEquals(listOf(0, 0, 0, 0, 1, 1, 1, 1, EXTERNAL_SPOOL_RIGHT), parsed.traysForNozzle(NOZZLE_RIGHT).map { it.amsId })
        assertEquals(parsed.traysForNozzle(NOZZLE_RIGHT), parsed.traysForNozzle(NOZZLE_LEFT))

        assertTrue(status.rackSpools.isEmpty())
        assertTrue(flat().rackSpools.isEmpty())
        assertFalse(FilamentTray(128, 0, true, "PLA", "", "", null, -1).isExternal)
    }

    @Test
    fun singleExternalSpoolOfOlderPrintersIsTheRightOne() {
        val spool = flat().externalSpools.single()
        assertEquals(EXTERNAL_SPOOL_RIGHT, spool.amsId)
        assertEquals("TPU", spool.type)
        assertEquals("#00FF00", spool.color)
        assertTrue(spool.loaded)
        // no spool holder data at all
        assertTrue(StatusParser.parse(TestData.parse("""{"gcode_state":"IDLE"}""")).externalSpools.isEmpty())
    }

    @Test
    fun storageStateOfOlderPrinters() {
        // bits 8 and 9 of "home_flag"
        assertEquals(StorageState.NONE, flat("""{"home_flag":0}""").storage)
        assertEquals(StorageState.NORMAL, flat("""{"home_flag":256}""").storage)
        assertEquals(StorageState.ABNORMAL, flat("""{"home_flag":512}""").storage)
        assertEquals(StorageState.READ_ONLY, flat("""{"home_flag":768}""").storage)
        // without it the plain switch
        assertEquals(StorageState.NORMAL, flat().storage)
        assertEquals(StorageState.NONE, flat("""{"sdcard":false}""").storage)
    }

    @Test
    fun odditiesInAReportDoNotBreakTheParser() {
        // seen in a recording: a "device" tree whose nozzle entry is a number, next to the older single fields
        val parsed = flat("""{"device":{"fan":57130,"nozzle":{"0":{"info":136,"temp":14418139},"info":7},"extruder":{"info":7}},"hms":[7,{"attr":1}],
            "ams":{"ams":[7,{"humidity":"2"},{"id":"1","tray":[3,{"tray_type":"PLA"}]}]},"lights_report":{"node":"chamber_light"},"ipcam":[]}""")
        assertEquals(StatusFormat.FLAT, parsed.statusFormat)
        assertEquals(215, parsed.nozzles.single().temperature)
        assertEquals(220, parsed.nozzles.single().targetTemperature)
        assertEquals(listOf(1), parsed.amsUnits.map { it.id })
        assertTrue(parsed.amsUnits.single().trays.isEmpty())
        assertTrue(parsed.hms.isEmpty())
        assertNull(parsed.chamberLight)
        assertEquals(CameraKind.UNKNOWN, parsed.camera.kind)
    }
}
