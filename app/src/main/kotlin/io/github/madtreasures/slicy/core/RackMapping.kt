package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.engine.NozzleGrouping
import io.github.madtreasures.slicy.engine.SliceNozzle
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LogicNozzle
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.NozzleMapping
import io.github.madtreasures.slicy.printerlink.NozzleMappingResult
import io.github.madtreasures.slicy.printerlink.NozzleMappingVersion
import io.github.madtreasures.slicy.printerlink.NozzleSliceContext
import io.github.madtreasures.slicy.printerlink.NozzleVolumeType
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterStatus

/** Keep slicer indices unchanged. A damaged history entry must never look like a left-only plate. */
internal fun NozzleGrouping.sliceContext(): NozzleSliceContext? {
    fun convert(nozzle: SliceNozzle): LogicNozzle? {
        val diameter = nozzle.diameter.toDoubleOrNull() ?: return null
        if (!diameter.isFinite() || diameter <= 0 || nozzle.extruderId !in 0..1 ||
            nozzle.groupId !in 0 until NozzleMapping.MAX_FILAMENTS
        ) return null
        val volume = NozzleVolumeType.ofCode(nozzle.volumeType) ?: return null
        return LogicNozzle(nozzle.diameter, volume, nozzle.extruderId, nozzle.groupId)
    }
    if (usedLogicNozzles.isEmpty() || nozzlesByFilament.isEmpty()) return null
    val used = usedLogicNozzles.map { convert(it) ?: return null }
    val byFilament = nozzlesByFilament.mapValues { (id, nozzles) ->
        if (id !in 0 until NozzleMapping.MAX_FILAMENTS || nozzles.isEmpty()) return null
        nozzles.map { convert(it) ?: return null }
    }
    if (byFilament.values.flatten().toSet() != used.toSet() || filamentChangeSequence.any { it !in byFilament }) return null
    return NozzleSliceContext(used, byFilament, filamentChangeSequence, supportDynamicNozzleMap)
}

/**
 * Everything that invalidates a printer's answer. Temperatures and estimates of remaining
 * filament change during idle reports and do not affect the request.
 */
internal data class RackRequest(
    val connectionId: Long,
    val printer: PrinterCapabilities,
    val plate: Int,
    val context: NozzleSliceContext,
    val sources: Map<Int, FilamentSource>,
    val options: PrintOptions,
    val spools: Map<Int, FilamentTray>,
    val nozzles: List<Nozzle>,
) {
    companion object {
        fun of(
            connectionId: Long,
            status: PrinterStatus,
            plate: Int,
            job: JobEstimate,
            sources: Map<Int, FilamentSource>,
            options: PrintOptions,
        ): RackRequest? {
            // A known rack model without its capability bit must stay blocked. Otherwise
            // the session could return NotNeeded just because it has not detected the rack.
            if (!status.capabilities.needsNozzleMapping || plate < 1) return null
            val context = job.nozzleGrouping?.sliceContext() ?: return null
            val filaments = SendRules.filaments(job, status.isDualNozzle)
            if (sources.keys != context.nozzlesByFilament.keys || sources.keys != filaments.map { it.index }.toSet()) return null
            if (!context.supportDynamicNozzleMap && status.isDualNozzle) {
                // A right-extruder filament cannot acquire a left-only exemption through
                // an inconsistent plate record.
                for (filament in job.filaments) {
                    val nozzles = context.nozzlesByFilament[filament.index] ?: continue
                    if (nozzles.any { it.extruderId != filament.extruder - 1 }) return null
                }
            }
            val spools = sources.mapValues { (_, source) ->
                status.tray(source.amsId, source.slotId)?.copy(remaining = -1) ?: return null
            }
            return RackRequest(
                connectionId, status.capabilities, plate, context, sources.toMap(), options, spools,
                status.nozzles.map { it.copy(temperature = null, targetTemperature = null) },
            )
        }
    }
}

/** Bound to one connection, plate and set of spools. Never accept a caller-supplied raw table. */
class RackConfirmation internal constructor(
    internal val request: RackRequest,
    internal val result: NozzleMappingResult,
) {
    internal val mapping = (result as? NozzleMappingResult.Mapped)?.mapping

    internal fun approved(): Boolean {
        val version = NozzleMapping.versionFor(request.printer, request.context)
        if (version == null) return result === NozzleMappingResult.NotNeeded
        val answer = (result as? NozzleMappingResult.Mapped)?.answer ?: return false
        if (answer.result != "success" || answer.errno != 0 || answer.notSigned ||
            (answer.errorCode ?: 0L) != 0L || answer.version != version.wireValue
        ) return false
        val table = mapping ?: return false
        if (table.any { it !in -1..1 && it !in 16..31 }) return false
        val indices = when (version) {
            NozzleMappingVersion.V0 -> request.sources.keys
            NozzleMappingVersion.V1 -> request.context.usedLogicNozzles.map { it.groupId }
        }
        // -1 is allowed only for unused entries. PrintJob sends at most 32 entries.
        return indices.all { index -> (table.getOrNull(index) ?: -1) >= 0 }
    }
}
