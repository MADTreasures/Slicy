package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The nozzle mapping that printers with a hotend rack answer before a job (Bambu Studio:
 * DevMappingNozzle.cpp and SelectMachine.cpp).
 */
class NozzleMappingTest {
    // The H2C job of TestData: two filaments, each with a nozzle of its own on the rack.
    private val rack1 = TestData.h2cRackNozzle1
    private val rack2 = TestData.h2cRackNozzle2
    private val h2cPlate = TestData.h2cPlate
    private val h2cSources = TestData.h2cSources

    // What the printer reports (h2c_status.json): hotend 20 of the rack is on the right extruder.
    private val h2cNozzles = listOf(
        PhysicalNozzle(0, 0.4f, "Standard", 0f, "GFG00", "688197FF", normal = true),
        PhysicalNozzle(1, 0.4f, "Standard", 0f, "", "00000000", normal = true),
        PhysicalNozzle(16, 0.2f, "Standard", 0f, "", "00000000", normal = true),
        PhysicalNozzle(17, 0.4f, "Standard", 0f, "GFG02", "00AE42FF", normal = true),
        PhysicalNozzle(18, 0.6f, "Standard", 0f, "", "00000000", normal = true),
        PhysicalNozzle(19, 0.4f, "High Flow", 0f, "", "00000000", normal = true),
        PhysicalNozzle(21, 0.4f, "Standard", 0f, "", "00000000", normal = true),
    )

    private val h2cFilaments = listOf(
        MappedFilament(0, 0, 0, "GFA00", "FFFFFFFF"),
        MappedFilament(1, 0, 1, "GFG02", "00AE42FF"),
    )

    private fun amsMapping(vararg first: Int): String = (first.toList() + List(33 - first.size) { 65535 }).joinToString(",", "[", "]")

    private val h2cRequestV0 = TestData.h2cRequestV0("40001")

    @Test
    fun requestOfVersion0ForAnH2cJobWithTwoFilamentsOnTheRack() {
        val request = NozzleMapping.requestV0("40001", h2cPlate, h2cFilaments, Calibration.AUTO, 0, h2cNozzles, replaceTarget = 20)
        assertEquals(h2cRequestV0, request.toString())
    }

    @Test
    fun theSameRequestFromWhatThePrinterReported() {
        val report = TestData.h2cPrint()
        assertEquals(h2cNozzles, NozzleMapping.reportedNozzles(report))
        assertEquals(20, NozzleMapping.replaceTarget(report))
        assertEquals(h2cFilaments, NozzleMapping.mappedFilaments(report, h2cSources))
        val request = NozzleMapping.requestV0(
            "40001", h2cPlate, NozzleMapping.mappedFilaments(report, h2cSources), Calibration.AUTO, 0,
            NozzleMapping.reportedNozzles(report), NozzleMapping.replaceTarget(report),
        )
        assertEquals(h2cRequestV0, request.toString())
        // this plate is asked for with version 0
        val printer = StatusParser.parse(report, TestData.h2cVersion()).capabilities
        assertEquals("O1C2", printer.model.code)
        assertTrue(printer.nozzleRack)
        assertTrue(printer.needsNozzleMapping)
        assertEquals(NozzleMappingVersion.V0, NozzleMapping.versionFor(printer, h2cPlate))
    }

