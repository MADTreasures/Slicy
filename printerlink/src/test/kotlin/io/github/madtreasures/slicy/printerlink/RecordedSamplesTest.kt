package io.github.madtreasures.slicy.printerlink

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * Runs the status parser on recorded reports of real printers and prints what it understood.
 * Enabled with -PprinterlinkSamples=<directory with *.json>. A file is either a message as
 * sent by the printer ({"print": {...}}) or has the layout of the mock data of the
 * "ha-bambulab" project ({"pushall": {"print": ...}, "get_version": {"info": ...}}).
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
}
