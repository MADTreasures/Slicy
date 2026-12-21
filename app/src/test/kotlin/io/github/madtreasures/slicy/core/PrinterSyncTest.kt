package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.Catalog
import io.github.madtreasures.slicy.engine.ExtruderInfo
import io.github.madtreasures.slicy.engine.FilamentChoice
import io.github.madtreasures.slicy.engine.FilamentPreset
import io.github.madtreasures.slicy.engine.PrinterPreset
import io.github.madtreasures.slicy.printerlink.AmsUnit
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_LEFT
import io.github.madtreasures.slicy.printerlink.EXTERNAL_SPOOL_RIGHT
import io.github.madtreasures.slicy.printerlink.FilamentTray
import io.github.madtreasures.slicy.printerlink.NOZZLE_LEFT
import io.github.madtreasures.slicy.printerlink.NOZZLE_RIGHT
import io.github.madtreasures.slicy.printerlink.Nozzle
import io.github.madtreasures.slicy.printerlink.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterSyncTest {
    private fun preset(name: String, type: String, vendor: String, id: String) =
        FilamentPreset(name = name, label = name, type = type, vendor = vendor, id = id, isSupport = false, tempMin = 190, tempMax = 240)

    private val nozzleKinds = listOf("Standard", "High Flow")

    private val h2d = Catalog.EMPTY.copy(
        printers = listOf(
            PrinterPreset("Bambu Lab H2D 0.4 nozzle", "Bambu Lab H2D", "0.4"),
            PrinterPreset("Bambu Lab H2D 0.6 nozzle", "Bambu Lab H2D", "0.6"),
        ),
        printer = "Bambu Lab H2D 0.4 nozzle",
        filaments = listOf(
            preset("Bambu PLA Basic @BBL H2D", "PLA", "Bambu Lab", "GFA00"),
            preset("Generic PLA @BBL H2D", "PLA", "Generic", "GFL99"),
            preset("Bambu PETG HF @BBL H2D", "PETG", "Bambu Lab", "GFG02"),
        ),
        extruders = listOf(ExtruderInfo(1, 0.4, "Standard", nozzleKinds), ExtruderInfo(2, 0.4, "Standard", nozzleKinds)),
        mainExtruder = 2,
    )

    private fun tray(ams: Int, slot: Int, type: String, id: String = "", color: String? = "#FF0000", loaded: Boolean = true) =
        FilamentTray(ams, slot, loaded, type, id, "", color, -1)

    private fun nozzle(id: Int, diameter: Double?, kind: String) = Nozzle(id, diameter, "", kind, null, null, null, null)

    @Test
    fun theProfileOfASpoolIsFoundByItsIdOrItsMaterial() {
        assertEquals("Bambu PLA Basic @BBL H2D", PrinterSync.presetFor(tray(0, 0, "PLA", "GFA00"), h2d)?.name)
        assertEquals("Generic PLA @BBL H2D", PrinterSync.presetFor(tray(0, 0, " pla ", "GFA99"), h2d)?.name)
        assertEquals("Bambu PETG HF @BBL H2D", PrinterSync.presetFor(tray(0, 0, "PETG"), h2d)?.name)
        assertNull(PrinterSync.presetFor(tray(0, 0, "ABS"), h2d))
    }

    @Test
    fun loadedSpoolsBecomeTheFilamentsOfTheSlicer() {
        val status = PrinterStatus(
            amsUnits = listOf(
                AmsUnit(0, 1, NOZZLE_RIGHT, 2, listOf(tray(0, 0, "PLA", "GFA00"), tray(0, 1, "", loaded = false), tray(0, 2, "ABS"))),
                AmsUnit(128, 4, NOZZLE_LEFT, 1, listOf(tray(128, 0, "PETG", "GFG02", color = null))),
            ),
            externalSpools = listOf(tray(EXTERNAL_SPOOL_LEFT, 0, "PLA", color = "#0000FF"), tray(EXTERNAL_SPOOL_RIGHT, 0, "PLA", loaded = false)),
        )
        assertEquals(
            listOf(
                FilamentChoice("Bambu PLA Basic @BBL H2D", "#FF0000", 2),
                FilamentChoice("Bambu PETG HF @BBL H2D", "#FFFFFF", 1),
                FilamentChoice("Generic PLA @BBL H2D", "#0000FF", 1),
            ),
            PrinterSync.filaments(status, h2d),
        )
    }

    @Test
    fun aPrinterWithOneNozzleUsesTheOnlyOne() {
        val single = h2d.copy(extruders = listOf(ExtruderInfo(1, 0.4, "Standard", nozzleKinds)), mainExtruder = 1)
        val status = PrinterStatus(amsUnits = listOf(AmsUnit(0, 1, null, null, listOf(tray(0, 0, "PLA", "GFA00")))))
        assertEquals(listOf(FilamentChoice("Bambu PLA Basic @BBL H2D", "#FF0000", 1)), PrinterSync.filaments(status, single))
    }

    @Test
    fun theNozzlesOfThePrinterAreComparedWithTheSlicer() {
        assertNull(PrinterSync.nozzles(PrinterStatus(), h2d))

        val same = PrinterSync.nozzles(PrinterStatus(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.4, "Standard"), nozzle(NOZZLE_LEFT, 0.4, "Standard"))), h2d)!!
        assertEquals("Bambu Lab H2D 0.4 nozzle", same.printerPreset)
        assertEquals(mapOf(2 to "Standard", 1 to "Standard"), same.nozzleTypes)
        assertFalse(same.differs)
        assertEquals("0.4 mm Standard", same.description[1])

        val otherKind = PrinterSync.nozzles(PrinterStatus(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.4, "High Flow"), nozzle(NOZZLE_LEFT, 0.4, "Standard"))), h2d)!!
        assertEquals(mapOf(2 to "High Flow", 1 to "Standard"), otherKind.nozzleTypes)
        assertTrue(otherKind.differs)

        val otherSize = PrinterSync.nozzles(PrinterStatus(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.6, "Standard"), nozzle(NOZZLE_LEFT, 0.6, "Standard"))), h2d)!!
        assertEquals("Bambu Lab H2D 0.6 nozzle", otherSize.printerPreset)
        assertTrue(otherSize.differs)

        // two sizes at once: there is no profile for that, the user has to decide
        val mixed = PrinterSync.nozzles(PrinterStatus(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.4, ""), nozzle(NOZZLE_LEFT, 0.6, "Tungsten"))), h2d)!!
        assertNull(mixed.printerPreset)
        assertTrue(mixed.nozzleTypes.isEmpty())
        assertFalse(mixed.differs)
        assertEquals("0.6 mm Tungsten", mixed.description[1])
        assertEquals("0.4 mm", mixed.description[2])
    }

    /**
     * The kinds that the catalog lists are those of the nozzle size that is selected: a 0.2 mm nozzle comes as
     * Standard only. A printer with 0.4 mm high flow hotends is taken over from there together with its kind.
     */
    @Test
    fun theKindOfNozzleComesAlongWithAnotherNozzleSize() {
        val standardOnly = listOf("Standard")
        val fine = h2d.copy(
            printers = listOf(PrinterPreset("Bambu Lab H2D 0.2 nozzle", "Bambu Lab H2D", "0.2")) + h2d.printers,
            printer = "Bambu Lab H2D 0.2 nozzle",
            extruders = listOf(ExtruderInfo(1, 0.2, "Standard", standardOnly), ExtruderInfo(2, 0.2, "Standard", standardOnly)),
        )
        val printer = PrinterSync.nozzles(PrinterStatus(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.4, "High Flow"), nozzle(NOZZLE_LEFT, 0.4, "Standard"))), fine)!!
        assertEquals("Bambu Lab H2D 0.4 nozzle", printer.printerPreset)
        assertEquals(mapOf(2 to "High Flow", 1 to "Standard"), printer.nozzleTypes)
        assertTrue(printer.differs)

        // for the size that is selected the list of the catalog holds
        val sameSize = PrinterSync.nozzles(PrinterStatus(nozzles = listOf(nozzle(NOZZLE_RIGHT, 0.2, "High Flow"), nozzle(NOZZLE_LEFT, 0.2, "Standard"))), fine)!!
        assertEquals("Bambu Lab H2D 0.2 nozzle", sameSize.printerPreset)
        assertEquals(mapOf(1 to "Standard"), sameSize.nozzleTypes)
        assertFalse(sameSize.differs)
    }
}