    @Test
    fun partsOfTheRequestOfVersion0() {
        fun print(
            context: NozzleSliceContext = h2cPlate,
            filaments: List<MappedFilament> = h2cFilaments,
            nozzles: List<PhysicalNozzle> = h2cNozzles,
            target: Int? = 20,
            flow: Calibration = Calibration.AUTO,
        ): JsonObject = NozzleMapping.requestV0("1", context, filaments, flow, 1, nozzles, target)!!.obj("print")!!

        // the first place of each filament in the change sequence, by its number counted from 1;
        // numbers the printer cannot be given (32 and above) are left out of all lists
        val sequence = print(h2cPlate.copy(filamentChangeSequence = listOf(3, 3, 0, 40, 3, 5, 0)))["filament_seq"].toString()
        assertEquals("[-1,2,-1,-1,0,-1,5]", sequence)
        assertEquals("[-1]", print(h2cPlate.copy(filamentChangeSequence = emptyList()))["filament_seq"].toString())
        assertEquals("[-1]", print(h2cPlate.copy(filamentChangeSequence = listOf(32, -1)))["filament_seq"].toString())
        val far = print(
            context = h2cPlate.copy(nozzlesByFilament = h2cPlate.nozzlesByFilament + mapOf(31 to listOf(rack1), 32 to listOf(rack2))),
            filaments = h2cFilaments + MappedFilament(32, 1, 0, "GFA00", "FFFFFFFF") + MappedFilament(31, 128, 0, "GFB00", "000000FF"),
        )
        assertEquals((listOf(65535, 0, 1) + List(29) { 65535 } + 32768).toString().replace(" ", ""), far["ams_mapping"].toString())
        assertEquals(listOf(1, 2, 32), (far["fila_info"] as JsonArray).map { it.asObject()!!.int("id") })
        // external spools: (ams_id << 8) | slot_id
        val external = print(filaments = listOf(MappedFilament(0, 255, 0, "", ""), MappedFilament(2, 254, 0, "GFU01", "FF6A13FF")))
        assertEquals(amsMapping(65535, 65280, 65535, 65024), external["ams_mapping"].toString())

        // one entry per logical nozzle of a filament; the left extruder is direction 1
        val left = LogicNozzle("0.6", NozzleVolumeType.HIGH_FLOW, extruderId = 0, groupId = 0)
        val both = h2cPlate.copy(nozzlesByFilament = mapOf(0 to listOf(rack1, left), 1 to listOf(rack2)))
        val info = print(both)["fila_info"] as JsonArray
        assertEquals(3, info.size)
        assertEquals(
            """{"cate":"GFA00","color":"FFFFFFFF","direction":1,"group":0,"id":1,"nozzle_d":"0.60","nozzle_v":"High Flow"}""",
            info[1].toString(),
        )
        // a filament without nozzles has no entry; none at all is written as null
        assertEquals(1, (print(h2cPlate.copy(nozzlesByFilament = mapOf(1 to listOf(rack2))))["fila_info"] as JsonArray).size)
        assertEquals(JsonNull, print(h2cPlate.copy(nozzlesByFilament = emptyMap()))["fila_info"])

        // only nozzles that are there and in order; without "tar_id" the right extruder is 0
        val broken = h2cNozzles.mapIndexed { index, nozzle -> if (index >= 2) nozzle.copy(normal = false) else nozzle }
        val nozzleInfo = print(nozzles = broken, target = null)["nozzle_info"] as JsonArray
        assertEquals(listOf(0, 1), nozzleInfo.map { it.asObject()!!.int("pos") })
        assertEquals(JsonNull, print(nozzles = emptyList())["nozzle_info"])

        assertEquals(JsonPrimitive(0), print(flow = Calibration.OFF)["calibration"])
        assertEquals(JsonPrimitive(1), print(flow = Calibration.ON)["calibration"])
        assertEquals(JsonPrimitive(1), print()["extrude_cali_manual_mode"])

        // without plate data or spools Bambu Studio sends nothing
        val empty = NozzleSliceContext(emptyList(), emptyMap(), listOf(0), false)
        assertNull(NozzleMapping.requestV0("1", empty, h2cFilaments, Calibration.AUTO, 0, h2cNozzles, null))
        assertNull(NozzleMapping.requestV0("1", h2cPlate, emptyList(), Calibration.AUTO, 0, h2cNozzles, null))
    }

