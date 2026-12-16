package io.github.madtreasures.slicy.printerlink

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun lenientAccessorsAcceptNumbersAndStrings() {
        val o = TestData.parse("""{"a":"12","b":12,"c":"12.7","d":true,"e":"1","f":null,"g":"x","h":-3.9}""")
        assertEquals(12, o.int("a"))
        assertEquals(12, o.int("b"))
        assertEquals(12, o.int("c"))
        assertEquals(12.7, o.double("c")!!, 1e-9)
        assertEquals(true, o.bool("d"))
        assertEquals(true, o.bool("e"))
        assertNull(o.str("f"))
        assertNull(o.int("g"))
        assertNull(o.bool("g"))
        assertEquals(-3, o.int("h"))
        assertNull(o.int("missing"))
    }

    @Test
    fun mergeReplacesValuesAndArraysButMergesObjects() {
        val base = TestData.parse("""{"a":1,"o":{"x":1,"y":{"p":1,"q":2}},"list":[1,2,3],"keep":"k"}""")
        val patch = TestData.parse("""{"a":2,"o":{"y":{"q":3},"z":9},"list":[4],"new":true}""")
        val merged = mergeJson(base, patch)
        assertEquals(TestData.parse("""{"a":2,"o":{"x":1,"y":{"p":1,"q":3},"z":9},"list":[4],"keep":"k","new":true}"""), merged)
        // the inputs are not changed
        assertEquals(1, base.int("a"))
    }

    @Test
    fun mergeReplacesObjectByValueAndValueByObject() {
        val merged = mergeJson(TestData.parse("""{"a":{"x":1},"b":5}"""), TestData.parse("""{"a":7,"b":{"y":2}}"""))
        assertEquals(TestData.parse("""{"a":7,"b":{"y":2}}"""), merged)
    }

    @Test
    fun hexBitsOfLongBitFields() {
        // 60 bit value, as the newer printers send in "fun"
        val value = "4023FF18FFF9CB3"
        assertTrue(hexBit(value, 0))
        assertTrue(hexBit(value, 1))
        assertFalse(hexBit(value, 2))
        assertFalse(hexBit(value, 3))
        assertFalse(hexBit(value, 29))
        assertTrue(hexBit(value, 58))
        assertFalse(hexBit(value, 59))
        assertFalse(hexBit(value, 200))
        assertTrue(hexBit("1AFFF9CFF", 29))
        assertFalse(hexBit("18FFF9CFF", 29))
        assertFalse(hexBit(null, 0))
        assertFalse(hexBit("zz", 0))
        assertEquals(1, hexBits("2001004", 12, 2))
        assertEquals(0, hexBits("2000004", 12, 2))
        assertEquals(3, hexBits("2103", 0, 4))
        assertEquals(1, hexBits("2103", 8, 4))
    }

    // ---- partial status reports ----

    private val fullReport = TestData.parse(
        """{"gcode_state":"RUNNING","mc_percent":10,"nozzle_temper":220,"bed_temper":60,"hms":[{"attr":1,"code":2}],
           "ams":{"ams":[
               {"id":"0","humidity":"4","temp":"25.0","tray":[
                   {"id":"0","tray_type":"PLA","tray_info_idx":"GFA00","tray_color":"FF0000FF","remain":80},
                   {"id":"1","tray_type":"PETG","tray_info_idx":"GFG00","tray_color":"00FF00FF","remain":50}]},
               {"id":"1","humidity":"3","tray":[{"id":"0","tray_type":"ABS","tray_info_idx":"GFB00","tray_color":"0000FFFF"}]}],
             "ams_exist_bits":"3","tray_exist_bits":"13","tray_now":"0"},
           "vt_tray":{"id":"254","tray_type":"TPU","tray_color":"FFFFFFFF"}}""",
    )

    private fun units(report: JsonObject) = report.obj("ams")!!.arr("ams")!!.map { it.asObject()!! }

    @Test
    fun reportThatOnlyNamesWhatChangedKeepsTheRest() {
        val merged = mergeReport(fullReport, TestData.parse("""{"mc_percent":11,"nozzle_temper":221.5,"msg":1}"""))
        assertEquals(11, merged.int("mc_percent"))
        assertEquals(221.5, merged.double("nozzle_temper")!!, 1e-9)
        assertEquals(60, merged.int("bed_temper"))
        assertEquals("RUNNING", merged.str("gcode_state"))
        assertEquals(fullReport["ams"], merged["ams"])
        assertEquals(fullReport["vt_tray"], merged["vt_tray"])
        assertEquals(fullReport["hms"], merged["hms"])
        // the inputs are not changed
        assertEquals(10, fullReport.int("mc_percent"))
    }

    @Test
    fun firstReportIsTakenAsItIs() {
        val empty = TestData.parse("{}")
        assertEquals(fullReport, mergeReport(empty, fullReport))
        assertEquals(fullReport, mergeReport(fullReport, empty))
    }

    @Test
    fun listsAreReplacedAsAWhole() {
        val merged = mergeReport(fullReport, TestData.parse("""{"hms":[]}"""))
        assertTrue(merged.arr("hms")!!.isEmpty())
        assertEquals(2, units(merged).size)
    }

    @Test
    fun filamentSystemFieldsAreMergedByKey() {
        val merged = mergeReport(fullReport, TestData.parse("""{"ams":{"tray_now":"1","tray_exist_bits":"11"}}"""))
        val ams = merged.obj("ams")!!
        assertEquals("1", ams.str("tray_now"))
        assertEquals("11", ams.str("tray_exist_bits"))
        assertEquals("3", ams.str("ams_exist_bits"))
        assertEquals(units(fullReport), units(merged))
    }

    @Test
    fun unitWithoutSlotsKeepsTheSlotsItHad() {
        val merged = mergeReport(fullReport, TestData.parse("""{"ams":{"ams":[{"id":"0","humidity":"5"},{"id":"1","humidity":"2"}]}}"""))
        val first = units(merged)[0]
        assertEquals("5", first.str("humidity"))
        assertEquals("25.0", first.str("temp"))
        assertEquals(units(fullReport)[0]["tray"], first["tray"])
        assertEquals("2", units(merged)[1].str("humidity"))
        assertEquals(units(fullReport)[1]["tray"], units(merged)[1]["tray"])
        assertEquals("3", merged.obj("ams")!!.str("ams_exist_bits"))
    }

    @Test
    fun slotsOfAUnitAreReplacedAsAWhole() {
        val merged = mergeReport(
            fullReport,
            TestData.parse(
                """{"ams":{"ams":[{"id":"0","tray":[
                    {"id":"0","tray_type":"PLA","tray_info_idx":"GFA00","tray_color":"FF0000FF","remain":79},{"id":"1"}]},{"id":"1"}]}}""",
            ),
        )
        val trays = units(merged)[0].arr("tray")!!.map { it.asObject()!! }
        assertEquals(79, trays[0].int("remain"))
        // a slot that comes with nothing but its number is empty: nothing of the old spool is kept
        assertEquals(TestData.parse("""{"id":"1"}"""), trays[1])
        assertEquals("4", units(merged)[0].str("humidity"))
        assertEquals(units(fullReport)[1], units(merged)[1])
    }

    @Test
    fun slotThatIsNoLongerListedIsGone() {
        val merged = mergeReport(fullReport, TestData.parse("""{"ams":{"ams":[{"id":"0","tray":[{"id":"1","state":10}]},{"id":"1"}]}}"""))
        assertEquals(listOf(TestData.parse("""{"id":"1","state":10}""")), units(merged)[0].arr("tray")!!.toList())
    }

    @Test
    fun unitThatIsNoLongerListedIsGone() {
        val merged = mergeReport(fullReport, TestData.parse("""{"ams":{"ams":[{"id":"1"}],"ams_exist_bits":"2"}}"""))
        assertEquals(listOf(units(fullReport)[1]), units(merged))
        assertEquals("2", merged.obj("ams")!!.str("ams_exist_bits"))
        assertTrue(units(mergeReport(fullReport, TestData.parse("""{"ams":{"ams":[]}}"""))).isEmpty())
    }

    @Test
    fun newUnitIsAdded() {
        val merged = mergeReport(
            fullReport,
            TestData.parse("""{"ams":{"ams":[{"id":"0"},{"id":"1"},{"id":"128","info":"2004","tray":[{"id":"0","tray_type":"PA"}]}]}}"""),
        )
        assertEquals(listOf("0", "1", "128"), units(merged).map { it.str("id") })
        assertEquals(units(fullReport)[0], units(merged)[0])
        assertEquals("2004", units(merged)[2].str("info"))
    }

    @Test
    fun unitsAreMatchedByNumberWhateverItsForm() {
        // the same unit once with a text and once with a number as its id
        val merged = mergeReport(fullReport, TestData.parse("""{"ams":{"ams":[{"id":1,"humidity":"1"}]}}"""))
        assertEquals(1, units(merged).size)
        assertEquals("1", units(merged)[0].str("humidity"))
        assertEquals(units(fullReport)[1]["tray"], units(merged)[0]["tray"])
    }

    @Test
    fun externalSpoolIsMergedByKey() {
        val merged = mergeReport(fullReport, TestData.parse("""{"vt_tray":{"tray_type":"","tray_color":"00000000"}}"""))
        assertEquals(TestData.parse("""{"id":"254","tray_type":"","tray_color":"00000000"}"""), merged["vt_tray"])
    }

    private val twoInlets = TestData.parse(
        """{"vir_slot":[{"id":"254","tray_type":"PLA","tray_color":"FF0000FF","remain":10},
                       {"id":"255","tray_type":"TPU","tray_color":"FFFFFFFF","remain":20}]}""",
    )

    private fun inlets(report: JsonObject) = report.arr("vir_slot")!!.map { it.asObject()!! }

    private fun inlet(report: JsonObject, id: String) = inlets(report).single { it.str("id") == id }

    @Test
    fun inletsAreMergedByTheirNumber() {
        // a report that names one inlet keeps the others (Bambu Studio never removes one)
        val merged = mergeReport(twoInlets, TestData.parse("""{"vir_slot":[{"id":"254","tray_type":"PETG","tray_color":"00FF00FF"}]}"""))
        assertEquals(listOf("254", "255"), inlets(merged).mapNotNull { it.str("id") }.sorted())
        assertEquals(inlet(twoInlets, "255"), inlet(merged, "255"))
        // the inlet it names is replaced as a whole: nothing of the old spool is kept
        assertEquals(TestData.parse("""{"id":"254","tray_type":"PETG","tray_color":"00FF00FF"}"""), inlet(merged, "254"))
        // the whole list again: nothing old is left over
        val again = mergeReport(merged, twoInlets)
        assertEquals(inlets(twoInlets).toSet(), inlets(again).toSet())
        assertEquals(2, inlets(again).size)
        // an empty list removes nothing
        assertEquals(inlets(twoInlets).toSet(), inlets(mergeReport(twoInlets, TestData.parse("""{"vir_slot":[]}"""))).toSet())
        // the same inlet with a number as its id
        val numbered = mergeReport(twoInlets, TestData.parse("""{"vir_slot":[{"id":255,"tray_type":""}]}"""))
        assertEquals(2, inlets(numbered).size)
        assertEquals("", inlet(numbered, "255").str("tray_type"))
        // a new inlet is added
        assertEquals(3, inlets(mergeReport(twoInlets, TestData.parse("""{"vir_slot":[{"id":"253"}]}"""))).size)
        // the inputs are not changed
        assertEquals(2, inlets(twoInlets).size)
        assertEquals("PLA", inlet(twoInlets, "254").str("tray_type"))
        // the parsed status sees both spools after a report that named one of them
        val spools = StatusParser.parse(merged).externalSpools
        assertEquals(listOf(EXTERNAL_SPOOL_RIGHT, EXTERNAL_SPOOL_LEFT), spools.map { it.amsId })
        assertEquals("PETG", spools[1].type)
        assertEquals("TPU", spools[0].type)
    }

    @Test
    fun mergedReportsGiveTheSameStatusAsTheFullReport() {
        // the full state, then sent again piece by piece into an empty state
        val pieces = listOf(
            """{"gcode_state":"RUNNING","mc_percent":10}""",
            """{"nozzle_temper":220,"bed_temper":60,"hms":[{"attr":1,"code":2}]}""",
            """{"ams":{"ams":[{"id":"0","humidity":"4","temp":"25.0"},{"id":"1","humidity":"3"}],"ams_exist_bits":"3"}}""",
            """{"ams":{"ams":[{"id":"0","tray":[
                {"id":"0","tray_type":"PLA","tray_info_idx":"GFA00","tray_color":"FF0000FF","remain":80},
                {"id":"1","tray_type":"PETG","tray_info_idx":"GFG00","tray_color":"00FF00FF","remain":50}]},
                {"id":"1","tray":[{"id":"0","tray_type":"ABS","tray_info_idx":"GFB00","tray_color":"0000FFFF"}]}],
                "tray_exist_bits":"13","tray_now":"0"}}""",
            """{"vt_tray":{"id":"254","tray_type":"TPU","tray_color":"FFFFFFFF"}}""",
        )
        var state = TestData.parse("{}")
        for (piece in pieces) state = mergeReport(state, TestData.parse(piece))
        assertEquals(StatusParser.parse(fullReport), StatusParser.parse(state))
    }
}
