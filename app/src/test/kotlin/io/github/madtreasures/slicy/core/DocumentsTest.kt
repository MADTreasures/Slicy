package io.github.madtreasures.slicy.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentsTest {
    @Test
    fun wrappedLinesBecomeRunningText() {
        val blocks = Documents.layout(
            """
            |  The GNU Affero General Public License is a free, copyleft license for
            |software and other kinds of works, specifically designed to ensure
            |cooperation with the community in the case of network server software.
            |
            |    a) The work must carry prominent notices stating that you modified
            |    it, and giving a relevant date.
            """.trimMargin(),
        )
        assertEquals(2, blocks.size)
        assertEquals(
            "The GNU Affero General Public License is a free, copyleft license for software and other kinds of works, " +
                "specifically designed to ensure cooperation with the community in the case of network server software.",
            blocks[0].text,
        )
        assertEquals(DocumentBlock.Kind.TEXT, blocks[0].kind)
        assertEquals(0, blocks[0].indent)
        assertEquals("a) The work must carry prominent notices stating that you modified it, and giving a relevant date.", blocks[1].text)
        assertEquals(4, blocks[1].indent)
    }

    @Test
    fun titlesStayTitles() {
        val blocks = Documents.layout(
            """
            |                    GNU AFFERO GENERAL PUBLIC LICENSE
            |                       Version 3, 19 November 2007
            |
            |Slicing engine
            |--------------
            |
            |Some text.
            """.trimMargin(),
        )
        assertEquals(DocumentBlock("GNU AFFERO GENERAL PUBLIC LICENSE\nVersion 3, 19 November 2007", DocumentBlock.Kind.CENTERED), blocks[0])
        assertEquals(DocumentBlock("Slicing engine", DocumentBlock.Kind.HEADING), blocks[1])
        assertEquals(DocumentBlock("Some text.", DocumentBlock.Kind.TEXT), blocks[2])
    }

    @Test
    fun listsAndTablesKeepTheirLines() {
        val blocks = Documents.layout(
            """
            |Bambu Studio 02.09.02.65 (libslic3r and the libraries in its source tree)
            |    Copyright (c) Bambu Lab; based on PrusaSlicer, copyright (c) Prusa Research,
            |    which is based on Slic3r, copyright (c) Alessandro Ranellucci and the RepRap
            |    community.
            |    Licence: AGPL-3.0
            |    Source: https://github.com/bambulab/BambuStudio (tag v02.09.02.65)
            |    Changes made for this app: native/patches/bambustudio-headless.patch
            |
            |    admesh                       GPL-2.0-or-later
            |    Anti-Grain Geometry 2.4      Modified BSD licence
            |
            |    Boost 1.84.0                 Boost Software License 1.0
            |        https://github.com/boostorg/boost
            """.trimMargin(),
        )
        assertEquals(
            listOf(
                "Bambu Studio 02.09.02.65 (libslic3r and the libraries in its source tree)",
                "    Copyright (c) Bambu Lab; based on PrusaSlicer, copyright (c) Prusa Research, which is based on Slic3r, " +
                    "copyright (c) Alessandro Ranellucci and the RepRap community.",
                "    Licence: AGPL-3.0",
                "    Source: https://github.com/bambulab/BambuStudio (tag v02.09.02.65)",
                "    Changes made for this app: native/patches/bambustudio-headless.patch",
            ),
            blocks[0].text.lines(),
        )
        assertEquals(listOf("admesh – GPL-2.0-or-later", "Anti-Grain Geometry 2.4 – Modified BSD licence"), blocks[1].text.lines())
        assertEquals(listOf("Boost 1.84.0 – Boost Software License 1.0", "    https://github.com/boostorg/boost"), blocks[2].text.lines())
    }

    /** The texts that the app really shows: nothing of them is lost, and no line stays cut in the middle of a sentence. */
    @Test
    fun theLicenceTextsKeepEveryWord() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "LICENSE").isFile }
        for (name in listOf("LICENSE", "THIRD_PARTY_NOTICES.md")) {
            val text = File(root, name).readText()
            val blocks = Documents.layout(text)
            fun words(value: String) = value.split(Regex("""[\s–=-]+""")).filter { it.isNotEmpty() }
            assertEquals(name, words(text), words(blocks.joinToString("\n") { it.text }))
            assertTrue(name, blocks.size > 10)
        }
        val licence = Documents.layout(File(root, "LICENSE").readText())
        assertEquals("GNU AFFERO GENERAL PUBLIC LICENSE\nVersion 3, 19 November 2007", licence[0].text)
        assertTrue(licence.any { it.text.startsWith("The GNU Affero General Public License is a free, copyleft license for software and other kinds of works") })
        // a paragraph of running text has no line that ends in the middle of a sentence
        val preamble = licence.first { it.text.startsWith("When we speak of free software") }
        assertEquals(1, preamble.text.lines().size)
    }
}
