package io.github.madtreasures.slicy.printerlink

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * Runs the status parser on recorded reports of real printers and prints what it understood.
 * Enabled with -PprinterlinkSamples=<directory with *.json>. A file is either a message as
 * sent by the printer ({"print": {...}}) or has the layout of the mock data of the
 * "ha-bambulab" project ({"pushall": {"print": ...}, "get_version": {"info": ...}}).
 *
 * The tests that name a printer expect the files of that project (MOCK-<name>.json): one
 * complete report each of an A1, A2L, H2C, H2D (two of them), H2D Pro, H2S, H3C, P1P, P2S, P3C,
 * X1 Carbon and X2D, and one of a printer that does not name its model. When a directory is
 * given, every one of them has to be there.
 *
 * The P3C file is not a recording of its own: it is an edited copy of the H3C one (most of its
 * values are the same, down to the extruder's filament, the storage and the camera's free
 * space). It shows that the parser copes with such a report, not how a P3C reports.
 */
class RecordedSamplesTest {
    @Test
    fun recordedReportsCanBeParsed() {
        val directory = System.getProperty("printerlink.samples")
        Assume.assumeTrue("needs -PprinterlinkSamples=<directory>", !directory.isNullOrBlank())
        val files = File(directory!!).listFiles { file -> file.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue("no samples in $directory", files.isNotEmpty())
        var parsed = 0
        for (file in files) {
            val root = Json.parseToJsonElement(file.readText()) as? JsonObject ?: continue
            val print = root.obj("pushall")?.obj("print") ?: root.obj("print") ?: continue
            val version = root.obj("get_version")?.obj("info")
            val status = StatusParser.parse(print, version)
            parsed++
            println(
                "${file.name}: '${status.productName}' fw ${status.firmware} state=${status.gcodeState} ${status.percent}% " +
                    "layer ${status.layer}/${status.totalLayers} bed=${status.bedTemperature}/${status.bedTargetTemperature} " +
                    "chamber=${status.chamberTemperature} storage=${status.storage} lanCommands=${status.acceptsLanCommands} " +
                    "active=${status.activeNozzleId}",
            )
            for (nozzle in status.nozzles) {
                println(
                    "    nozzle ${nozzle.id}: ${nozzle.diameter} ${nozzle.typeCode} '${nozzle.flowType}' " +
                        "${nozzle.temperature}/${nozzle.targetTemperature} loaded=${nozzle.loadedAmsId}/${nozzle.loadedSlotId}",
                )
            }
            for (unit in status.amsUnits) {
                println(
                    "    ams ${unit.id} kind=${unit.kind} nozzle=${unit.nozzleId}: " +
                        unit.trays.joinToString { if (it.loaded) "${it.type} ${it.color} ${it.filamentId}" else "-" },
                )
            }
            println("    external: " + status.externalSpools.joinToString { "${it.amsId}=" + if (it.loaded) "${it.type} ${it.color}" else "-" })
        }
        assertTrue("no status report found in the samples", parsed > 0)
    }

    // ---------------------------------------------------------------- reading the samples

    private class Sample(val name: String, val print: JsonObject, val version: JsonObject?) {
        val status: PrinterStatus = StatusParser.parse(print, version)
    }

    private fun sampleFiles(): List<File> {
        val directory = System.getProperty("printerlink.samples")
        Assume.assumeTrue("needs -PprinterlinkSamples=<directory>", !directory.isNullOrBlank())
        return File(directory!!).listFiles { file -> file.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
    }

    private fun read(file: File): Sample? {
        val root = Json.parseToJsonElement(file.readText()) as? JsonObject ?: return null
        val print = root.obj("pushall")?.obj("print") ?: root.obj("print") ?: return null
        return Sample(file.name, print, root.obj("get_version")?.obj("info"))
    }

    private fun allSamples(): List<Sample> {
        val samples = sampleFiles().mapNotNull { read(it) }
        assertTrue("no status report found in the samples", samples.isNotEmpty())
        return samples
    }

    private fun sample(name: String): Sample {
        val file = sampleFiles().firstOrNull { it.name == "MOCK-$name.json" }
        // a directory was given: a recording that is not there is an error, not a reason to skip
        assertNotNull("the samples in ${System.getProperty("printerlink.samples")} do not contain MOCK-$name.json", file)
        return read(file!!) ?: error("${file.name} contains no status report")
    }

    /** The files that the tests of single printers read (see the class comment). */
    private val expectedSamples = listOf(
        "A1", "A2L", "H2C", "H2D", "H2DEXTSPOOLACTIVE", "H2DPRO", "H2S", "H3C", "MISC", "P1PNOAMS", "P2S", "P3C", "X1CMULTIAMS", "X2D",
    )

    @Test
    fun everyExpectedRecordingIsThere() {
        val files = sampleFiles()
        val missing = expectedSamples.map { "MOCK-$it.json" }.filter { name -> files.none { it.name == name } }
        assertTrue("missing in ${System.getProperty("printerlink.samples")}: $missing", missing.isEmpty())
        for (name in expectedSamples) assertNotNull("MOCK-$name.json holds no status report", read(files.first { it.name == "MOCK-$name.json" }))
    }

    // ---------------------------------------------------------------- helpers

    private fun assertTray(tray: FilamentTray?, type: String, filamentId: String, color: String, remaining: Int, name: String? = null) {
        assertNotNull("no such slot", tray)
        tray!!
        assertTrue("$tray", tray.loaded)
        assertEquals(type, tray.type)
        assertEquals(filamentId, tray.filamentId)
        assertEquals(color, tray.color)
        assertEquals(remaining, tray.remaining)
        if (name != null) assertEquals(name, tray.name)
    }

    private fun loadedSlots(unit: AmsUnit): List<Int> = unit.trays.filter { it.loaded }.map { it.slotId }

    /** The "print" object of a start command for this printer, with one filament per given source. */
    private fun start(status: PrinterStatus, vararg sources: FilamentSource, options: PrintOptions = PrintOptions()): JsonObject =
        PrintJob.startCommand(
            sequenceId = "7",
            fileName = "probe.gcode.3mf",
            filamentCount = sources.size,
            sources = sources.withIndex().associate { it.index to it.value },
            options = options,
            printer = status.capabilities,
            jobId = "4711",
        ).obj("print")!!

    private fun flatMapping(print: JsonObject): List<Int> = print.arr("ams_mapping")!!.map { (it as JsonPrimitive).int }

    private fun detailedMapping(print: JsonObject): List<Pair<Int, Int>> =
        print.arr("ams_mapping2")!!.map { val entry = it as JsonObject; Pair(entry.int("ams_id")!!, entry.int("slot_id")!!) }

    /** bed levelling, flow calibration and nozzle offset calibration as numbers (0 off, 1 on, 2 automatic). */
    private fun calibration(print: JsonObject): List<Int> =
        listOf(print.int("auto_bed_leveling")!!, print.int("extrude_cali_flag")!!, print.int("nozzle_offset_cali")!!)

    // ---------------------------------------------------------------- all samples

    @Test
    fun everySampleGivesACompleteStatus() {
        val problems = ArrayList<String>()
        val samples = allSamples()
        for (sample in samples) {
            val status = sample.status
            val print = sample.print

            fun check(what: String, ok: Boolean) {
                if (!ok) problems.add("${sample.name}: $what")
            }
            check("status format", status.statusFormat != StatusFormat.UNKNOWN)
            check("state '${status.gcodeState}'", status.gcodeState in PrinterStatus.BUSY_STATES + PrinterStatus.READY_STATES)
            check("percent ${status.percent}", status.percent == print.int("mc_percent"))
            check("layers ${status.layer}/${status.totalLayers}", status.layer == print.int("layer_num") && status.totalLayers == print.int("total_layer_num"))
            check("job name", status.jobName == print.str("subtask_name"))
            check("nozzles ${status.nozzles}", status.nozzles.isNotEmpty() && status.nozzles.all { it.temperature in 0..400 && it.targetTemperature in 0..400 })
            check("nozzle count", status.capabilities.nozzleCount == status.nozzles.size)
            check("bed ${status.bedTemperature}/${status.bedTargetTemperature}", status.bedTemperature in 0..150 && status.bedTargetTemperature in 0..150)
            check("chamber ${status.chamberTemperature}", status.chamberTemperature == null || status.chamberTemperature in 0..100)
            check("storage ${status.storage}", status.storage == StorageState.NORMAL || status.storage == StorageState.NONE)
            check("part fan ${status.partFanPercent}", status.partFanPercent in 0..100)
            check("aux fan ${status.auxFanPercent}", status.auxFanPercent == null || status.auxFanPercent in 0..100)
            check("chamber fan ${status.chamberFanPercent}", status.chamberFanPercent == null || status.chamberFanPercent in 0..100)
            check("light ${status.chamberLight}", status.chamberLight != null)
            check("speed ${status.speedLevel}", status.speedLevel == 2) // "standard" in every sample
            check("camera ${status.camera}", status.camera.present == true && status.camera.kind in setOf(CameraKind.JPEG_STREAM, CameraKind.RTSPS))
            check("wifi '${status.wifiSignal}'", status.wifiSignal.endsWith("dBm"))
            check("firmware '${status.firmware}'", Regex("""\d\d\.\d\d\.\d\d\.\d\d""").matches(status.firmware))
            check("active nozzle ${status.activeNozzleId}", status.activeNozzleId == null || status.nozzle(status.activeNozzleId!!) != null)

            // every AMS unit and slot of the report is there, and a slot counts as loaded
            // exactly when the report names a material for it
            val units = print.obj("ams")?.arr("ams").orEmpty().map { it as JsonObject }
            check("AMS units ${status.amsUnits.map { it.id }}", status.amsUnits.map { it.id }.sorted() == units.map { it.int("id")!! }.sorted())
            for (unit in units) {
                val parsed = status.amsUnits.firstOrNull { it.id == unit.int("id") } ?: continue
                val trays = unit.arr("tray").orEmpty().map { it as JsonObject }
                check("slots of AMS ${parsed.id}", parsed.trays.map { it.slotId } == trays.map { it.int("id")!! })
                check("kind of AMS ${parsed.id}", parsed.kind != AmsUnit.KIND_UNKNOWN)
                for (tray in trays) {
                    val slot = parsed.trays.firstOrNull { it.slotId == tray.int("id") } ?: continue
                    check("AMS ${parsed.id} slot ${slot.slotId} loaded=${slot.loaded}", slot.loaded == !tray.str("tray_type").isNullOrEmpty())
                    if (slot.loaded) check("colour of AMS ${parsed.id} slot ${slot.slotId}", slot.color != null && Regex("#[0-9A-F]{6}").matches(slot.color!!))
                }
            }
            // every other filament inlet, too
            val virtual = print.arr("vir_slot")?.size ?: if (print.obj("vt_tray") != null) 1 else 0
            check("external spools ${status.externalSpools.size} + ${status.rackSpools.size}", status.externalSpools.size + status.rackSpools.size == virtual)
            check("external spool ids", status.externalSpools.all { it.amsId == EXTERNAL_SPOOL_RIGHT || it.amsId == EXTERNAL_SPOOL_LEFT })
            check("the right external spool", status.externalSpools.any { it.amsId == EXTERNAL_SPOOL_RIGHT })
            // the filament in use is one that the status knows (the P3C file, an edited copy of
            // the H3C recording, still names a slot of the H3C's unit 32 in its extruder)
            if (status.activeAmsId != null && sample.name != "MOCK-P3C.json") {
                check("active tray ${status.activeAmsId}/${status.activeSlotId}", status.activeTray != null)
            }
            check("AMS kinds", status.capabilities.amsKinds == status.amsUnits.associate { it.id to it.kind })
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        println("${samples.size} samples checked: " + samples.joinToString { "${it.name.removePrefix("MOCK-").removeSuffix(".json")}=${it.status.model.code.ifEmpty { "?" }}" })
    }

    @Test
    fun reportsSentInPiecesAddUpToTheSameStatus() {
        for (sample in allSamples()) {
            // one report per field, as a printer that only sends changes could do it
            var state = JsonObject(emptyMap())
            for ((key, value) in sample.print) state = mergeReport(state, JsonObject(mapOf(key to value)))
            assertEquals(sample.name, sample.print, state)
            assertEquals(sample.name, sample.status, StatusParser.parse(state, sample.version))

            // the AMS in pieces: first the unit list, then the fields around it, then every unit alone
            val ams = sample.print.obj("ams")
            if (ams != null) {
                var pieces = JsonObject(sample.print.filterKeys { it != "ams" })
                pieces = mergeReport(pieces, buildJsonObject { put("ams", JsonObject(ams.filterKeys { it == "ams" })) })
                pieces = mergeReport(pieces, buildJsonObject { put("ams", JsonObject(ams.filterKeys { it != "ams" })) })
                assertEquals(sample.name, sample.status, StatusParser.parse(pieces, sample.version))
            }

            // a report with two changes on top of a complete one changes nothing else
            val changed = mergeReport(
                sample.print,
                buildJsonObject {
                    put("mc_percent", 77)
                    put("wifi_signal", "-1dBm")
                },
            )
            assertEquals(sample.name, sample.status.copy(percent = 77, wifiSignal = "-1dBm"), StatusParser.parse(changed, sample.version))

            // and a complete report on top of an older state of another kind replaces what it names
            val again = mergeReport(changed, sample.print)
            assertEquals(sample.name, sample.status, StatusParser.parse(again, sample.version))
        }
    }

    @Test
    fun aJobCanBeStartedOnEveryPrinterOfTheSamples() {
        for (sample in allSamples()) {
            val status = sample.status
            val slots = status.amsUnits.flatMap { it.trays }.filter { it.loaded }.take(3).map { FilamentSource(it.amsId, it.slotId) }
            val sources = slots + FilamentSource(EXTERNAL_SPOOL_RIGHT, 0)
            val print = start(status, *sources.toTypedArray())
            assertEquals(sample.name, "project_file", print.str("command"))
            assertEquals(sample.name, "Metadata/plate_1.gcode", print.str("param"))
            assertEquals(sample.name, "ftp://probe.gcode.3mf", print.str("url"))
            assertEquals(sample.name, slots.isNotEmpty(), print.bool("use_ams"))
            assertEquals(sample.name, sources.size, flatMapping(print).size)
            assertEquals(sample.name, sources.map { Pair(it.amsId, it.slotId) }, detailedMapping(print))
            // the external spool is not in the flat list, every AMS slot has a number of its own
            assertEquals(sample.name, -1, flatMapping(print).last())
            val numbers = flatMapping(print).dropLast(1)
            assertTrue("${sample.name}: $numbers", numbers.all { it >= 0 } && numbers.distinct().size == numbers.size)
            // the number is the place of the slot in the printer's own bit field of the slots
            // (not for the AMS HT, which a job names by its unit number)
            val existBits = sample.print.obj("ams")?.str("tray_exist_bits")
            for ((source, number) in slots.zip(numbers)) {
                if (status.capabilities.amsKinds.getValue(source.amsId) == AmsUnit.KIND_AMS_HT) {
                    assertEquals(sample.name, source.amsId, number)
                } else {
                    assertTrue("${sample.name}: slot ${source.amsId}/${source.slotId} as $number in $existBits", hexBit(existBits, number))
                }
            }
            // only printers with two nozzles or a hotend rack are asked to calibrate the nozzle offset
            val offset = print.int("nozzle_offset_cali")
            assertEquals(sample.name, if (status.nozzles.size >= 2 || status.capabilities.nozzleRack) 2 else 0, offset)
        }
    }

    // ---------------------------------------------------------------- one test per printer

    @Test
    fun a1WithAmsLite() {
        val status = sample("A1").status
        // this firmware names the model only by its code
        assertEquals("", status.productName)
        assertEquals("N2S", status.model.code)
        assertEquals("Bambu Lab A1", status.model.name)
        assertEquals(PrinterSeries.A1, status.model.series)
        assertEquals("01.05.00.00", status.firmware)
        assertEquals(StatusFormat.FLAT, status.statusFormat)
        assertEquals("IDLE", status.gcodeState)
        assertTrue(status.isReadyForJob)
        assertEquals(0, status.preparePercent)

        val nozzle = status.nozzles.single()
        assertEquals(NOZZLE_RIGHT, nozzle.id)
        assertEquals(27, nozzle.temperature)
        assertEquals(0, nozzle.targetTemperature)
        assertEquals(0.4, nozzle.diameter!!, 0.0)
        assertEquals("stainless_steel", nozzle.typeCode)
        assertNull(status.activeNozzleId)
        assertEquals(29, status.bedTemperature)
        assertEquals(0, status.bedTargetTemperature)
        // an open printer: the 5 °C in the report are not a measurement
        assertNull(status.chamberTemperature)
        assertEquals(StorageState.NORMAL, status.storage)
        // "flag3" of this firmware: commands have to be signed as long as Developer Mode is off
        assertEquals(false, status.acceptsLanCommands)

        val ams = status.amsUnits.single()
        assertEquals(0, ams.id)
        assertEquals(AmsUnit.KIND_AMS_LITE, ams.kind)
        assertEquals("AMS lite", ams.name)
        assertEquals(5, ams.humidityLevel)
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(ams))
        assertTray(status.tray(0, 0), "PLA", "P8d19ba6", "#76D9F4", 100)
        assertTray(status.tray(0, 1), "PLA", "P3a4d8cf", "#FFF144", 100)
        assertTray(status.tray(0, 2), "PLA", "P8d19ba6", "#FF80FF", 100)
        assertTray(status.tray(0, 3), "PLA", "P3a4d8cf", "#0ACC38", 100)
        assertNull(status.activeTray)
        // the one external spool: reported as 254, to be named 255 in a job
        val spool = status.externalSpools.single()
        assertEquals(EXTERNAL_SPOOL_RIGHT, spool.amsId)
        assertTray(spool, "PLA", "GFA00", "#FFFFFF", 0)
        assertTrue(status.rackSpools.isEmpty())
        assertEquals(status.amsUnits[0].trays + spool, status.traysForNozzle(NOZZLE_RIGHT))

        assertEquals(0, status.partFanPercent)
        assertNull(status.auxFanPercent)
        assertNull(status.chamberFanPercent)
        assertEquals(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM, rtspUrl = "", liveViewDisabled = false, resolution = "1080p"), status.camera)
        assertNull(status.camera.streamPath)
        assertEquals(false, status.chamberLight)
        assertEquals(2, status.speedLevel)
        assertEquals("", status.gcodeFile)
        assertNull(status.plateIndex)
        assertNull(status.plateCount)
        assertEquals("-48dBm", status.wifiSignal)
        assertEquals("idle", status.printType)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.SD_CARD, can.storage)
        assertEquals(CameraKind.JPEG_STREAM, can.camera)
        assertEquals(1, can.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)
        assertEquals(mapOf(0 to AmsUnit.KIND_AMS_LITE), can.amsKinds)

        // a job: slots 0..3, the external spool as 255, "automatic" becomes "on"
        val print = start(status, FilamentSource(0, 2), FilamentSource(EXTERNAL_SPOOL_LEFT, 0))
        assertEquals(listOf(2, -1), flatMapping(print))
        assertEquals(listOf(Pair(0, 2), Pair(255, 0)), detailedMapping(print))
        assertEquals(listOf(1, 1, 0), calibration(print))
        assertEquals(true, print.bool("bed_leveling"))
        assertEquals(true, print.bool("flow_cali"))
        assertEquals(true, print.bool("use_ams"))
    }