    @Test
    fun diametersAndFlowsAsBambuStudioWritesThem() {
        assertEquals("0.40", NozzleMapping.diameterText("0.4"))
        assertEquals("0.20", NozzleMapping.diameterText("0.2"))
        assertEquals("0.15", NozzleMapping.diameterText("0.15"))
        assertEquals("0.80", NozzleMapping.diameterText(0.8f))
        // a text that is not a plain number is sent as it is
        for (text in listOf("", "abc", "0.4f", " 0.4", "0.4mm", "NaN")) assertEquals(text, NozzleMapping.diameterText(text))
        // printf rounds the exact binary value: 0.125 and 0.375 are ties and go to the even digit
        assertEquals("0.12", NozzleMapping.diameterText(0.125f))
        assertEquals("0.38", NozzleMapping.diameterText(0.375f))
        assertEquals("0.12", NozzleMapping.diameterText("0.125"))

        assertEquals(
            listOf("Standard", "High Flow", "", "TPU High Flow", "TPU285", "E3D High Flow"),
            NozzleVolumeType.entries.map { NozzleMapping.flowName(it) },
        )
        for (type in NozzleVolumeType.entries) {
            assertEquals(type, NozzleVolumeType.ofCode(type.code))
            assertEquals(type, NozzleVolumeType.ofConfigName(type.configName))
        }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), NozzleVolumeType.entries.map { it.code })
        assertNull(NozzleVolumeType.ofCode(6))
        assertNull(NozzleVolumeType.ofConfigName("standard"))

        // reported hotend types
        for ((code, flow) in listOf(
            "HS01" to "Standard", "HA01" to "Standard", "HX01" to "Standard", "HH01" to "High Flow", "HE01" to "High Flow",
            "HU01" to "TPU High Flow", "HT01" to "TPU285", "HB01" to "E3D High Flow", "HQ01" to "Standard",
            "hardened_steel" to "Standard", "E3D" to "Standard", "" to "Standard", "N/A" to "", "CU01" to "", "LS01" to "", "XS01" to "",
        )) {
            assertEquals(code, flow, NozzleMapping.reportedFlow(code))
        }
    }

    @Test
    fun nozzlesAsThePrinterReportsThem() {
        fun nozzles(nozzle: String) = NozzleMapping.reportedNozzles(TestData.parse("""{"device":{"nozzle":$nozzle}}"""))
        // the extruders' hotends first, then the rack's, each by number
        val listed = nozzles(
            """{"info":[{"id":17,"type":"HS01","diameter":0.4},{"id":1,"type":"HH01","diameter":"0.6"},{"id":16,"type":"HS01-0.8"},
                {"id":0,"type":"HS01"}]}""",
        )
        assertEquals(listOf(0, 1, 16, 17), listed.map { it.pos })
        // the diameter in the type wins; without either it is 0
        assertEquals(listOf(0f, 0.6f, 0.8f, 0.4f), listed.map { it.diameter })
        // numbers are read as Bambu Studio reads them: the number at the start of a text, 0.4
        // for a value that is neither number nor text, and only a positive number in the type
        val odd = nozzles(
            """{"info":[{"id":0,"type":"HS01","diameter":null},{"id":1,"type":"HS01","diameter":"0.6mm"},
                {"id":16,"type":"HS01-0.8mm","diameter":0.4},{"id":17,"type":"HS01-x","diameter":0.2},{"id":18,"type":"HS01","diameter":true},
                {"id":19,"type":"HS01-0","diameter":"x"},{"id":20,"type":"HS01-0.25"}]}""",
        )
        assertEquals(listOf(0.4f, 0.6f, 0.8f, 0.2f, 0.4f, 0f, 0.3f), odd.map { it.diameter })
        assertEquals(listOf("Standard", "High Flow", "Standard", "Standard"), listed.map { it.flow })
        assertTrue(listed.all { it.normal && it.wear == 0f && it.filamentId == "" && it.color == "" })

        // "exist" tells by the bit of the reported number which ones are there, bits 1 and 2
        // of "stat" whether one is in order
        val checked = nozzles(
            """{"exist":65537,"info":[{"id":0,"type":"HS01","stat":0},{"id":1,"type":"HS01","stat":0},{"id":16,"type":"HS01","stat":1},
                {"id":17,"type":"HS01","stat":2},{"id":18,"type":"HS01","stat":4}]}""",
        )
        assertEquals(listOf(true, false, true, false, false), checked.map { it.normal })
        val unchecked = nozzles("""{"info":[{"id":16,"type":"HS01","stat":9,"wear":12.5,"fila_id":"GFA00","color_m":"FFFFFFFF"}]}""").single()
        assertEquals(PhysicalNozzle(16, 0f, "Standard", 12.5f, "GFA00", "FFFFFFFF", normal = true), unchecked)

        assertEquals(emptyList<PhysicalNozzle>(), NozzleMapping.reportedNozzles(TestData.parse("{}")))
        assertNull(NozzleMapping.replaceTarget(TestData.h2dPrint()))
        // the H2D reports two nozzles and no rack
        assertEquals(listOf(0, 1), NozzleMapping.reportedNozzles(TestData.h2dPrint()).map { it.pos })
    }

    @Test
    fun spoolsAsThePrinterReportsThem() {
        val report = TestData.h2cPrint()
        val filaments = NozzleMapping.mappedFilaments(
            report,
            mapOf(3 to FilamentSource(EXTERNAL_SPOOL_LEFT, 0), 0 to FilamentSource(0, 1), 1 to FilamentSource(0, 2), 2 to FilamentSource(5, 0)),
        )
        // in the order of the project; an empty slot and an unknown unit give nothing
        assertEquals(
            listOf(
                MappedFilament(0, 0, 1, "GFG02", "00AE42FF"),
                MappedFilament(1, 0, 2, "", ""),
                MappedFilament(2, 5, 0, "", ""),
                MappedFilament(3, EXTERNAL_SPOOL_LEFT, 0, "", "00000000"),
            ),
            filaments,
        )
        // a slot that does not name its material has no filament id (Bambu Studio, DevFilaSystem.cpp)
        val untyped = TestData.parse("""{"vir_slot":[{"id":"255","tray_info_idx":"GFA00","tray_color":"FF0000FF"}]}""")
        assertEquals(MappedFilament(0, 255, 0, "", "FF0000FF"), NozzleMapping.mappedFilaments(untyped, mapOf(0 to FilamentSource(255, 0))).single())
        // the one external spool of the older printers
        val older = TestData.parse("""{"vt_tray":{"id":"254","tray_type":"PLA","tray_info_idx":"GFL99","tray_color":"0000FFFF"}}""")
        assertEquals(MappedFilament(0, 255, 0, "GFL99", "0000FFFF"), NozzleMapping.mappedFilaments(older, mapOf(0 to FilamentSource(255, 0))).single())
    }

    @Test
    fun requestOfVersion1() {
        // A plate with a dynamic nozzle map on the H2C: one entry per logical nozzle. Nozzles
        // without a diameter and those of the types TPU285 and Hybrid are left out (the number
        // stays taken), and the request calls TPU High Flow "TPU Flow".
        val nozzles = listOf(
            LogicNozzle("0.4", NozzleVolumeType.HIGH_FLOW, extruderId = 1, groupId = 1),
            LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 1, groupId = 2),
            LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 0, groupId = 0),
            LogicNozzle("0.4", NozzleVolumeType.HIGH_FLOW, extruderId = 1, groupId = 2),
            LogicNozzle("", NozzleVolumeType.STANDARD, extruderId = 1, groupId = 3),
            LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 1, groupId = 3),
            LogicNozzle("0.4", NozzleVolumeType.TPU_285, extruderId = 1, groupId = 4),
            LogicNozzle("0.4", NozzleVolumeType.HYBRID, extruderId = 1, groupId = 5),
            LogicNozzle("0.6", NozzleVolumeType.TPU_HIGH_FLOW, extruderId = 1, groupId = 6),
            LogicNozzle("0.25", NozzleVolumeType.E3D_HIGH_FLOW, extruderId = 1, groupId = 7),
        )
        assertEquals(
            """{"print":{"command":"get_auto_nozzle_mapping","group_info":[""" +
                """{"dia":0.4,"ext":2,"id":1,"vol":"High Flow"},{"dia":0.4,"ext":2,"id":2,"vol":"Standard"},""" +
                """{"dia":0.4,"ext":1,"id":0,"vol":"Standard"},{"dia":0.6,"ext":2,"id":6,"vol":"TPU Flow"},""" +
                """{"dia":0.25,"ext":2,"id":7,"vol":"E3D High Flow"}],"sequence_id":"40002","version":1}}""",
            NozzleMapping.requestV1("40002", nozzles).toString(),
        )

        // The H3C and the P3C: the slicer puts every nozzle on its one extruder 0.
        val h3c = listOf(
            LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 0, groupId = 0),
            LogicNozzle("0.4", NozzleVolumeType.HIGH_FLOW, extruderId = 0, groupId = 3),
        )
        assertEquals(
            """{"print":{"command":"get_auto_nozzle_mapping","group_info":[{"dia":0.4,"ext":1,"id":0,"vol":"Standard"},""" +
                """{"dia":0.4,"ext":1,"id":3,"vol":"High Flow"}],"sequence_id":"7","version":1}}""",
            NozzleMapping.requestV1("7", h3c).toString(),
        )

        // the diameter is read like Bambu Studio's number parser: the number at the start, else 0
        fun dia(text: String) = (NozzleMapping.requestV1("1", listOf(LogicNozzle(text, NozzleVolumeType.STANDARD, 0, 0)))!!
            .obj("print")!!["group_info"] as JsonArray)[0].asObject()!!["dia"].toString()
        assertEquals("0.6", dia("0.6mm"))
        assertEquals("0.0", dia("x"))
        assertEquals("1.0", dia("1"))
        // nothing left: null, as Bambu Studio's JSON library writes an empty list; nothing at all: no request
        assertEquals(JsonNull, NozzleMapping.requestV1("1", listOf(nozzles[6]))!!.obj("print")!!["group_info"])
        assertNull(NozzleMapping.requestV1("1", emptyList()))
    }

    @Test
    fun whichPrintersAreAskedAndHow() {
        val dynamic = h2cPlate.copy(supportDynamicNozzleMap = true)
        val leftOnly = NozzleSliceContext(
            usedLogicNozzles = listOf(LogicNozzle("0.4", NozzleVolumeType.STANDARD, 0, 0)),
            nozzlesByFilament = mapOf(0 to listOf(LogicNozzle("0.4", NozzleVolumeType.STANDARD, 0, 0))),
            filamentChangeSequence = listOf(0),
            supportDynamicNozzleMap = false,
        )
        // H3C and P3C: every nozzle on the one extruder 0
        val oneExtruder = NozzleSliceContext(
            usedLogicNozzles = listOf(LogicNozzle("0.4", NozzleVolumeType.STANDARD, 0, 0), LogicNozzle("0.4", NozzleVolumeType.STANDARD, 0, 4)),
            nozzlesByFilament = mapOf(0 to listOf(LogicNozzle("0.4", NozzleVolumeType.STANDARD, 0, 0))),
            filamentChangeSequence = listOf(0, 1),
            supportDynamicNozzleMap = false,
        )
        val missing = NozzleSliceContext(emptyList(), emptyMap(), emptyList(), false)
        for (model in PrinterModels.all) {
            val printer = PrinterCapabilities.of(model)
            val rack = model.code in setOf("O1C2", "O1C", "N10", "N11")
            assertEquals(model.code, rack, printer.needsNozzleMapping)
            for (plate in listOf(h2cPlate, dynamic, leftOnly, oneExtruder, missing)) {
                val expected = when {
                    !rack -> null
                    plate.supportDynamicNozzleMap -> NozzleMappingVersion.V1
                    plate === leftOnly || plate === oneExtruder -> null
                    else -> NozzleMappingVersion.V0 // also without plate data: then Bambu Studio fails to ask
                }
                assertEquals("${model.code} $plate", expected, NozzleMapping.versionFor(printer, plate))
            }
        }
        // what the printer reports wins: the H2D has no rack, the recorded H2C has one
        val h2d = StatusParser.parse(TestData.h2dPrint(), TestData.h2dVersion()).capabilities
        assertFalse(h2d.needsNozzleMapping)
        assertNull(NozzleMapping.versionFor(h2d, dynamic))
        val withoutRackBit = StatusParser.parse(mergeJson(TestData.h2cPrint(), TestData.parse("""{"fun":"4023FF18FFF9CB7"}""")), TestData.h2cVersion())
        assertFalse(withoutRackBit.capabilities.needsNozzleMapping)
        assertNull(NozzleMapping.versionFor(withoutRackBit.capabilities, h2cPlate))
    }

    @Test
    fun answerWithATable() {
        val answer = NozzleMapping.parseAnswer(
            TestData.parse(
                """{"command":"get_auto_nozzle_mapping","sequence_id":"40001","result":"success","reason":"","errno":0,
                    "type":"auto","version":0,"mapping":[17,18,-1],"detail":{"flush":[1,2]},"flush_weight":3.5,"unknown":{"a":[1]}}""",
            ),
        )
        assertEquals(
            NozzleMappingAnswer("40001", "success", "", 0, TestData.parse("""{"flush":[1,2]}"""), "auto", 0, listOf(17, 18, -1)),
            answer,
        )
        assertTrue(answer.hasResult)
        assertTrue(answer.usable)
        assertEquals(NozzleMappingErrno.SUCCESS, answer.errnoName)
        assertTrue(NozzleMapping.isAnswerTo(TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":"40001"}"""), "40001"))

        // any result but "failed" and "fail" goes, as long as there is a table: also one of -1 only
        for (result in listOf("ok", "SUCCESS", "warning")) {
            assertTrue(result, NozzleMapping.parseAnswer(TestData.parse("""{"result":"$result","mapping":[-1]}""")).usable)
        }
        // version 1: by logical nozzle
        val byNozzle = NozzleMapping.parseAnswer(TestData.parse("""{"result":"success","version":1,"type":"manual","mapping":[1,16,17]}"""))
        assertEquals(1, byNozzle.version)
        assertEquals("manual", byNozzle.type)
        assertEquals(listOf(1, 16, 17), byNozzle.mapping)
    }

    @Test
    fun answersWithoutATable() {
        val refused = NozzleMapping.parseAnswer(TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":"5","result":"failed","reason":"busy"}"""))
        assertEquals("failed", refused.result)
        assertEquals("busy", refused.reason)
        assertFalse(refused.usable)

        // each error number by Bambu Studio's name; a table that comes with "fail" is not used
        val names = listOf(
            NozzleMappingErrno.BAD_REQUEST_3MF, NozzleMappingErrno.BAD_REQUEST_VERSION, NozzleMappingErrno.BAD_REQUEST_GROUP_ID,
            NozzleMappingErrno.NO_VALID_NOZZLES, NozzleMappingErrno.BAD_REQUEST_READ_FAIL, NozzleMappingErrno.RACK_CALIBRATION_FAILED,
            NozzleMappingErrno.RACK_MOVING, NozzleMappingErrno.RACK_FULL, NozzleMappingErrno.NOT_ENOUGH_NOZZLES,
        )
        for ((index, name) in names.withIndex()) {
            val failed = NozzleMapping.parseAnswer(TestData.parse("""{"result":"fail","errno":${index + 1},"mapping":[16]}"""))
            assertEquals(index + 1, failed.errno)
            assertEquals(name, failed.errnoName)
            assertEquals(index + 1, name.code)
            assertFalse(failed.usable)
        }
        assertNull(NozzleMapping.parseAnswer(TestData.parse("""{"result":"fail","errno":77}""")).errnoName)

        // No table, an empty one, or one that is not a list of numbers: not an error that stops
        // Bambu Studio from sending the job (without a table), unlike "failed" and "fail".
        for (mapping in listOf("", ""","mapping":[]""", ""","mapping":null""", ""","mapping":[16,"17"]""", ""","mapping":"16,17"""", ""","mapping":{"0":16}""", ""","mapping":[16,null]""")) {
            val answer = NozzleMapping.parseAnswer(TestData.parse("""{"result":"success"$mapping}"""))
            assertFalse(mapping, answer.usable)
            assertFalse(mapping, answer.failed)
            assertTrue(mapping, answer.hasResult)
        }
        assertTrue(refused.failed)
        assertTrue(NozzleMapping.parseAnswer(TestData.parse("""{"result":"fail","errno":7}""")).failed)
        assertFalse(NozzleMapping.parseAnswer(TestData.parse("""{"result":"success","mapping":[16]}""")).failed)
        assertNull(NozzleMapping.parseAnswer(TestData.parse("""{"result":"success","mapping":[16,"17"]}""")).mapping)
        assertEquals(emptyList<Int>(), NozzleMapping.parseAnswer(TestData.parse("""{"result":"success","mapping":[]}""")).mapping)

        // no "result": not an answer yet for Bambu Studio, whatever else it holds
        val pending = NozzleMapping.parseAnswer(TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":"5","mapping":[16]}"""))
        assertFalse(pending.hasResult)
        assertFalse(pending.usable)
    }

    @Test
    fun answersOfAPrinterThatRefusesUnsignedCommands() {
        // as the printers refuse every command of an app that Bambu Lab did not sign (CommandReply)
        val verify = NozzleMapping.parseAnswer(
            TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":"5","result":"failed","reason":"mqtt message verify failed","err_code":84033543}"""),
        )
        assertEquals(0x05024007L, verify.errorCode)
        assertTrue(verify.notSigned)
        assertTrue(verify.failed)
        // the error code alone, as a number or as text, or the reason alone
        assertTrue(NozzleMapping.parseAnswer(TestData.parse("""{"result":"failed","reason":"","err_code":84033543}""")).notSigned)
        assertTrue(NozzleMapping.parseAnswer(TestData.parse("""{"result":"failed","err_code":"84033543"}""")).notSigned)
        assertTrue(NozzleMapping.parseAnswer(TestData.parse("""{"result":"failed","reason":"MQTT Message Verify Failed"}""")).notSigned)
        // other refusals are not about signing
        val busy = NozzleMapping.parseAnswer(TestData.parse("""{"result":"failed","reason":"busy","err_code":84033544}"""))
        assertEquals(84033544L, busy.errorCode)
        assertFalse(busy.notSigned)
        assertFalse(NozzleMapping.parseAnswer(TestData.parse("""{"result":"fail","errno":7}""")).notSigned)
        assertNull(NozzleMapping.parseAnswer(TestData.parse("""{"result":"success","mapping":[16]}""")).errorCode)
    }

    @Test
    fun answerFieldsOfTheWrongKind() {
        // text only from strings, numbers only from numbers (a fraction is cut off, true is 1)
        val odd = NozzleMapping.parseAnswer(
            TestData.parse("""{"sequence_id":40001,"result":1,"reason":["x"],"errno":"5","type":null,"version":true,"mapping":[16.9,true,-1]}"""),
        )
        assertEquals("", odd.sequenceId)
        assertEquals("", odd.result)
        assertEquals("", odd.reason)
        assertEquals(0, odd.errno)
        assertEquals("", odd.type)
        assertEquals(1, odd.version)
        assertEquals(listOf(16, 1, -1), odd.mapping)
        assertEquals(7, NozzleMapping.parseAnswer(TestData.parse("""{"errno":7.9}""")).errno)
        assertNull(NozzleMapping.parseAnswer(TestData.parse("{}")).detail)

        // a sequence id that is a number does not match (Bambu Studio compares it with a string)
        assertFalse(NozzleMapping.isAnswerTo(TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":40001}"""), "40001"))
        assertFalse(NozzleMapping.isAnswerTo(TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":"40002"}"""), "40001"))
        assertFalse(NozzleMapping.isAnswerTo(TestData.parse("""{"command":"project_file","sequence_id":"40001"}"""), "40001"))
    }

    // ---- the start command ----

    private val h2cPrinter = StatusParser.parse(TestData.h2cPrint(), TestData.h2cVersion()).capabilities
    private val table = listOf(17, 18) + List(30) { -1 }

    private fun start(printer: PrinterCapabilities, mapping: List<Int>?) =
        PrintJob.startCommand("41001", "duo.gcode.3mf", 2, h2cSources, PrintOptions(), printer, "77", nozzleMapping = mapping)

    @Test
    fun startCommandWithTheTable() {
        val without = start(h2cPrinter, null)
        val with = start(h2cPrinter, table)
        // the same command with the table added at the end
        val expected = without.toString().dropLast(2) + ""","nozzle_mapping":[17,18${",-1".repeat(30)}]}}"""
        assertEquals(expected, with.toString())
        assertEquals(without.obj("print")!!.keys.toList() + "nozzle_mapping", with.obj("print")!!.keys.toList())
        // at most 32 entries, as Bambu Studio cuts it
        val long = start(h2cPrinter, (0 until 40).toList()).obj("print")!!["nozzle_mapping"] as JsonArray
        assertEquals((0 until 32).toList(), long.map { it.toString().toInt() })
        // nothing for an empty table
        assertEquals(without.toString(), start(h2cPrinter, emptyList()).toString())
        // the H3C and the P3C get it the same way
        for (code in listOf("O1C", "N10", "N11")) {
            val print = start(PrinterCapabilities.of(PrinterModels.byCode(code)), listOf(16, -1)).obj("print")!!
            assertEquals(code, "[16,-1]", print["nozzle_mapping"].toString())
        }
    }

    @Test
    fun aTableThatIsNotAListOfNumbersIsNotPassedOn() {
        // Bambu Studio would put such a "mapping" into the start command as it came (it keeps
        // the raw value and only checks that it is not empty); this module deliberately sends a
        // table only if it could read it as numbers, so the job starts without "nozzle_mapping".
        val without = start(h2cPrinter, null).toString()
        for (mapping in listOf("""[16,"17"]""", """"16,17"""", """{"0":16}""", """[16,null]""", """[[16],[17]]""")) {
            val answer = NozzleMapping.parseAnswer(TestData.parse("""{"command":"get_auto_nozzle_mapping","sequence_id":"5","result":"success","mapping":$mapping}"""))
            assertNull(mapping, answer.mapping)
            assertFalse(mapping, answer.usable)
            assertFalse(mapping, answer.failed)
            assertEquals(mapping, without, start(h2cPrinter, answer.mapping).toString())
        }
    }

    @Test
    fun printersWithoutARackNeverGetATable() {
        // For the H2D see PrintJobTest.h2dCommandStaysTheSameWithANozzleMapping.
        for (model in PrinterModels.all.filter { !it.nozzleRack }) {
            val printer = PrinterCapabilities.of(model)
            assertEquals(model.code, start(printer, null).toString(), start(printer, table).toString())
            assertFalse(model.code, "nozzle_mapping" in start(printer, table).obj("print")!!)
        }
        // what the printer reports decides: an H2C that does not report its rack gets none either
        val withoutRackBit = StatusParser.parse(mergeJson(TestData.h2cPrint(), TestData.parse("""{"fun":"4023FF18FFF9CB7"}""")), TestData.h2cVersion())
        assertEquals(start(withoutRackBit.capabilities, null).toString(), start(withoutRackBit.capabilities, table).toString())
    }
}
