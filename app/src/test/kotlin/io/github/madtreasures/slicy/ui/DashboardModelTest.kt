package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.core.PrintersState
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.core.history.JobOutcome
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.HmsEntry
import io.github.madtreasures.slicy.printerlink.LinkProblem
import io.github.madtreasures.slicy.printerlink.LinkState
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import io.github.madtreasures.slicy.printerlink.StorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the printer's page shows for what the printer reports. */
class DashboardModelTest {
    private val printer = SavedPrinter(id = "a", name = "H2D", ip = "192.168.1.50", serial = "S1", accessCode = "")

    private fun tray(ams: Int, slot: Int, name: String, loaded: Boolean = true) = FilamentTray(ams, slot, loaded, "PLA", "", name, "#FFFFFF", -1)

    private fun nozzle(id: Int, temperature: Int?, ams: Int? = null, slot: Int? = null) = Nozzle(id, 0.4, "", "Standard", temperature, null, ams, slot)

    private val status = PrinterStatus(
        gcodeState = "RUNNING",
        percent = 68,
        remainingMinutes = 42,
        layer = 340,
        totalLayers = 500,
        jobName = " Polarwolf ",
        bedTemperature = 55,
        chamberTemperature = 38,
        nozzles = listOf(nozzle(NOZZLE_RIGHT, 220, 0, 1), nozzle(NOZZLE_LEFT, 45, 128, 0)),
        activeNozzleId = NOZZLE_RIGHT,
        amsUnits = listOf(
            AmsUnit(0, 1, NOZZLE_RIGHT, null, listOf(tray(0, 0, "PLA Basic"), tray(0, 1, "PLA Silk"))),
            AmsUnit(128, 4, NOZZLE_LEFT, null, listOf(tray(128, 0, "PETG HF"))),
        ),
        externalSpools = listOf(tray(EXTERNAL_SPOOL_RIGHT, 0, "", loaded = false)),
        storage = StorageState.NORMAL,
        acceptsLanCommands = true,
    )

    private fun model(status: PrinterStatus, link: LinkState? = LinkState.Online) =
        dashboardModel(PrintersState(loaded = true, printers = listOf(printer), activeId = "a", link = link, status = status))

    @Test
    fun aConfirmedFailureRemainsAFailureAfterOnlyTheStaleMessageIsLeft() {
        val echo = HmsEntry(0x0500_0300, 0x0001_400E)
        val end = status.copy(gcodeState = "FAILED", hms = listOf(echo))
        val state = PrintersState(true, listOf(printer), printer.id, LinkState.Online, end)
        assertTrue(dashboardModel(state).cancelled)
        assertFalse(dashboardModel(state, JobOutcome.FAILED).cancelled)
        assertTrue(dashboardModel(state.copy(status = end.copy(hms = emptyList())), JobOutcome.CANCELLED).cancelled)
        assertFalse(dashboardModel(state.copy(status = status), JobOutcome.CANCELLED).cancelled)
    }

    @Test
    fun beforeThereIsAPrinter() {
        assertEquals(DashboardPhase.LOADING, dashboardModel(PrintersState()).phase)
        assertEquals(DashboardPhase.NO_PRINTER, dashboardModel(PrintersState(loaded = true)).phase)
        // a printer that is not the one in use does not count
        assertEquals(DashboardPhase.NO_PRINTER, dashboardModel(PrintersState(loaded = true, printers = listOf(printer), activeId = "other")).phase)
    }

    @Test
    fun withoutAConnectionNothingOfAnOldReportIsShown() {
        val states = mapOf(
            null to DashboardPhase.DISCONNECTED,
            LinkState.Closed to DashboardPhase.DISCONNECTED,
            LinkState.Connecting to DashboardPhase.CONNECTING,
            LinkState.Offline(LinkProblem.UNREACHABLE, "", null, true) to DashboardPhase.OFFLINE,
        )
        for ((link, phase) in states) {
            val model = model(status, link)
            assertEquals(phase, model.phase)
            assertFalse(model.online)
            assertFalse(model.busy)
            assertNull(model.percent)
            assertFalse(model.showProgress)
            assertFalse(model.canPause || model.canResume || model.canStop)
            assertEquals("", model.jobName)
            assertTrue(model.nozzles.isEmpty())
        }
    }

    @Test
    fun aRunningPrint() {
        val model = model(status)
        assertEquals(DashboardPhase.PRINTING, model.phase)
        assertTrue(model.online && model.busy)
        assertEquals("Polarwolf", model.jobName)
        assertEquals(68, model.percent)
        assertTrue(model.showProgress)
        assertEquals(0.68f, model.progress!!, 0.0001f)
        assertEquals(340, model.layer)
        assertEquals(500, model.totalLayers)
        assertEquals(42, model.remainingMinutes)
        assertTrue(model.canPause)
        assertFalse(model.canResume)
        assertTrue(model.canStop)
        // the left nozzle comes first, as on the printer
        assertEquals(listOf(NozzleReading(1, 45), NozzleReading(2, 220)), model.nozzles)
        assertEquals(55, model.bedTemperature)
        assertEquals(38, model.chamberTemperature)
        assertNull("the printer's report has no fan speed", model.fanPercent)
        assertEquals("the spool of the nozzle that prints", "PLA Silk", model.activeTray?.name)
        assertFalse(model.developerModeOff)
        assertTrue(model.messages.isEmpty())
    }