    @Test
    fun a2lWithItsAmsLite() {
        val status = sample("A2L").status
        assertEquals("Bambu Lab A2L", status.productName)
        assertEquals("N9", status.model.code)
        assertEquals(PrinterSeries.A2, status.model.series)
        assertEquals("01.01.00.00", status.firmware)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("IDLE", status.gcodeState)

        val nozzle = status.nozzles.single()
        assertEquals(22, nozzle.temperature)
        assertEquals(0, nozzle.targetTemperature)
        assertEquals("HA00", nozzle.typeCode)
        assertEquals("Standard", nozzle.flowType)
        assertEquals(0.4, nozzle.diameter!!, 0.0)
        assertNull(nozzle.loadedAmsId)
        assertEquals(NOZZLE_RIGHT, status.activeNozzleId)
        assertEquals(22, status.bedTemperature)
        assertEquals(0, status.bedTargetTemperature)
        assertNull(status.chamberTemperature)
        assertEquals(StorageState.NORMAL, status.storage)
        assertEquals(false, status.acceptsLanCommands)

        // the AMS lite of this printer has the unit number 16 and slots that count from bit 24
        val ams = status.amsUnits.single()
        assertEquals(16, ams.id)
        assertEquals(AmsUnit.KIND_AMS_LITE_A2, ams.kind)
        assertEquals("AMS lite", ams.name)
        assertEquals(NOZZLE_RIGHT, ams.nozzleId)
        assertEquals(4, ams.trays.size)
        assertEquals(listOf(1), loadedSlots(ams))
        assertTray(status.tray(16, 1), "PETG", "GFG01", "#0ACC38", -1)
        assertNull(status.activeTray)
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT), status.externalSpools.map { it.amsId })
        assertFalse(status.externalSpools[0].loaded)
        assertTrue(status.rackSpools.isEmpty())

        assertEquals(0, status.partFanPercent)
        assertNull(status.auxFanPercent)
        assertNull(status.chamberFanPercent)
        // no RTSP address in the report: pictures on port 6000 like the A1
        assertEquals(CameraKind.JPEG_STREAM, status.camera.kind)
        assertEquals("", status.camera.rtspUrl)
        assertEquals("1080p", status.camera.resolution)
        assertEquals(false, status.chamberLight)
        // "plate_id" is not the number of the plate that prints
        assertNull(status.plateIndex)
        assertEquals("-52dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.SD_CARD, can.storage)
        assertEquals(2, can.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(16, 1), FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))
        assertEquals(listOf(25, -1), flatMapping(print))
        assertEquals(listOf(Pair(16, 1), Pair(255, 0)), detailedMapping(print))
        assertEquals(listOf(2, 2, 0), calibration(print))
    }

    @Test
    fun h2cWithItsHotendRack() {
        val status = sample("H2C").status
        assertEquals("Bambu Lab H2C", status.productName)
        assertEquals("O1C2", status.model.code)
        assertEquals(PrinterSeries.H2, status.model.series)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("FAILED", status.gcodeState)
        assertTrue(status.isReadyForJob)
        assertEquals(332, status.totalLayers)
        assertEquals(-1, status.stage)
        assertEquals("► HEAVY - 55mm With Logo 100% infill", status.jobName)
        assertEquals("576835111", status.jobId)
        assertEquals("/data/Metadata/plate_1.gcode", status.gcodeFile)
        assertEquals(1, status.plateIndex)
        assertEquals(1, status.plateCount)

        // two extruders; the hotends waiting in the rack are not nozzles of the status
        assertEquals(listOf(NOZZLE_RIGHT, NOZZLE_LEFT), status.nozzles.map { it.id })
        assertEquals(listOf(44, 40), status.nozzles.map { it.temperature })
        assertEquals(listOf(0, 0), status.nozzles.map { it.targetTemperature })
        assertEquals(listOf("HS01", "HS01"), status.nozzles.map { it.typeCode })
        assertEquals(listOf(0.4, 0.4), status.nozzles.map { it.diameter })
        assertTrue(status.nozzles.all { it.loadedAmsId == null })
        assertEquals(NOZZLE_RIGHT, status.activeNozzleId)
        assertNull(status.activeTray)
        assertEquals(53, status.bedTemperature)
        assertEquals(0, status.bedTargetTemperature)
        assertEquals(35, status.chamberTemperature)
        assertEquals(StorageState.NONE, status.storage)
        assertEquals(false, status.acceptsLanCommands)

        val ams = status.amsUnits.single()
        assertEquals(0, ams.id)
        assertEquals(AmsUnit.KIND_AMS_2_PRO, ams.kind)
        assertEquals(NOZZLE_RIGHT, ams.nozzleId)
        assertEquals(1, ams.humidityLevel)
        assertEquals(emptyList<Int>(), loadedSlots(ams))
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        assertTrue(status.externalSpools.none { it.loaded })
        assertTrue(status.rackSpools.isEmpty())

        assertEquals(listOf(0, 0, 0), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        // watching in the local network is switched off on this printer
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertTrue(status.camera.liveViewDisabled)
        assertEquals("disable", status.camera.rtspUrl)
        assertNull(status.camera.streamPath)
        assertEquals(false, status.chamberLight)
        assertEquals("-46dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(2, can.nozzleCount)
        assertTrue(can.isDualNozzle)
        assertTrue(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertEquals(2, can.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.flowCalibration)
        assertTrue(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(EXTERNAL_SPOOL_LEFT, 0), FilamentSource(0, 3))
        assertEquals(listOf(-1, 3), flatMapping(print))
        assertEquals(listOf(Pair(254, 0), Pair(0, 3)), detailedMapping(print))
        assertEquals(listOf(2, 2, 2), calibration(print))
    }

    @Test
    fun h2dWhilePrinting() {
        val status = sample("H2D").status
        assertEquals("Bambu Lab H2D", status.productName)
        assertEquals("O1D", status.model.code)
        assertEquals("01.01.01.00", status.firmware)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("RUNNING", status.gcodeState)
        assertTrue(status.isPrinting)
        assertEquals(6, status.percent)
        assertEquals(549, status.remainingMinutes)
        assertEquals(1, status.layer)
        assertEquals(200, status.totalLayers)
        assertEquals("T-pose - slim H2D dual AMS riser", status.jobName)
        assertEquals("", status.jobId)
        assertEquals("local", status.printType)
        assertEquals("/data/Metadata/plate_1.gcode", status.gcodeFile)
        assertEquals(1, status.plateIndex)
        assertEquals(1, status.plateCount)

        val right = status.nozzle(NOZZLE_RIGHT)!!
        val left = status.nozzle(NOZZLE_LEFT)!!
        assertEquals(245, right.temperature)
        assertEquals(245, right.targetTemperature)
        assertEquals(47, left.temperature)
        assertEquals(0, left.targetTemperature)
        assertEquals(listOf("HS01", "HS01"), status.nozzles.map { it.typeCode })
        assertEquals(listOf("Standard", "Standard"), status.nozzles.map { it.flowType })
        assertEquals(listOf(0.4, 0.4), status.nozzles.map { it.diameter })
        assertEquals(NOZZLE_RIGHT, status.activeNozzleId)
        assertEquals(70, status.bedTemperature)
        assertEquals(70, status.bedTargetTemperature)
        assertEquals(35, status.chamberTemperature)
        assertEquals(StorageState.NORMAL, status.storage)
        assertEquals(false, status.acceptsLanCommands)

        // one AMS 2 Pro per nozzle
        assertEquals(listOf(0, 1), status.amsUnits.map { it.id })
        assertEquals(listOf(AmsUnit.KIND_AMS_2_PRO, AmsUnit.KIND_AMS_2_PRO), status.amsUnits.map { it.kind })
        assertEquals(listOf(NOZZLE_LEFT, NOZZLE_RIGHT), status.amsUnits.map { it.nozzleId })
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(status.amsUnits[0]))
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(status.amsUnits[1]))
        assertTray(status.tray(0, 0), "PLA-S", "GFS02", "#FFFFFF", 1, "Support for PLA")
        assertTray(status.tray(0, 1), "PLA", "GFA00", "#FFFFFF", 31, "PLA Basic")
        assertTray(status.tray(0, 2), "PETG", "GFG02", "#FFFFFF", 100, "PETG HF")
        assertTray(status.tray(0, 3), "PLA", "GFA00", "#FFFFFF", 100, "PLA Basic")
        assertTray(status.tray(1, 0), "PLA", "GFA00", "#000000", 55, "PLA Basic")
        assertTray(status.tray(1, 1), "PLA", "GFA00", "#000000", 100, "PLA Basic")
        assertTray(status.tray(1, 2), "PETG-CF", "GFG50", "#000000", 100, "PETG-CF")
        assertTray(status.tray(1, 3), "PETG", "GFG02", "#ADB1B2", 51, "PETG HF")
        // the right nozzle prints with the last slot of its AMS
        assertEquals(1, status.activeAmsId)
        assertEquals(3, status.activeSlotId)
        assertEquals(status.tray(1, 3), status.activeTray)
        assertNull(left.loadedAmsId)
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        assertTrue(status.externalSpools.none { it.loaded })
        assertEquals(status.amsUnits[0].trays + status.externalSpools[1], status.traysForNozzle(NOZZLE_LEFT))
        assertEquals(status.amsUnits[1].trays + status.externalSpools[0], status.traysForNozzle(NOZZLE_RIGHT))

        assertEquals(listOf(0, 0, 30), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(true, status.chamberLight)
        // the address was blanked out in the sample; what remains is not an address
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertFalse(status.camera.liveViewDisabled)
        assertNull(status.camera.streamPath)
        assertEquals("-46dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(2, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertEquals(CameraKind.RTSPS, can.camera)
        assertEquals(2, can.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.flowCalibration)
        assertTrue(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(0, 1), FilamentSource(1, 3), FilamentSource(EXTERNAL_SPOOL_LEFT, 0))
        assertEquals(listOf(1, 7, -1), flatMapping(print))
        assertEquals(listOf(Pair(0, 1), Pair(1, 3), Pair(254, 0)), detailedMapping(print))
        assertEquals(listOf(2, 2, 2), calibration(print))
        assertEquals(false, print.bool("bed_leveling"))
        assertEquals(false, print.bool("flow_cali"))
    }

    @Test
    fun h2dPrintingFromAnExternalSpoolWithSixAmsUnits() {
        val status = sample("H2DEXTSPOOLACTIVE").status
        assertEquals("O1D", status.model.code)
        assertEquals("01.01.02.08", status.firmware)
        assertEquals("RUNNING", status.gcodeState)
        assertEquals(58, status.percent)
        assertEquals(1620, status.remainingMinutes)
        assertEquals(983, status.layer)
        assertEquals(1525, status.totalLayers)
        assertEquals("cloud", status.printType)
        assertEquals("726721040", status.jobId)
        assertEquals(StorageState.NONE, status.storage)
        assertEquals(false, status.acceptsLanCommands)

        assertEquals(listOf(230, 40), status.nozzles.map { it.temperature })
        assertEquals(listOf(230, 40), status.nozzles.map { it.targetTemperature })
        assertEquals(35, status.bedTemperature)
        assertEquals(35, status.bedTargetTemperature)
        assertEquals(27, status.chamberTemperature)

        // four AMS on the left nozzle, two AMS HT on the right one
        assertEquals(listOf(0, 1, 2, 3, 128, 129), status.amsUnits.map { it.id })
        assertEquals(
            listOf(AmsUnit.KIND_AMS_2_PRO, AmsUnit.KIND_AMS, AmsUnit.KIND_AMS, AmsUnit.KIND_AMS_2_PRO, AmsUnit.KIND_AMS_HT, AmsUnit.KIND_AMS_HT),
            status.amsUnits.map { it.kind },
        )
        assertEquals(listOf("AMS 2 Pro", "AMS", "AMS", "AMS 2 Pro", "AMS HT", "AMS HT"), status.amsUnits.map { it.name })
        assertEquals(listOf(NOZZLE_LEFT, NOZZLE_LEFT, NOZZLE_LEFT, NOZZLE_LEFT, NOZZLE_RIGHT, NOZZLE_RIGHT), status.amsUnits.map { it.nozzleId })
        assertEquals(listOf(4, 4, 4, 4, 1, 1), status.amsUnits.map { it.trays.size })
        assertEquals(listOf(0, 2, 3), loadedSlots(status.amsUnits[0]))
        assertEquals(listOf(1, 2, 3), loadedSlots(status.amsUnits[1]))
        assertEquals(listOf(0, 1, 3), loadedSlots(status.amsUnits[2]))
        assertEquals(listOf(0, 1, 3), loadedSlots(status.amsUnits[3]))
        assertTray(status.tray(1, 1), "PLA", "GFA00", "#FF6A13", 93, "PLA Basic")
        assertTray(status.tray(3, 0), "PETG", "GFG00", "#000000", 32, "PETG Basic")
        assertTray(status.tray(3, 3), "ASA", "P5d12650", "#000000", -1)
        assertTray(status.tray(128, 0), "PLA", "P6f52551", "#161616", -1)
        assertTray(status.tray(129, 0), "PETG", "Pf13038b", "#000000", -1)

        // both external spools are loaded and the right nozzle prints from its own
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        assertTray(status.externalSpools[0], "TPU", "GFU00", "#9B9EA0", 0)
        assertTray(status.externalSpools[1], "PLA", "GFA01", "#76D9F4", 0)
        assertEquals(NOZZLE_RIGHT, status.activeNozzleId)
        assertEquals(EXTERNAL_SPOOL_RIGHT, status.activeAmsId)
        assertEquals(status.externalSpools[0], status.activeTray)
        assertNull(status.nozzle(NOZZLE_LEFT)!!.loadedAmsId)
        // twelve slots and the spool on the left; two AMS HT and the spool on the right
        assertEquals(13, status.traysForNozzle(NOZZLE_LEFT).count { it.loaded })
        assertEquals(3, status.traysForNozzle(NOZZLE_RIGHT).count { it.loaded })

        assertEquals(listOf(100, 100, 30), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals("-58dBm", status.wifiSignal)

        // the AMS HT keeps its own number in the flat list
        val print = start(status, FilamentSource(3, 3), FilamentSource(129, 0), FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))
        assertEquals(listOf(15, 129, -1), flatMapping(print))
        assertEquals(listOf(Pair(3, 3), Pair(129, 0), Pair(255, 0)), detailedMapping(print))
    }

    @Test
    fun h2dProInDeveloperMode() {
        val status = sample("H2DPRO").status
        assertEquals("Bambu Lab H2D Pro", status.productName)
        assertEquals("O1E", status.model.code)
        assertEquals("01.01.00.00", status.firmware)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("IDLE", status.gcodeState)
        // the only sample of a printer that takes commands without a signature
        assertEquals(true, status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, status.storage)

        assertEquals(listOf(23, 23), status.nozzles.map { it.temperature })
        assertEquals(listOf("HS05", "HS05"), status.nozzles.map { it.typeCode })
        assertEquals(listOf("Standard", "Standard"), status.nozzles.map { it.flowType })
        assertEquals(NOZZLE_LEFT, status.activeNozzleId)
        assertNull(status.activeTray)
        assertEquals(24, status.bedTemperature)
        assertEquals(23, status.chamberTemperature)

        assertEquals(listOf(0, 128), status.amsUnits.map { it.id })
        assertEquals(listOf(AmsUnit.KIND_AMS_2_PRO, AmsUnit.KIND_AMS_HT), status.amsUnits.map { it.kind })
        assertEquals(listOf(NOZZLE_LEFT, NOZZLE_RIGHT), status.amsUnits.map { it.nozzleId })
        assertEquals(emptyList<Int>(), loadedSlots(status.amsUnits[0]))
        assertTray(status.tray(128, 0), "PLA", "GFA00", "#C12E1F", 87, "PLA Basic")
        assertTray(status.externalSpools.first { it.amsId == EXTERNAL_SPOOL_RIGHT }, "TPU", "GFU00", "#FFFFFF", 0)
        assertFalse(status.externalSpools.first { it.amsId == EXTERNAL_SPOOL_LEFT }.loaded)

        // the camera address as the printer reports it
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertEquals("rtsps://192.168.2.45:322/streaming/live/1", status.camera.rtspUrl)
        assertEquals("/streaming/live/1", status.camera.streamPath)
        assertFalse(status.camera.liveViewDisabled)
        assertEquals(true, status.chamberLight)
        assertEquals("", status.gcodeFile)
        assertNull(status.plateIndex)
        assertNull(status.plateCount)
        assertEquals("-90dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(2, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertTrue(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(128, 0), FilamentSource(EXTERNAL_SPOOL_RIGHT, 0), options = PrintOptions(Calibration.OFF, Calibration.ON, Calibration.OFF))
        assertEquals(listOf(128, -1), flatMapping(print))
        assertEquals(listOf(Pair(128, 0), Pair(255, 0)), detailedMapping(print))
        assertEquals(listOf(0, 1, 0), calibration(print))
    }

    @Test
    fun h2sWhilePrinting() {
        val status = sample("H2S").status
        assertEquals("Bambu Lab H2S", status.productName)
        assertEquals("O1S", status.model.code)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("RUNNING", status.gcodeState)
        assertEquals(42, status.percent)
        assertEquals(78, status.remainingMinutes)
        assertEquals(24, status.layer)
        assertEquals(75, status.totalLayers)
        assertEquals("Kabelfuehrung_v3", status.jobName)
        assertEquals("465293773", status.jobId)
        assertEquals("cloud", status.printType)
        assertEquals(false, status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, status.storage)

        val nozzle = status.nozzles.single()
        assertEquals(275, nozzle.temperature)
        assertEquals(275, nozzle.targetTemperature)
        assertEquals("HS01", nozzle.typeCode)
        assertEquals(105, status.bedTemperature)
        assertEquals(105, status.bedTargetTemperature)
        // a heated chamber: the report packs target and measurement into one number
        assertEquals(60, status.chamberTemperature)

        val ams = status.amsUnits.single()
        assertEquals(AmsUnit.KIND_AMS_2_PRO, ams.kind)
        assertEquals(listOf(0), loadedSlots(ams))
        assertTray(status.tray(0, 0), "ABS", "P8874e68", "#FFFFFF", -1)
        assertEquals(status.tray(0, 0), status.activeTray)
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT), status.externalSpools.map { it.amsId })

        assertEquals(listOf(10, 0, 0), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertEquals("rtsps://192.168.178.140:322/streaming/live/1", status.camera.rtspUrl)
        assertEquals("/streaming/live/1", status.camera.streamPath)
        assertEquals(true, status.chamberLight)
        assertEquals(1, status.plateIndex)
        assertEquals("-44dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(0, 0), FilamentSource(EXTERNAL_SPOOL_LEFT, 0))
        assertEquals(listOf(0, -1), flatMapping(print))
        assertEquals(listOf(Pair(0, 0), Pair(255, 0)), detailedMapping(print))
        assertEquals(listOf(2, 2, 0), calibration(print))
    }

    @Test
    fun hotendsOfTheRackPrintersAsTheNozzleMappingRequestDescribesThem() {
        // H2C: two hotends on the extruders and five in the rack; the one on the right extruder
        // is named by its place in the rack, 20
        val h2c = sample("H2C")
        assertEquals(listOf(0, 1, 16, 17, 18, 19, 21), NozzleMapping.reportedNozzles(h2c.print).map { it.pos })
        assertEquals(20, NozzleMapping.replaceTarget(h2c.print))
        assertTrue(h2c.status.capabilities.needsNozzleMapping)
        assertEquals(NozzleMappingVersion.V0, NozzleMapping.versionFor(h2c.status.capabilities, TestData.h2cPlate))
        // the report written for the tests (h2c_status.json) describes the same hotends, except
        // that it makes hotend 19 a High Flow one
        val request = NozzleMapping.requestV0(
            "1", TestData.h2cPlate, NozzleMapping.mappedFilaments(h2c.print, TestData.h2cSources), Calibration.AUTO, 0,
            NozzleMapping.reportedNozzles(h2c.print), NozzleMapping.replaceTarget(h2c.print),
        )!!
        val written = TestData.parse(TestData.h2cRequestV0("1")).obj("print")!!.arr("nozzle_info").toString()
        assertEquals(1, Regex("High Flow").findAll(written).count())
        assertEquals(written.replace("High Flow", "Standard"), request.obj("print")!!.arr("nozzle_info").toString())
        // the AMS of the recording is empty: the filaments go without id and colour
        assertEquals(
            listOf(MappedFilament(0, 0, 0, "", ""), MappedFilament(1, 0, 1, "", "")),
            NozzleMapping.mappedFilaments(h2c.print, TestData.h2cSources),
        )

        // H3C: nine hotends in the rack, one of them for TPU, none reported on the extruder
        val h3c = sample("H3C")
        val nozzles = NozzleMapping.reportedNozzles(h3c.print)
        assertEquals((16..24).toList(), nozzles.map { it.pos })
        assertTrue(nozzles.all { it.normal && it.diameter == 0.4f && it.wear == 0f })
        assertEquals(List(7) { "Standard" } + "TPU285" + "Standard", nozzles.map { it.flow })
        assertEquals(listOf("GFA00", "GFA00") + List(7) { "" }, nozzles.map { it.filamentId })
        assertEquals(255, NozzleMapping.replaceTarget(h3c.print))
        assertTrue(h3c.status.capabilities.needsNozzleMapping)
        // its slicer profile puts every nozzle on the one extruder 0, so Bambu Studio only asks
        // for plates with a dynamic nozzle map
        val nozzle0 = LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 0, groupId = 0)
        val nozzle1 = LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 0, groupId = 1)
        val plate = NozzleSliceContext(listOf(nozzle0, nozzle1), mapOf(0 to listOf(nozzle0), 1 to listOf(nozzle1)), listOf(0, 1), false)
        assertNull(NozzleMapping.versionFor(h3c.status.capabilities, plate))
        assertEquals(NozzleMappingVersion.V1, NozzleMapping.versionFor(h3c.status.capabilities, plate.copy(supportDynamicNozzleMap = true)))
    }

    @Test
    fun h3cWithNineHotends() {
        val status = sample("H3C").status
        assertEquals("Bambu Lab H3C", status.productName)
        assertEquals("N10", status.model.code)
        assertEquals(PrinterSeries.H3, status.model.series)
        assertEquals("01.01.03.00", status.firmware)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("FINISH", status.gcodeState)
        assertEquals(100, status.percent)
        assertEquals(133, status.layer)
        assertEquals(133, status.totalLayers)
        assertEquals(2, status.plateIndex)
        assertEquals(2, status.plateCount)
        assertEquals(false, status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, status.storage)

        // one extruder; which of the nine hotends it holds is not part of the status
        val nozzle = status.nozzles.single()
        assertEquals(17, nozzle.temperature)
        assertEquals(0, nozzle.targetTemperature)
        assertEquals(19, status.bedTemperature)
        assertEquals(16, status.chamberTemperature)

        // the built-in AMS: unit 32 with nine slots that count from bit 28
        val ams = status.amsUnits.single()
        assertEquals(32, ams.id)
        assertEquals(AmsUnit.KIND_AMS_3H, ams.kind)
        assertEquals("AMS 3H", ams.name)
        assertEquals(9, ams.trays.size)
        assertEquals(listOf(0, 1), loadedSlots(ams))
        assertTray(status.tray(32, 0), "PLA", "GFA00", "#000000", 34, "PLA Basic")
        assertTray(status.tray(32, 1), "PLA", "GFA00", "#FFFFFF", 66, "PLA Basic")
        assertEquals(32, status.activeAmsId)
        assertEquals(0, status.activeSlotId)
        assertEquals(status.tray(32, 0), status.activeTray)

        // nine inlets for spools outside the AMS: the two usual ones and seven more
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        assertEquals(listOf(253, 252, 251, 250, 249, 248, 247), status.rackSpools.map { it.amsId })
        assertTrue((status.externalSpools + status.rackSpools).none { it.loaded })
        assertNotNull(status.tray(250, 0))

        assertEquals(listOf(0, 0, 0), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertEquals(false, status.chamberLight)
        assertEquals("-64dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.isDualNozzle)
        assertTrue(can.nozzleRack)
        // the printer lists its storage devices
        assertEquals(StorageKind.USB, can.storage)
        assertEquals(2, can.amsMappingVersion)
        assertTrue(can.nozzleOffsetCalibration)
        assertEquals(mapOf(32 to AmsUnit.KIND_AMS_3H), can.amsKinds)

        // the extra inlets keep their numbers, also 254
        val print = start(status, FilamentSource(32, 0), FilamentSource(32, 1), FilamentSource(250, 0), FilamentSource(EXTERNAL_SPOOL_LEFT, 0))
        assertEquals(listOf(28, 29, 250, -1), flatMapping(print))
        assertEquals(listOf(Pair(32, 0), Pair(32, 1), Pair(250, 0), Pair(254, 0)), detailedMapping(print))
        assertEquals(listOf(2, 2, 2), calibration(print))
        assertEquals(true, print.bool("use_ams"))
    }

    @Test
    fun printerThatDoesNotNameItsModel() {
        val sample = sample("MISC")
        val status = sample.status
        assertEquals("", status.productName)
        assertFalse(status.model.known)
        assertEquals(PrinterSeries.UNKNOWN, status.model.series)
        assertEquals("99.00.00.00", status.firmware)
        // there is a "device" object, but without extruders: the single fields count
        assertEquals(StatusFormat.FLAT, status.statusFormat)
        assertEquals("RUNNING", status.gcodeState)
        assertEquals(22, status.percent)
        assertEquals(163, status.remainingMinutes)
        assertEquals(2, status.layer)
        assertEquals(37, status.totalLayers)
        assertEquals("CyberBrick Gridfinity Organizer Box", status.jobName)
        assertEquals("724977924", status.jobId)
        // no plate number in the report: taken from the name of the G-code
        assertEquals("/data/Metadata/plate_2.gcode", status.gcodeFile)
        assertEquals(2, status.plateIndex)
        assertNull(status.plateCount)

        val nozzle = status.nozzles.single()
        assertEquals(219, nozzle.temperature)
        assertEquals(220, nozzle.targetTemperature)
        assertEquals("hardened_steel", nozzle.typeCode)
        assertEquals("", nozzle.flowType)
        assertEquals(0.4, nozzle.diameter!!, 0.0)
        assertNull(status.activeNozzleId)
        assertEquals(60, status.bedTemperature)
        assertEquals(60, status.bedTargetTemperature)
        assertEquals(36, status.chamberTemperature)
        assertEquals(StorageState.NORMAL, status.storage)
        // nothing in the report tells whether commands have to be signed
        assertNull(status.acceptsLanCommands)
        assertEquals(listOf("0C00-0300-0003-0007"), status.hms.map { it.text })

        // an AMS HT of older firmware: no description of the unit, recognised by its number
        val ams = status.amsUnits.single()
        assertEquals(128, ams.id)
        assertEquals(AmsUnit.KIND_AMS_HT, ams.kind)
        assertEquals(3, ams.humidityLevel)
        assertTray(status.tray(128, 0), "PLA", "GFA01", "#F7D959", 65, "PLA Matte")
        // "tray_now" names the unit
        assertEquals(128, status.activeAmsId)
        assertEquals(status.tray(128, 0), status.activeTray)
        assertTray(status.externalSpools.single(), "PLA", "GFL99", "#FFFFFF", 0)
        assertEquals(EXTERNAL_SPOOL_RIGHT, status.externalSpools[0].amsId)

        // one byte per fan
        assertEquals(listOf(100, 70, 18), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(true, status.chamberLight)
        // it reports an RTSP address (blanked out in the sample), so it has that kind of camera
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertEquals("-46dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.UNKNOWN, can.storage)
        assertEquals(CameraKind.RTSPS, can.camera)
        // an older report: no automatic calibration steps
        assertEquals(CalibrationChoice.ON_OFF, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(128, 0))
        assertEquals(listOf(128), flatMapping(print))
        assertEquals(listOf(1, 1, 0), calibration(print))

        // the model code of the discovery helps where the printer says nothing
        val known = StatusParser.parse(sample.print, sample.version, "BL-P001")
        assertEquals("Bambu Lab X1 Carbon", known.model.name)
        assertEquals(StorageKind.SD_CARD, known.capabilities.storage)
    }

    @Test
    fun p1pWithoutAms() {
        val status = sample("P1PNOAMS").status
        assertEquals("Bambu Lab P1P", status.productName)
        assertEquals("C11", status.model.code)
        assertEquals(PrinterSeries.P1, status.model.series)
        assertEquals("01.08.02.00", status.firmware)
        assertEquals(StatusFormat.FLAT, status.statusFormat)
        assertEquals("FINISH", status.gcodeState)
        assertEquals(100, status.percent)
        assertEquals(124, status.layer)
        assertEquals(124, status.totalLayers)
        assertEquals(255, status.stage)
        assertEquals("sensor_altanlås_v2_v3", status.jobName)
        assertEquals("715417867", status.jobId)
        assertEquals("", status.gcodeFile)
        assertNull(status.plateIndex)

        val nozzle = status.nozzles.single()
        assertEquals(25, nozzle.temperature)
        assertEquals(0, nozzle.targetTemperature)
        assertEquals(23, status.bedTemperature)
        // no chamber sensor
        assertNull(status.chamberTemperature)
        assertEquals(StorageState.NORMAL, status.storage)
        assertEquals(false, status.acceptsLanCommands)

        assertTrue(status.amsUnits.isEmpty())
        // the external spool is in use: "tray_now" 254
        val spool = status.externalSpools.single()
        assertEquals(EXTERNAL_SPOOL_RIGHT, spool.amsId)
        assertTray(spool, "PETG", "GFSNL08", "#BCBCBC", 0)
        assertEquals(EXTERNAL_SPOOL_RIGHT, status.activeAmsId)
        assertEquals(spool, status.activeTray)
        assertEquals(listOf(spool), status.traysForNozzle(NOZZLE_RIGHT))

        assertEquals(listOf(0, 0, 0), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(CameraInfo(present = true, kind = CameraKind.JPEG_STREAM, rtspUrl = "", liveViewDisabled = false, resolution = ""), status.camera)
        assertEquals(true, status.chamberLight)
        assertEquals("-42dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertEquals(StorageKind.SD_CARD, can.storage)
        assertEquals(CameraKind.JPEG_STREAM, can.camera)
        assertEquals(1, can.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF, can.bedLeveling)
        assertEquals(CalibrationChoice.NONE, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)
        assertTrue(can.amsKinds.isEmpty())

        // a job from the external spool: no AMS, no flow calibration on this series
        val print = start(status, FilamentSource(spool.amsId, spool.slotId))
        assertEquals(listOf(-1), flatMapping(print))
        assertEquals(listOf(Pair(255, 0)), detailedMapping(print))
        assertEquals(false, print.bool("use_ams"))
        assertEquals(listOf(1, 0, 0), calibration(print))
        assertEquals(true, print.bool("bed_leveling"))
        assertEquals(false, print.bool("flow_cali"))
    }

    @Test
    fun p2sWhilePrinting() {
        val status = sample("P2S").status
        assertEquals("Bambu Lab P2S", status.productName)
        assertEquals("N7", status.model.code)
        assertEquals(PrinterSeries.P2, status.model.series)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("RUNNING", status.gcodeState)
        assertEquals(64, status.percent)
        assertEquals(62, status.remainingMinutes)
        assertEquals(170, status.layer)
        assertEquals(305, status.totalLayers)
        assertEquals("Rear Dry Pod AMS 2 PRO ", status.jobName)
        assertEquals("local", status.printType)
        assertEquals(false, status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, status.storage)

        val nozzle = status.nozzles.single()
        assertEquals(254, nozzle.temperature)
        assertEquals(255, nozzle.targetTemperature)
        assertEquals("HS01", nozzle.typeCode)
        assertEquals(70, status.bedTemperature)
        assertEquals(70, status.bedTargetTemperature)
        assertEquals(47, status.chamberTemperature)

        val ams = status.amsUnits.single()
        assertEquals(AmsUnit.KIND_AMS_2_PRO, ams.kind)
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(ams))
        assertTray(status.tray(0, 0), "PLA", "GFA01", "#FFFFFF", 41, "PLA Matte")
        assertTray(status.tray(0, 1), "PLA", "GFA01", "#000000", 39, "PLA Matte")
        assertTray(status.tray(0, 2), "PLA", "GFL99", "#000000", -1)
        assertTray(status.tray(0, 3), "PETG", "GFG99", "#FFFFFF", -1)
        assertEquals(3, status.activeSlotId)
        assertEquals(status.tray(0, 3), status.activeTray)
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT), status.externalSpools.map { it.amsId })

        // this printer reports two air duct parts: part cooling and auxiliary fan
        assertEquals(90, status.partFanPercent)
        assertEquals(0, status.auxFanPercent)
        assertNull(status.chamberFanPercent)
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertTrue(status.camera.liveViewDisabled)
        assertEquals(true, status.chamberLight)
        assertEquals(1, status.plateIndex)
        assertEquals("-68dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(0, 3))
        assertEquals(listOf(3), flatMapping(print))
        assertEquals(listOf(2, 2, 0), calibration(print))
    }

    // The P3C file is an edited copy of the H3C recording (see the class comment): the unit
    // number 36, the USB storage and the form of the report are what that copy says, not what a
    // P3C was seen to report. The slot numbers from 37 are Bambu Studio's (DevMapping.cpp).
    @Test
    fun p3cWithSevenHotends() {
        val status = sample("P3C").status
        assertEquals("Bambu Lab P3C", status.productName)
        assertEquals("N11", status.model.code)
        assertEquals(PrinterSeries.P3, status.model.series)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("FINISH", status.gcodeState)
        assertEquals(false, status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, status.storage)
        assertEquals(1, status.nozzles.size)
        assertEquals(17, status.nozzles[0].temperature)
        assertEquals(19, status.bedTemperature)
        assertEquals(16, status.chamberTemperature)
        assertEquals(2, status.plateIndex)

        // the built-in AMS: unit 36 with seven slots that count from bit 37
        val ams = status.amsUnits.single()
        assertEquals(36, ams.id)
        assertEquals(AmsUnit.KIND_AMS_3P, ams.kind)
        assertEquals("AMS 3P", ams.name)
        assertEquals(7, ams.trays.size)
        assertEquals(listOf(0, 1), loadedSlots(ams))
        assertTray(status.tray(36, 0), "PLA", "GFA00", "#000000", 34, "PLA Basic")
        assertTray(status.tray(36, 1), "PLA", "GFA00", "#FFFFFF", 66, "PLA Basic")

        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        assertEquals(listOf(253, 252, 251, 250, 249), status.rackSpools.map { it.amsId })
        assertEquals(listOf(0, 0, 0), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertEquals(false, status.chamberLight)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertTrue(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertTrue(can.nozzleOffsetCalibration)
        assertEquals(mapOf(36 to AmsUnit.KIND_AMS_3P), can.amsKinds)

        val print = start(status, FilamentSource(36, 0), FilamentSource(36, 1), FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))
        assertEquals(listOf(37, 38, -1), flatMapping(print))
        assertEquals(listOf(Pair(36, 0), Pair(36, 1), Pair(255, 0)), detailedMapping(print))
        assertEquals(listOf(2, 2, 2), calibration(print))
    }

    @Test
    fun x1CarbonWithFourAmsUnits() {
        val status = sample("X1CMULTIAMS").status
        assertEquals("Bambu Lab X1-Carbon", status.productName)
        assertEquals("BL-P001", status.model.code)
        assertEquals(PrinterSeries.X1, status.model.series)
        assertEquals("01.09.00.01", status.firmware)
        // newer firmware of the first generation reports like the newer printers
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("FINISH", status.gcodeState)
        assertEquals(100, status.percent)
        assertEquals(480, status.layer)
        assertEquals(480, status.totalLayers)
        assertEquals("Garden Hose Healer: Male fitting", status.jobName)
        assertEquals("702384465", status.jobId)
        assertEquals(1, status.plateIndex)
        assertEquals(false, status.acceptsLanCommands)
        assertEquals(StorageState.NORMAL, status.storage)

        val nozzle = status.nozzles.single()
        assertEquals(26, nozzle.temperature)
        assertEquals(0, nozzle.targetTemperature)
        assertEquals("HX01", nozzle.typeCode)
        assertEquals("Standard", nozzle.flowType)
        assertEquals(0.4, nozzle.diameter!!, 0.0)
        assertNull(status.activeTray)
        assertEquals(23, status.bedTemperature)
        assertEquals(25, status.chamberTemperature)

        // two AMS, an AMS 2 Pro and an AMS HT on one nozzle
        assertEquals(listOf(0, 1, 2, 128), status.amsUnits.map { it.id })
        assertEquals(listOf(AmsUnit.KIND_AMS, AmsUnit.KIND_AMS, AmsUnit.KIND_AMS_2_PRO, AmsUnit.KIND_AMS_HT), status.amsUnits.map { it.kind })
        assertTrue(status.amsUnits.all { it.nozzleId == NOZZLE_RIGHT })
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(status.amsUnits[0]))
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(status.amsUnits[1]))
        assertEquals(listOf(1, 2, 3), loadedSlots(status.amsUnits[2]))
        assertEquals(listOf(0), loadedSlots(status.amsUnits[3]))
        assertTray(status.tray(0, 0), "PLA", "GFA01", "#000000", 93, "PLA Matte")
        assertTray(status.tray(0, 3), "PLA", "GFA01", "#AE835B", 83, "PLA Matte")
        assertTray(status.tray(1, 0), "ABS", "GFB00", "#D32941", 21, "ABS")
        assertTray(status.tray(2, 2), "ABS", "GFB00", "#789D4A", 62, "ABS")
        assertTray(status.tray(128, 0), "PA-CF", "GFN04", "#000000", 100, "PAHT-CF")
        assertEquals(14, status.traysForNozzle(NOZZLE_RIGHT).size)
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT), status.externalSpools.map { it.amsId })
        assertFalse(status.externalSpools[0].loaded)

        assertEquals(listOf(0, 0, 0), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertEquals(true, status.chamberLight)
        assertEquals("-66dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(1, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.SD_CARD, can.storage)
        assertEquals(CameraKind.RTSPS, can.camera)
        // the report tells that this firmware knows the detailed slot list
        assertEquals(2, can.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF, can.flowCalibration)
        assertFalse(can.nozzleOffsetCalibration)

        val print = start(status, FilamentSource(2, 1), FilamentSource(128, 0), FilamentSource(1, 3), options = PrintOptions(timelapse = true))
        assertEquals(listOf(9, 128, 7), flatMapping(print))
        assertEquals(listOf(Pair(2, 1), Pair(128, 0), Pair(1, 3)), detailedMapping(print))
        assertEquals(listOf(1, 1, 0), calibration(print))
        assertEquals(true, print.bool("timelapse"))
    }

    @Test
    fun x2dPrintingPlateThreeOfFour() {
        val status = sample("X2D").status
        assertEquals("Bambu Lab X2D", status.productName)
        assertEquals("N6", status.model.code)
        assertEquals(PrinterSeries.X2, status.model.series)
        assertEquals(StatusFormat.DEVICE_TREE, status.statusFormat)
        assertEquals("RUNNING", status.gcodeState)
        assertEquals(98, status.percent)
        assertEquals(2, status.remainingMinutes)
        assertEquals(129, status.layer)
        assertEquals(140, status.totalLayers)
        assertEquals("Build Plate Cleaner Trays - A1 Mini", status.jobName)
        assertEquals("904240393", status.jobId)
        assertEquals("/data/Metadata/plate_3.gcode", status.gcodeFile)
        assertEquals(3, status.plateIndex)
        assertEquals(4, status.plateCount)
        assertEquals(false, status.acceptsLanCommands)
        assertEquals(StorageState.NONE, status.storage)
        assertEquals(listOf("0500-0600-0002-0070"), status.hms.map { it.text })

        // the left nozzle prints
        assertEquals(NOZZLE_LEFT, status.activeNozzleId)
        val right = status.nozzle(NOZZLE_RIGHT)!!
        val left = status.nozzle(NOZZLE_LEFT)!!
        assertEquals(50, right.temperature)
        assertEquals(0, right.targetTemperature)
        assertNull(right.loadedAmsId)
        assertEquals(250, left.temperature)
        assertEquals(250, left.targetTemperature)
        assertEquals(listOf("HS01", "HS01"), status.nozzles.map { it.typeCode })
        assertEquals(70, status.bedTemperature)
        assertEquals(70, status.bedTargetTemperature)
        assertEquals(38, status.chamberTemperature)

        val ams = status.amsUnits.single()
        assertEquals(AmsUnit.KIND_AMS_2_PRO, ams.kind)
        assertEquals(NOZZLE_LEFT, ams.nozzleId)
        assertEquals(listOf(0, 1, 2, 3), loadedSlots(ams))
        assertTray(status.tray(0, 0), "PLA", "SUN20013", "#161616", -1)
        assertTray(status.tray(0, 1), "PETG", "SUN22001", "#161616", -1)
        assertTray(status.tray(0, 2), "PLA", "SUN20001", "#FFFFFF", -1)
        assertTray(status.tray(0, 3), "ABS", "P6a40469", "#161616", -1)
        assertEquals(0, status.activeAmsId)
        assertEquals(1, status.activeSlotId)
        assertEquals(status.tray(0, 1), status.activeTray)
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), status.externalSpools.map { it.amsId })
        assertEquals(5, status.traysForNozzle(NOZZLE_LEFT).size)
        assertEquals(1, status.traysForNozzle(NOZZLE_RIGHT).size)

        assertEquals(listOf(80, 10, 70), listOf(status.partFanPercent, status.auxFanPercent, status.chamberFanPercent))
        assertEquals(CameraKind.RTSPS, status.camera.kind)
        assertTrue(status.camera.liveViewDisabled)
        assertEquals(true, status.chamberLight)
        assertEquals("-72dBm", status.wifiSignal)

        val can = status.capabilities
        assertEquals(2, can.nozzleCount)
        assertFalse(can.nozzleRack)
        assertEquals(StorageKind.USB, can.storage)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.bedLeveling)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, can.flowCalibration)
        assertTrue(can.nozzleOffsetCalibration)

        // printing the plate that this job prints
        val print = PrintJob.startCommand(
            sequenceId = "8",
            fileName = "trays.gcode.3mf",
            filamentCount = 2,
            sources = mapOf(1 to FilamentSource(0, 1)),
            options = PrintOptions(),
            printer = can,
            jobId = "4712",
            plateIndex = status.plateIndex!!,
        ).obj("print")!!
        assertEquals("Metadata/plate_3.gcode", print.str("param"))
        assertEquals(listOf(-1, 1), flatMapping(print))
        assertEquals(listOf(Pair(255, 255), Pair(0, 1)), detailedMapping(print))
        assertEquals(listOf(2, 2, 2), calibration(print))
    }
}
