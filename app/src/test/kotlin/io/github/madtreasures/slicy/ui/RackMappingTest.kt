package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.RackConfirmation
import io.github.madtreasures.slicy.core.RackRequest
import io.github.madtreasures.slicy.core.SendRules
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobFilamentUse
import io.github.madtreasures.slicy.core.sliceContext
import io.github.madtreasures.slicy.engine.NozzleGrouping
import io.github.madtreasures.slicy.engine.SliceNozzle
import io.github.madtreasures.slicy.printerlink.Calibration
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.LogicNozzle
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.NozzleMappingAnswer
import io.github.madtreasures.slicy.printerlink.NozzleMappingResult
import io.github.madtreasures.slicy.printerlink.NozzleVolumeType
import io.github.madtreasures.slicy.printerlink.PrintOptions
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RackMappingTest {
    private val nozzle = SliceNozzle("0.4", 1, 1, 2)
    private val grouping = NozzleGrouping(listOf(nozzle), mapOf(1 to listOf(nozzle)), listOf(1, 1), false)
    private val pla = JobFilamentUse(1, "PLA Basic", "PLA", "GFA00", "#FFFFFF", 2, 2.0, 1.0)
    private val job = JobEstimate(filaments = listOf(pla), filamentCount = 2, printerModelId = "O1C2", nozzleGrouping = grouping)
    private val spool = FilamentTray(249, 0, true, pla.type, pla.id, pla.preset, pla.color, 100)
    private val options = PrintOptions()
    private val status = PrinterStatus(
        gcodeState = "IDLE",
        nozzles = listOf(Nozzle(NOZZLE_RIGHT, 0.4, "HH01", "High Flow", 25, null, null, null)),
        rackSpools = listOf(spool, spool.copy(amsId = 250)),
        capabilities = PrinterCapabilities.of(PrinterModels.byCode("O1C2")),
    )
    private val sources = mapOf(1 to FilamentSource(249, 0))
    private val request = checkNotNull(RackRequest.of(4L, status, 2, job, sources, options))
    private val answer = NozzleMappingAnswer("12", "success", "", 0, null, "auto", 0, listOf(-1, 16))
    private val confirmation = RackConfirmation(request, NozzleMappingResult.Mapped(answer))

    @Test
    fun preservesEveryEngineFieldAndUsesTheSelectedInlet() {
        val logical = LogicNozzle("0.4", NozzleVolumeType.HIGH_FLOW, 1, 2)
        assertEquals(listOf(logical), request.context.usedLogicNozzles)
        assertEquals(mapOf(1 to listOf(logical)), request.context.nozzlesByFilament)
        assertEquals(listOf(1, 1), request.context.filamentChangeSequence)
        assertFalse(request.context.supportDynamicNozzleMap)
        assertEquals(sources, request.sources)
        assertEquals(sources, effectiveSources(SendRules.filaments(job, true), status, emptyMap()))
        assertTrue(SendRules.trays(status, NOZZLE_LEFT).isEmpty())
        assertTrue(confirmation.approved())
        assertEquals(listOf(-1, 16), confirmation.mapping)
    }

    @Test
    fun missingOrCorruptInputDoesNotBecomeAnExemption() {
        assertNull(grouping.copy(usedLogicNozzles = emptyList()).sliceContext())
        assertNull(grouping.copy(filamentChangeSequence = listOf(0)).sliceContext())
        for (bad in listOf(
            nozzle.copy(diameter = ""), nozzle.copy(volumeType = -1), nozzle.copy(extruderId = 2), nozzle.copy(groupId = 32),
        )) {
            assertNull(grouping.copy(usedLogicNozzles = listOf(bad), nozzlesByFilament = mapOf(1 to listOf(bad))).sliceContext())
        }
        assertNull(RackRequest.of(4L, status, 2, job.copy(nozzleGrouping = null), sources, options))
        assertNull(RackRequest.of(4L, status, 2, job, emptyMap(), options))
        val noBit = status.copy(capabilities = status.capabilities.copy(nozzleRack = false))
        assertNull(RackRequest.of(4L, noBit, 2, job, sources, options))
    }

    @Test
    fun aReplyOnlyAuthorizesTheExactPlateAndConfiguration() {
        fun accepts(
            reported: PrinterStatus = status,
            selected: Int = 2,
            slots: Map<Int, FilamentSource> = sources,
            chosen: PrintOptions = options,
            connection: Long = 4L,
        ) = SendRules.canStart(reported.capabilities, reported, job, slots, status, confirmation, selected, chosen, connection)
        assertTrue(accepts())
        assertTrue(accepts(status.copy(nozzles = listOf(status.nozzles.single().copy(temperature = 45)))))
        assertTrue(accepts(status.copy(rackSpools = listOf(spool.copy(remaining = 92)))))
        assertFalse(accepts(status.copy(rackSpools = listOf(spool.copy(color = "#FF0000")))))
        assertFalse(accepts(status.copy(nozzles = listOf(status.nozzles.single().copy(diameter = 0.6)))))
        assertFalse(accepts(selected = 1))
        assertFalse(accepts(chosen = options.copy(flowCalibration = Calibration.OFF)))
        assertFalse(accepts(slots = mapOf(1 to FilamentSource(250, 0))))
        assertFalse(accepts(connection = 5L))
        assertFalse(SendRules.canStart(status.capabilities, status, job, sources))
    }

    @Test
    fun requiresASuccessfulCompleteAnswerInTheRequestedVersion() {
        for (bad in listOf(
            answer.copy(mapping = listOf(16)), answer.copy(mapping = listOf(-1, -1)),
            answer.copy(mapping = listOf(-1, 255)), answer.copy(version = 1), answer.copy(errno = 4),
            answer.copy(result = "failed"), answer.copy(errorCode = 0x05024007L),
        )) {
            assertFalse(RackConfirmation(request, NozzleMappingResult.Mapped(bad)).approved())
        }
        for (result in listOf(
            NozzleMappingResult.NotNeeded, NozzleMappingResult.NoAnswer, NozzleMappingResult.NoTable(answer),
            NozzleMappingResult.Cancelled, NozzleMappingResult.Failed(answer), NozzleMappingResult.Disconnected,
        )) assertFalse(RackConfirmation(request, result).approved())
        val dynamic = request.copy(context = request.context.copy(supportDynamicNozzleMap = true))
        val v1 = answer.copy(version = 1, mapping = listOf(-1, -1, 18))
        assertTrue(RackConfirmation(dynamic, NozzleMappingResult.Mapped(v1)).approved())
        assertFalse(RackConfirmation(dynamic, NozzleMappingResult.Mapped(v1.copy(mapping = listOf(-1, 18)))).approved())
    }

    @Test
    fun aNonDynamicLeftOnlyPlateNeedsTheSessionsNotNeededResult() {
        val left = nozzle.copy(extruderId = 0)
        val leftGrouping = NozzleGrouping(listOf(left), mapOf(1 to listOf(left)), listOf(1), false)
        assertNull(RackRequest.of(4L, status, 2, job.copy(nozzleGrouping = leftGrouping), sources, options))
        val plan = request.copy(context = leftGrouping.sliceContext()!!)
        assertTrue(RackConfirmation(plan, NozzleMappingResult.NotNeeded).approved())
        assertFalse(RackConfirmation(plan, NozzleMappingResult.NoAnswer).approved())
    }
}
