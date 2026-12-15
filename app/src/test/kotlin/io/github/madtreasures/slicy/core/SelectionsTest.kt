package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.FilamentChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionsTest {
    @Test
    fun whatIsSavedComesBackUnchanged() {
        val selections = Selections(
            printer = "Bambu Lab H2D 0.4 nozzle",
            process = "0.20mm Standard @BBL H2D",
            bedType = "Textured PEI Plate",
            nozzleTypes = mapOf(1 to "Standard", 2 to "High Flow"),
            filaments = listOf(
                FilamentChoice("Bambu PLA Basic @BBL H2D", "#FF0000", 1),
                FilamentChoice("Bambu PETG HF @BBL H2D 0.4 nozzle", "#00FF00", 2),
            ),
            processOverrides = mapOf("sparse_infill_density" to "25%", "brim_type" to "outer_only", "text" to "a \"quoted\" \\ value\nwith a line break"),
            filamentOverrides = listOf(mapOf("nozzle_temperature" to "225,225"), emptyMap()),
        )
        assertEquals(selections, Selections.fromJson(selections.toJson()))
        assertEquals(Selections(), Selections.fromJson(Selections().toJson()))
    }

    @Test
    fun unreadableTextGivesTheDefaults() {
        for (text in listOf(null, "", "   ", "garbage", "[1,2]", "{", "{\"printer\":{}}", "\"text\"", "null")) {
            assertEquals(text, Selections(), Selections.fromJson(text))
        }
    }

    @Test
    fun partsThatCannotBeReadAreLeftOut() {
        val text = """
            {"printer":5,"process":null,"bed_type":["x"],
             "nozzle_types":{"1":"Standard","left":"High Flow","2":{}},
             "filaments":[{"preset":""},{"color":"#fff"},7,{"preset":"X"},{"preset":"Y","color":"#112233","extruder":"2"},{"preset":"Z","extruder":2.5}],
             "process_overrides":{"a":"1","b":null,"c":{"d":1},"e":2},
             "filament_overrides":[{"k":"v"},5,{}]}
        """.trimIndent()
        val read = Selections.fromJson(text)
        assertEquals("5", read.printer)
        assertEquals("", read.process)
        assertEquals("", read.bedType)
        assertEquals(mapOf(1 to "Standard"), read.nozzleTypes)
        assertEquals(
            listOf(FilamentChoice("X", "#FFFFFF", 1), FilamentChoice("Y", "#112233", 2), FilamentChoice("Z", "#FFFFFF", 1)),
            read.filaments,
        )
        assertEquals(mapOf("a" to "1", "e" to "2"), read.processOverrides)
        assertEquals(listOf(mapOf("k" to "v"), emptyMap(), emptyMap()), read.filamentOverrides)
    }
}
