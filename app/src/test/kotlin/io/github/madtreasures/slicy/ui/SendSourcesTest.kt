package io.github.madtreasures.slicy.ui

import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentSource
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.JobFilament
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which spool a filament of the job is taken from when the user has (or has not) chosen one. */
class SendSourcesTest {
    private fun tray(ams: Int, slot: Int, type: String, color: String, loaded: Boolean = true) =
        FilamentTray(ams, slot, loaded, type, "", "", color, -1)

    private val status = PrinterStatus(
        nozzles = listOf(Nozzle(NOZZLE_RIGHT, 0.4, "", "Standard", null, null, null, null), Nozzle(NOZZLE_LEFT, 0.4, "", "Standard", null, null, null, null)),
        amsUnits = listOf(
            AmsUnit(0, 1, NOZZLE_RIGHT, null, listOf(tray(0, 0, "PLA", "#FF0000"), tray(0, 1, "PLA", "#0000FF"), tray(0, 2, "", "", loaded = false))),
            AmsUnit(128, 4, NOZZLE_LEFT, null, listOf(tray(128, 0, "PETG", "#FFFFFF"))),
        ),
        externalSpools = listOf(tray(EXTERNAL_SPOOL_RIGHT, 0, "", "", loaded = false)),
    )

    private val blue = JobFilament(0, "PLA", "#1010F0", "", NOZZLE_RIGHT)
    private val white = JobFilament(1, "PETG", "#FFFFFF", "", NOZZLE_LEFT)
    private val abs = JobFilament(2, "ABS", "#000000", "", NOZZLE_RIGHT)

    @Test
    fun withoutAChoiceTheBestMatchIsTaken() {
        assertEquals(
            mapOf(0 to FilamentSource(0, 1), 1 to FilamentSource(128, 0)),
            effectiveSources(listOf(blue, white, abs), status, emptyMap()),
        )
    }

    @Test
    fun theChoiceOfTheUserCounts() {
        val chosen = mapOf(0 to FilamentSource(0, 0), 2 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0))
        assertEquals(
            mapOf(0 to FilamentSource(0, 0), 1 to FilamentSource(128, 0), 2 to FilamentSource(EXTERNAL_SPOOL_RIGHT, 0)),
            effectiveSources(listOf(blue, white, abs), status, chosen),
        )
    }

    @Test
    fun aChoiceThatTheNozzleCannotReachIsForgotten() {
        // the spool belongs to the other nozzle, or is gone
        for (stale in listOf(FilamentSource(128, 0), FilamentSource(3, 3))) {
            assertEquals(mapOf(0 to FilamentSource(0, 1)), effectiveSources(listOf(blue), status, mapOf(0 to stale)))
        }
        assertEquals(emptyMap<Int, FilamentSource>(), effectiveSources(listOf(abs), status, mapOf(2 to FilamentSource(128, 0))))
    }
}
