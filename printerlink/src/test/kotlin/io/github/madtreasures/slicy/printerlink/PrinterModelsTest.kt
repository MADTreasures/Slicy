package io.github.madtreasures.slicy.printerlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterModelsTest {
    // model code to product name: the 16 printers of the slicer profiles
    private val profiles = listOf(
        "BL-P001" to "Bambu Lab X1 Carbon",
        "BL-P002" to "Bambu Lab X1",
        "C13" to "Bambu Lab X1E",
        "C11" to "Bambu Lab P1P",
        "C12" to "Bambu Lab P1S",
        "N1" to "Bambu Lab A1 mini",
        "N2S" to "Bambu Lab A1",
        "O1D" to "Bambu Lab H2D",
        "O1E" to "Bambu Lab H2D Pro",
        "O1S" to "Bambu Lab H2S",
        "N7" to "Bambu Lab P2S",
        "O1C2" to "Bambu Lab H2C",
        "N6" to "Bambu Lab X2D",
        "N9" to "Bambu Lab A2L",
        "N10" to "Bambu Lab H3C",
        "N11" to "Bambu Lab P3C",
    )

    @Test
    fun everyPrinterOfTheProfilesIsKnown() {
        for ((code, name) in profiles) {
            val model = PrinterModels.find(code)
            assertTrue("no model for $code", model != null)
            assertEquals(code, model!!.code)
            assertEquals(name, model.name)
            assertTrue(model.known)
            assertTrue("series of $code", model.series != PrinterSeries.UNKNOWN)
            assertTrue("storage of $code", model.storage != StorageKind.UNKNOWN)
            assertTrue("camera of $code", model.camera == CameraKind.RTSPS || model.camera == CameraKind.JPEG_STREAM)
            assertEquals(3, model.serialPrefix.length)
            assertEquals(name, PrinterModels.displayName(code))
            assertSame(model, PrinterModels.byCode(code))
            assertSame(model, PrinterModels.byProductName(name))
        }
        assertEquals(16, profiles.map { PrinterModels.find(it.first) }.toSet().size)
    }

    @Test
    fun seriesOfEveryModel() {
        val series = profiles.associate { (code, _) -> code to PrinterModels.byCode(code).series }
        assertEquals(
            mapOf(
                "BL-P001" to PrinterSeries.X1, "BL-P002" to PrinterSeries.X1, "C13" to PrinterSeries.X1,
                "C11" to PrinterSeries.P1, "C12" to PrinterSeries.P1,
                "N1" to PrinterSeries.A1, "N2S" to PrinterSeries.A1,
                "O1D" to PrinterSeries.H2, "O1E" to PrinterSeries.H2, "O1S" to PrinterSeries.H2, "O1C2" to PrinterSeries.H2,
                "N7" to PrinterSeries.P2, "N6" to PrinterSeries.X2, "N9" to PrinterSeries.A2,
                "N10" to PrinterSeries.H3, "N11" to PrinterSeries.P3,
            ),
            series,
        )
    }

    @Test
    fun nozzlesAndRacks() {
        fun twoNozzles(code: String) = PrinterModels.byCode(code).nozzleCount == 2
        assertEquals(setOf("O1D", "O1E", "O1C2", "N6"), profiles.map { it.first }.filter { twoNozzles(it) }.toSet())
        assertEquals(setOf("O1C2", "N10", "N11"), profiles.map { it.first }.filter { PrinterModels.byCode(it).nozzleRack }.toSet())
        // the two rack printers with one extruder still print with one nozzle at a time
        assertEquals(1, PrinterModels.byCode("N10").nozzleCount)
        assertEquals(1, PrinterModels.byCode("N11").nozzleCount)
        assertTrue(PrinterCapabilities.of(PrinterModels.byCode("O1D")).isDualNozzle)
        assertFalse(PrinterCapabilities.of(PrinterModels.byCode("N10")).isDualNozzle)
    }

    @Test
    fun storageAndCameraByFamily() {
        val sdCard = profiles.map { it.first }.filter { PrinterModels.byCode(it).storage == StorageKind.SD_CARD }.toSet()
        assertEquals(setOf("BL-P001", "BL-P002", "C13", "C11", "C12", "N1", "N2S", "N9"), sdCard)
        val pictures = profiles.map { it.first }.filter { PrinterModels.byCode(it).camera == CameraKind.JPEG_STREAM }.toSet()
        assertEquals(setOf("C11", "C12", "N1", "N2S", "N9"), pictures)
        for ((code, _) in profiles) {
            val model = PrinterModels.byCode(code)
            assertEquals(PrintJob.UrlStyle.HOST_STYLE, model.urlStyle)
            assertEquals("/", model.uploadDirectory)
        }
    }

    @Test
    fun calibrationChoices() {
        val firstGeneration = setOf("BL-P001", "BL-P002", "C13", "C11", "C12", "N1", "N2S")
        for ((code, _) in profiles) {
            val model = PrinterModels.byCode(code)
            val old = code in firstGeneration
            assertEquals(code, if (old) CalibrationChoice.ON_OFF else CalibrationChoice.ON_OFF_AUTO, model.bedLeveling)
            assertEquals(code, if (old) 1 else 2, model.amsMappingVersion)
            val flow = when {
                model.series == PrinterSeries.P1 -> CalibrationChoice.NONE
                old -> CalibrationChoice.ON_OFF
                else -> CalibrationChoice.ON_OFF_AUTO
            }
            assertEquals(code, flow, model.flowCalibration)
        }
        val nozzleOffset = profiles.map { it.first }.filter { PrinterModels.byCode(it).nozzleOffsetCalibration }.toSet()
        assertEquals(setOf("O1D", "O1E", "O1C2", "N6", "N10", "N11"), nozzleOffset)
    }

    @Test
    fun chamberAndFans() {
        // The P1S description has "support_chamber": true but "support_chamber_temp_display":
        // false (C12.json), which Bambu Studio follows: it shows no chamber temperature for it.
        val noChamberSensor = profiles.map { it.first }.filter { !PrinterModels.byCode(it).chamberSensor }.toSet()
        assertEquals(setOf("C11", "C12", "N1", "N2S", "N9"), noChamberSensor)
        val openFrame = profiles.map { it.first }.filter { !PrinterModels.byCode(it).auxFan }.toSet()
        assertEquals(setOf("N1", "N2S", "N9"), openFrame)
        assertEquals(openFrame, profiles.map { it.first }.filter { !PrinterModels.byCode(it).chamberFan }.toSet())
    }

    @Test
    fun otherSpellingsOfCodesAndNames() {
        assertEquals("O1D", PrinterModels.find("o1d")!!.code)
        assertEquals("BL-P001", PrinterModels.find(" bl-p001 ")!!.code)
        // the second description of the H2C, and codes seen by community software
        assertEquals("Bambu Lab H2C", PrinterModels.find("O1C")!!.name)
        assertEquals("O1E", PrinterModels.find("O2D")!!.code)
        assertEquals("N2S", PrinterModels.find("A11")!!.code)
        assertEquals("N1", PrinterModels.find("A12")!!.code)
        // the "printer_type" of the two X1 descriptions, which these printers announce instead of
        // their code (BL-P001.json, BL-P002.json; Bambu Studio maps them back)
        assertEquals("BL-P001", PrinterModels.find("3DPrinter-X1-Carbon")!!.code)
        assertEquals("BL-P002", PrinterModels.find("3DPrinter-X1")!!.code)
        assertEquals("Bambu Lab X1 Carbon", PrinterModels.displayName("3DPrinter-X1-Carbon"))
        assertEquals("Bambu Lab X1", PrinterModels.displayName("3DPrinter-X1"))
        assertNull(PrinterModels.find("3DPrinter-X1E"))
        // names as the printers report them in "product_name"
        assertEquals("BL-P001", PrinterModels.byProductName("Bambu Lab X1-Carbon")!!.code)
        assertEquals("BL-P001", PrinterModels.byProductName("X1C")!!.code)
        assertEquals("BL-P002", PrinterModels.byProductName("Bambu Lab X1")!!.code)
        assertEquals("N1", PrinterModels.byProductName("Bambu Lab A1 Mini")!!.code)
        assertEquals("N2S", PrinterModels.byProductName("A1")!!.code)
        assertEquals("O1E", PrinterModels.byProductName("Bambu Lab H2D Pro")!!.code)
        assertEquals("O1C2", PrinterModels.byProductName("Bambu Lab H2C")!!.code)
        assertNull(PrinterModels.byProductName("AMS 2 Pro (1)"))
        assertNull(PrinterModels.byProductName(""))
        assertNull(PrinterModels.byProductName(null))
    }

    @Test
    fun serialNumbersTellTheModel() {
        assertEquals("O1D", PrinterModels.bySerial(TestData.SERIAL)!!.code)
        assertEquals("BL-P001", PrinterModels.bySerial("00M09A000000000")!!.code)
        assertEquals("C12", PrinterModels.bySerial("01p00a000000000")!!.code)
        assertEquals("N2S", PrinterModels.bySerial("039XXXXXXXXXXXX")!!.code)
        assertEquals("N10", PrinterModels.bySerial("32X000000000000")!!.code)
        assertEquals("Bambu Lab H2C", PrinterModels.bySerial("31B000000000000")!!.name)
        assertNull(PrinterModels.bySerial("ZZZ000000000000"))
        assertNull(PrinterModels.bySerial("09"))
        assertNull(PrinterModels.bySerial(null))
        // every prefix leads back to its own model
        for (model in PrinterModels.all) assertEquals(model.name, PrinterModels.bySerial(model.serialPrefix + "0000000000")!!.name)
    }

    @Test
    fun announcedCodeAndSerialNumberTogether() {
        // a known code wins
        assertEquals("N7", PrinterModels.resolve("N7", "01P00A000000000").code)
        assertEquals("BL-P001", PrinterModels.resolve("3DPrinter-X1-Carbon", "ZZZ00A000000000").code)
        // a code that is not in the table does not hide what the serial number tells
        assertEquals("BL-P001", PrinterModels.resolve("Q9Z", "00M00A000000000").code)
        assertEquals("C12", PrinterModels.resolve("", "01P00A000000000").code)
        assertEquals("C12", PrinterModels.resolve(null, "01P00A000000000").code)
        // neither is known: the code as it is, cleaned like a displayed name
        val unknown = PrinterModels.resolve("Q9Z\r\n", "ZZZ00A000000000")
        assertFalse(unknown.known)
        assertEquals("Q9Z", unknown.code)
        assertEquals("", PrinterModels.resolve(null, null).code)
        assertFalse(PrinterModels.resolve(null, null).known)
    }

    @Test
    fun unknownModelsGetGenericDefaults() {
        assertNull(PrinterModels.find("Q9Z"))
        assertNull(PrinterModels.find(""))
        assertNull(PrinterModels.find(null))
        val model = PrinterModels.byCode("Q9Z")
        assertFalse(model.known)
        assertEquals("Q9Z", model.code)
        assertEquals("Bambu Lab Q9Z", model.name)
        assertEquals(PrinterSeries.UNKNOWN, model.series)
        assertEquals(1, model.nozzleCount)
        assertFalse(model.nozzleRack)
        assertEquals(StorageKind.UNKNOWN, model.storage)
        assertEquals(CameraKind.UNKNOWN, model.camera)
        assertEquals(2, model.amsMappingVersion)
        assertEquals(CalibrationChoice.ON_OFF_AUTO, model.bedLeveling)
        assertFalse(model.nozzleOffsetCalibration)
        assertEquals(PrintJob.UrlStyle.HOST_STYLE, model.urlStyle)
        // the code is shown as it is, without anything that could break a line of the screen
        assertEquals("Q9Z", PrinterModels.displayName("Q9Z"))
        assertEquals("AB", PrinterModels.displayName("A\r\nB"))
        assertEquals(24, PrinterModels.displayName("X".repeat(100)).length)
        assertEquals("", PrinterModels.displayName(null))
        assertEquals("Bambu Lab", PrinterModels.byCode(null).name)
        assertEquals("Bambu Lab", PrinterModels.generic().name)
    }

    @Test
    fun shortNames() {
        assertEquals("H2D", PrinterModels.byCode("O1D").shortName)
        assertEquals("X1 Carbon", PrinterModels.byCode("BL-P001").shortName)
        assertEquals("A1 mini", PrinterModels.byCode("N1").shortName)
        assertEquals("Bambu Lab", PrinterModels.generic().shortName)
    }
}
