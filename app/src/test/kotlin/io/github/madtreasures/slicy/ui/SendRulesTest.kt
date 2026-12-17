package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.SendRules
import io.github.madtreasures.slicy.core.history.JobEstimate
import io.github.madtreasures.slicy.core.history.JobFilamentUse
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.CalibrationChoice
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterCapabilities
import io.github.madtreasures.slicy.printerlink.PrinterModels
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendRulesTest {
    private val pla = JobFilamentUse(0, "PLA Basic", "PLA", "GFA00", "#FFFFFF", 1, 5.0, 2.0)
    private val job = JobEstimate(filaments = listOf(pla), filamentCount = 1, printerModelId = "N1", nozzleDiameter = 0.4)
    private val spool = FilamentTray(EXTERNAL_SPOOL_RIGHT, 0, true, pla.type, pla.id, pla.preset, pla.color, 100)
    private val right = Nozzle(NOZZLE_RIGHT, 0.4, "", "Standard", 20, null, null, null)
    private val single = PrinterStatus(
        gcodeState = "IDLE",
        nozzles = listOf(right),
        externalSpools = listOf(spool),
        capabilities = caps("N1"),
    )
    private val external = mapOf(0 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))

    private fun caps(code: String) = PrinterCapabilities.of(PrinterModels.byCode(code))

    @Test
    fun checksIdsAndAliasesIncludingTheNameOfOlderSlices() {
        assertFalse(SendRules.modelFits(job, "N2S"))
        assertTrue(SendRules.modelFits(job, "A12"))
        assertTrue(SendRules.modelFits(job.copy(printerModelId = "O1D"), "O1D-V2"))
        assertTrue(SendRules.modelFits(job.copy(printerModelId = "O1C2"), "O1C"))
        assertTrue(SendRules.modelFits(job.copy(printerModelId = "BL-P001"), "3DPrinter-X1-Carbon"))
        val named = job.copy(printerModelId = "", printerModelName = "Bambu Lab A1 mini")
        assertTrue(SendRules.modelFits(named, "N1"))
        assertFalse(SendRules.modelFits(named, "N2S"))
        val a1 = single.copy(capabilities = caps("N2S"))
        assertFalse(SendRules.canStart(a1.capabilities, a1, job, external))
        assertFalse(SendRules.canStart(caps("unknown"), single, null, external))
    }

    @Test
    fun aChangeWhileUploadingCanPreventTheStart() {
        for (updated in listOf(
            single.copy(gcodeState = "RUNNING"),
            single.copy(gcodeState = "TRANSITION"),
            single.copy(gcodeState = ""),
            single.copy(storage = StorageState.READ_ONLY),
            single.copy(acceptsLanCommands = false),
            single.copy(capabilities = caps("N2S")),
            single.copy(capabilities = single.capabilities.copy(nozzleRack = true)),
        )) {
            assertFalse(SendRules.canStart(single.capabilities, updated, job, external))
        }
    }

    @Test
    fun aDifferentSpoolInTheSameSlotRequiresConfirmationAgain() {
        fun accepts(tray: FilamentTray) = SendRules.canStart(
            single.capabilities, single.copy(externalSpools = listOf(tray)), job, external, single,
        )
        assertTrue(accepts(spool.copy(remaining = 50)))
        assertFalse(accepts(spool.copy(type = "ABS")))
        assertFalse(accepts(spool.copy(filamentId = "GFA01")))
        assertFalse(accepts(spool.copy(color = "#FF0000")))
    }

    @Test
    fun nozzleOfSingleExtruderAndReachableExternalSpool() {
        val used = SendRules.filaments(job, false)
        assertEquals(NOZZLE_RIGHT, used.single().nozzleId)
        assertTrue(SendRules.canStart(single.capabilities, single, job, external))
        val wrong = single.copy(nozzles = listOf(right.copy(diameter = 0.6)))
        assertEquals(0.6, SendRules.diameterMismatch(job, wrong)!!, 0.0001)
        assertFalse(SendRules.canStart(single.capabilities, wrong, job, external))
        val reportedLeft = single.copy(externalSpools = listOf(spool.copy(amsId = EXTERNAL_SPOOL_LEFT)))
        assertEquals(external, effectiveSources(used, SendRules.forMapping(reportedLeft), emptyMap()))
        assertTrue(SendRules.canStart(single.capabilities, reportedLeft, job, external))
        assertFalse(SendRules.canStart(single.capabilities, single.copy(externalSpools = emptyList()), job, external))
    }

    @Test
    fun onlyTheNozzlesActuallyUsedMatterAndTheX2dCanPrintOnItsLeft() {
        val x2d = job.copy(
            printerModelId = "N6", filamentCount = 2,
            filaments = listOf(pla, pla.copy(index = 1, extruder = 2, usedGrams = 0.0, usedMeters = 0.0)),
        )
        val leftHt = AmsUnit(128, AmsUnit.KIND_AMS_HT, NOZZLE_LEFT, null, listOf(spool.copy(amsId = 128)))
        val status = single.copy(
            capabilities = caps("N6"),
            nozzles = listOf(right.copy(diameter = 0.6), right.copy(id = NOZZLE_LEFT)),
            amsUnits = listOf(leftHt),
        )
        assertNull(SendRules.diameterMismatch(x2d, status))
        val filaments = SendRules.filaments(x2d, true)
        assertEquals(NOZZLE_LEFT, filaments.single().nozzleId)
        val mapped = mapOf(0 to FilamentSource(128, 0))
        assertEquals(mapped, effectiveSources(filaments, status, external))
        assertTrue(SendRules.canStart(status.capabilities, status, x2d, mapped))
        assertFalse(SendRules.canStart(status.capabilities, status, x2d, external))
    }

    @Test
    fun rackMappingIsMandatoryBeforeAnyUploadOrStart() {
        for (model in listOf("O1C2", "O1C", "N10", "N11")) {
            val printer = caps(model)
            assertFalse(SendRules.canStart(printer, single, job.copy(printerModelId = model), external))
            assertFalse(SendRules.canStart(printer, single, null, emptyMap()))
            val incomplete = printer.copy(nozzleRack = false)
            assertFalse(SendRules.canStart(incomplete, single.copy(capabilities = incomplete), null, emptyMap()))
        }
        assertFalse(SendRules.canStart(single.capabilities.copy(nozzleRack = true), single, job, external))
    }

    @Test
    fun availableOptionsAndDefaultWithoutAuto() {
        assertEquals(emptyList<String>(), SendRules.calibrationChoices(caps("C11").flowCalibration))
        assertEquals(listOf("on", "off"), SendRules.calibrationChoices(caps("N1").bedLeveling))
        assertEquals(listOf("auto", "on", "off"), SendRules.calibrationChoices(caps("O1D").flowCalibration))
        assertTrue(SendRules.calibrationChoices(CalibrationChoice.NONE).isEmpty())
    }
}
