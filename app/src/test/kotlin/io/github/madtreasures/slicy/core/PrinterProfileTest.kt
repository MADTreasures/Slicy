package io.github.madtreasures.slicy.core

import io.github.madtreasures.slicy.engine.FilamentChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class PrinterProfileTest {
    @Test
    fun modelAndHotendsSurviveTogetherWithThePlateAndMaterials() {
        val profile = Selections(
            printer = "Bambu Lab A1 mini 0.6 nozzle",
            printerModelId = "N1",
            nozzle = "0.6",
            bedType = "Textured PEI Plate",
            filaments = listOf(FilamentChoice("Bambu PLA Basic @BBL A1M", "#173B84", 1)),
            hotends = listOf(
                HotendChoice("rack", 2, "", "High Flow", 3),
                HotendChoice("rack", 1, "0.4", "High Flow"),
                HotendChoice("rack", 1, "0.6", "Standard"),
                HotendChoice("another", 1, "", count = 4),
            ),
        )
        assertEquals(profile, Selections.fromJson(profile.toJson()))
    }

    @Test
    fun aLegacyProfileKeepsItsNozzleSizeAndTypes() {
        val old = """{"printer":"Bambu Lab H2D 0.6 nozzle","nozzle_types":{"1":"High Flow","2":"Standard"}}"""
        val parsed = Selections.fromJson(old)
        assertEquals("Bambu Lab H2D 0.6 nozzle", parsed.printer)
        assertEquals(mapOf(1 to "High Flow", 2 to "Standard"), parsed.nozzleTypes)
        assertEquals(emptyList<HotendChoice>(), parsed.hotends)
    }
}
