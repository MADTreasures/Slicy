package io.github.madtreasures.slicy.printerlink

import java.security.cert.X509Certificate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal object TestData {
    const val SERIAL = "094TEST000000001"

    fun text(name: String): String =
        (TestData::class.java.getResourceAsStream(name) ?: error("missing test resource $name")).use { it.readBytes().toString(Charsets.UTF_8) }

    fun json(name: String): JsonObject = Json.parseToJsonElement(text(name)) as JsonObject

    fun certificate(name: String): X509Certificate = BblCa.parsePem(text(name)).single()

    /** The "print" object of a complete status report as an H2D sends it. */
    fun h2dPrint(): JsonObject = json("h2d_status.json").obj("print")!!

    fun h2dVersion(): JsonObject = json("h2d_version.json").obj("info")!!

    /**
     * The "print" object of a complete status report of an H2C, written for these tests in the
     * form a recorded H2C uses: a rack whose hotend 20 sits on the right extruder ("tar_id"),
     * five more hotends in the rack, an AMS 2 Pro on the right extruder with PLA and PETG.
     * It is a shortened copy of the recording (RecordedSamplesTest) in which hotend 19 is a High
     * Flow one, the AMS holds spools, the printer is idle and takes commands from the local
     * network, and "aux", "cfg" and "stat" are those of h2d_status.json.
     */
    fun h2cPrint(): JsonObject = json("h2c_status.json").obj("print")!!

    /** The answer to "get_version" of that H2C. */
    fun h2cVersion(): JsonObject = parse(
        """{"command":"get_version","sequence_id":"1003","module":[
           {"name":"ota","product_name":"Bambu Lab H2C","sw_ver":"01.01.00.00","sn":"31BTEST000000001","visible":true}]}""",
    )

    fun parse(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    // ---- an H2C job with two filaments on the rack ----
    //
    // The H2C's left extruder has a fixed hotend, the right one takes its hotends from the rack;
    // the slicer calls the right extruder 1 and numbers the logical nozzles by their place in the
    // printer profile, the left extruder's first (MultiNozzleUtils.cpp). The plate prints PLA
    // (filament 0) and PETG (filament 1), each with a nozzle of its own on the right extruder,
    // and changes between them twice.

    val h2cRackNozzle1 = LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 1, groupId = 1)
    val h2cRackNozzle2 = LogicNozzle("0.4", NozzleVolumeType.STANDARD, extruderId = 1, groupId = 2)

    val h2cPlate = NozzleSliceContext(
        usedLogicNozzles = listOf(h2cRackNozzle1, h2cRackNozzle2),
        nozzlesByFilament = mapOf(0 to listOf(h2cRackNozzle1), 1 to listOf(h2cRackNozzle2)),
        filamentChangeSequence = listOf(0, 1, 0, 1, 0),
        supportDynamicNozzleMap = false,
    )

    /** Both spools of [h2cPlate] are in the AMS 2 Pro of [h2cPrint], which feeds the right extruder. */
    val h2cSources = mapOf(0 to FilamentSource(0, 0), 1 to FilamentSource(0, 1))

    /**
     * What Bambu Studio sends for [h2cPlate] to the printer of [h2cPrint] with automatic flow
     * calibration (CtrlGetAutoNozzleMappingV0), character by character: its JSON library writes
     * the keys sorted and without spaces. Hotend 20 of the rack is on the right extruder.
     */
    fun h2cRequestV0(sequenceId: String): String =
        """{"print":{"ams_mapping":[65535,0,1${",65535".repeat(30)}],"calibration":2,"command":"get_auto_nozzle_mapping",""" +
            """"extrude_cali_manual_mode":0,"fila_info":[""" +
            """{"cate":"GFA00","color":"FFFFFFFF","direction":2,"group":1,"id":1,"nozzle_d":"0.40","nozzle_v":"Standard"},""" +
            """{"cate":"GFG02","color":"00AE42FF","direction":2,"group":2,"id":2,"nozzle_d":"0.40","nozzle_v":"Standard"}],""" +
            """"filament_seq":[-1,0,1],"nozzle_info":[""" +
            """{"cate":"GFG00","color":"688197FF","nozzle_d":"0.40","nozzle_v":"Standard","pos":20,"wear":0.0},""" +
            """{"cate":"","color":"00000000","nozzle_d":"0.40","nozzle_v":"Standard","pos":1,"wear":0.0},""" +
            """{"cate":"","color":"00000000","nozzle_d":"0.20","nozzle_v":"Standard","pos":16,"wear":0.0},""" +
            """{"cate":"GFG02","color":"00AE42FF","nozzle_d":"0.40","nozzle_v":"Standard","pos":17,"wear":0.0},""" +
            """{"cate":"","color":"00000000","nozzle_d":"0.60","nozzle_v":"Standard","pos":18,"wear":0.0},""" +
            """{"cate":"","color":"00000000","nozzle_d":"0.40","nozzle_v":"High Flow","pos":19,"wear":0.0},""" +
            """{"cate":"","color":"00000000","nozzle_d":"0.40","nozzle_v":"Standard","pos":21,"wear":0.0}],""" +
            """"sequence_id":"$sequenceId"}}"""
}
