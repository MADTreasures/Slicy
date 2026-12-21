package io.github.madtreasures.slicy.core

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun file(bytes: ByteArray): File = folder.newFile().apply { writeBytes(bytes) }

    private fun binaryStl(triangles: Int, declared: Int = triangles): ByteArray {
        val bytes = ByteArray(84 + triangles * 50)
        "solid made by a program that starts its binary files like text".toByteArray().copyInto(bytes)
        for (i in 0 until 4) bytes[80 + i] = (declared shr (8 * i)).toByte()
        return bytes
    }

    @Test
    fun namesAreMadeHarmless() {
        assertEquals("passwd", ImportFiles.sanitize("../../etc/passwd"))
        assertEquals("cube.stl", ImportFiles.sanitize("C:\\models\\cube.stl"))
        assertEquals("a_b_.stl", ImportFiles.sanitize("a<b>.stl"))
        assertEquals("hidden.3mf", ImportFiles.sanitize("..hidden.3mf"))
        assertEquals("line_break.stl", ImportFiles.sanitize("line\nbreak.stl"))
        assertEquals("model", ImportFiles.sanitize(""))
        assertEquals("model", ImportFiles.sanitize("  ..  "))
        assertEquals("Würfel 20 mm (final).stl", ImportFiles.sanitize("Würfel 20 mm (final).stl"))
        val long = "x".repeat(300) + ".stl"
        assertEquals(120, ImportFiles.sanitize(long).length)
        assertEquals(true, ImportFiles.sanitize(long).endsWith(".stl"))
    }

    @Test
    fun aLongNameFitsAFileSystemInEveryScript() {
        // A file system counts the bytes of a name in UTF-8 and takes 255. A sign of these scripts has
        // three of them, so 120 signs are too many: the name keeps its end, where the extension is.
        for (sign in listOf("模", "あ", "한", "ก", "क")) {
            val name = ImportFiles.sanitize(sign.repeat(200) + ".stl")
            assertEquals(sign.repeat(65) + ".stl", name)
            assertEquals(199, name.toByteArray(Charsets.UTF_8).size)
            assertTrue("a file can have this name", File(folder.root, name).createNewFile())
        }
        // two bytes each
        assertEquals("ü".repeat(98) + ".stl", ImportFiles.sanitize("ü".repeat(300) + ".stl"))
        // Four bytes each, and two characters for Kotlin: such a sign is kept whole or not at all.
        val face = "\uD83D\uDE00"
        assertEquals(face.repeat(49) + ".stl", ImportFiles.sanitize(face.repeat(100) + ".stl"))
        assertEquals(face.repeat(48) + "x.stl", ImportFiles.sanitize(face.repeat(100) + "x.stl"))
        // names that fit stay as they are
        for (name in listOf("模".repeat(65) + ".stl", "ü".repeat(98) + ".3mf", "Würfel 模型 20 mm.step", "x".repeat(116) + ".stl")) {
            assertEquals(name, ImportFiles.sanitize(name))
        }
    }

    @Test
    fun fileTypesAreRecognisedByTheirContent() {
        assertEquals(".3mf", ImportFiles.sniff(file(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 20, 0, 0, 0))))
        assertEquals(".stl", ImportFiles.sniff(file(binaryStl(12))))
        assertEquals(".stl", ImportFiles.sniff(file(binaryStl(0))))
        assertEquals(".stl", ImportFiles.sniff(file("solid cube\n  facet normal 0 0 1\n    outer loop\n".toByteArray())))
        assertEquals(".stl", ImportFiles.sniff(file("\n  SOLID x\nFACET NORMAL 0 0 1\n".toByteArray())))
    }

    @Test
    fun stepRequiresThePart21SignatureAtTheStart() {
        for (prefix in listOf("", "   \r\n", "\uFEFF", "\uFEFF \n")) {
            assertEquals(".step", ImportFiles.sniff(file((prefix + "ISO-10303-21;\nHEADER;").toByteArray())))
        }
        for (other in listOf("ISO-10303-21", "ISO-10303-22;", "about ISO-10303-21;", "SLICYSTP")) {
            assertNull(ImportFiles.sniff(file(other.toByteArray())))
        }
    }

    @Test
    fun otherContentIsNotTakenForAModel() {
        assertNull(ImportFiles.sniff(file(ByteArray(0))))
        assertNull(ImportFiles.sniff(file(byteArrayOf(1, 2, 3))))
        assertNull(ImportFiles.sniff(file("just some text about a solid thing".toByteArray())))
        assertNull(ImportFiles.sniff(file("%PDF-1.7 ".toByteArray() + ByteArray(600))))
        // the size has to fit the number of triangles that the file claims
        assertNull(ImportFiles.sniff(file(binaryStl(12, declared = 13).also { it[0] = 0 })))
        // an empty zip archive is not a 3MF file
        assertNull(ImportFiles.sniff(file(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 5, 6) + ByteArray(18))))
    }

    @Test
    fun printFilesAreToldFromModelFiles() {
        fun archive(name: String, vararg entries: String): File = File(folder.root, name).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for (entry in entries) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write(1)
                    zip.closeEntry()
                }
            }
        }
        assertTrue(ImportFiles.isPrintFile(archive("cube.gcode.3mf", "3D/3dmodel.model", "Metadata/plate_1.gcode", "Metadata/plate_1.gcode.md5")))
        assertTrue(ImportFiles.isPrintFile(archive("renamed.3mf", "Metadata/plate_12.gcode")))
        assertFalse(ImportFiles.isPrintFile(archive("project.3mf", "3D/3dmodel.model", "Metadata/project_settings.config", "Metadata/plate_1.png")))
        assertFalse(ImportFiles.isPrintFile(archive("archive.zip", "Metadata/plate_1.gcode")))
        assertFalse(ImportFiles.isPrintFile(File(folder.root, "broken.3mf").apply { writeText("no archive") }))
        assertFalse(ImportFiles.isPrintFile(File(folder.root, "missing.3mf")))
    }
}