    @Test
    fun theSpoolInUse() {
        // the other nozzle prints
        assertEquals("PETG HF", model(status.copy(activeNozzleId = NOZZLE_LEFT)).activeTray?.name)
        // the printer does not say which nozzle prints: with two nozzles there is no telling
        assertNull(model(status.copy(activeNozzleId = null)).activeTray)
        // with one nozzle there is no question
        val single = status.copy(activeNozzleId = null, nozzles = listOf(nozzle(NOZZLE_RIGHT, 220, 0, 0)))
        assertEquals("PLA Basic", model(single).activeTray?.name)
        // nothing loaded, or a spool that the printer knows nothing about
        assertNull(model(status.copy(nozzles = listOf(nozzle(NOZZLE_RIGHT, 220)))).activeTray)
        assertNull(model(status.copy(nozzles = listOf(nozzle(NOZZLE_RIGHT, 220, EXTERNAL_SPOOL_RIGHT, 0)))).activeTray)
        assertNull(model(status.copy(nozzles = listOf(nozzle(NOZZLE_RIGHT, 220, 3, 3)))).activeTray)
        // a printer that does nothing prints from no spool
        assertNull(model(status.copy(gcodeState = "IDLE")).activeTray)
    }

    @Test
    fun pausedPreparingAndTheEndOfAJob() {
        val paused = model(status.copy(gcodeState = "PAUSE"))
        assertEquals(DashboardPhase.PAUSED, paused.phase)
        assertEquals(68, paused.percent)
        assertFalse(paused.canPause)
        assertTrue(paused.canResume && paused.canStop && paused.busy)

        // while the file is prepared, the percentage of the last job says nothing
        for (state in listOf("PREPARE", "SLICING")) {
            val preparing = model(status.copy(gcodeState = state))
            assertEquals(DashboardPhase.PREPARING, preparing.phase)
            assertNull(preparing.percent)
            assertTrue(preparing.showProgress)
            assertNull("the bar moves without a value", preparing.progress)
            assertEquals(0, preparing.totalLayers)
            assertEquals(0, preparing.remainingMinutes)
            assertEquals("Polarwolf", preparing.jobName)
            assertFalse(preparing.canPause || preparing.canResume)
            assertTrue(preparing.canStop)
        }

        val finished = model(status.copy(gcodeState = "FINISH", percent = 97, layer = 600))
        assertEquals(DashboardPhase.FINISHED, finished.phase)
        assertEquals("a finished job is complete, whatever the last report said", 100, finished.percent)
        assertEquals(1f, finished.progress!!, 0f)
        assertEquals("never more layers than there are", 500, finished.layer)
        assertEquals(0, finished.remainingMinutes)
        assertFalse(finished.busy || finished.canPause || finished.canResume || finished.canStop)
        assertEquals("Polarwolf", finished.jobName)

        val failed = model(status.copy(gcodeState = "FAILED"))
        assertEquals(DashboardPhase.FAILED, failed.phase)
        assertNull(failed.percent)
        assertFalse(failed.showProgress)
        assertEquals("Polarwolf", failed.jobName)
        assertFalse(failed.canStop)
    }

    @Test
    fun idleWaitingAndStatesWithoutAName() {
        val idle = model(status.copy(gcodeState = "IDLE"))
        assertEquals(DashboardPhase.IDLE, idle.phase)
        assertTrue(idle.online)
        assertEquals("the name of the last job is not the name of a job", "", idle.jobName)
        assertNull(idle.percent)
        assertFalse(idle.showProgress || idle.canStop)
        assertEquals(0, idle.totalLayers)
        assertEquals(2, idle.nozzles.size)

        val waiting = model(PrinterStatus())
        assertEquals(DashboardPhase.WAITING, waiting.phase)
        assertTrue(waiting.online)
        assertFalse(waiting.busy)
        assertTrue(waiting.nozzles.isEmpty())
        assertNull(waiting.bedTemperature)

        assertEquals(DashboardPhase.OTHER, model(status.copy(gcodeState = "CALIBRATING")).phase)
    }

    @Test
    fun whatThePrinterComplainsAbout() {
        val troubled = status.copy(
            acceptsLanCommands = false,
            storage = StorageState.NONE,
            printError = 0x05004003L,
            // the second message only says that a command was not signed: the page has its own line for that
            hms = listOf(HmsEntry(0x03000100L, 0x00010001L), HmsEntry(0x05000500L, 0x00010007L)),
        )
        val model = model(troubled)
        assertTrue(model.developerModeOff)
        assertEquals(StorageState.NONE, model.storage)
        assertEquals(listOf("0300-0100-0001-0001", "0500-4003"), model.messages)
        // not knowing is not a complaint
        assertFalse(model(status.copy(acceptsLanCommands = null)).developerModeOff)
    }

    @Test
    fun errorCodesAreWrittenAsThePrinterWritesThem() {
        assertEquals("0500-4003", errorCode(0x05004003L))
        assertEquals("0000-0001", errorCode(1L))
        assertEquals("FFFF-FFFF", errorCode(-1L))
    }
}
