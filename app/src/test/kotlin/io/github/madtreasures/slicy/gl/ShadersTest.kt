package io.github.madtreasures.slicy.gl

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A mistake in a shader only shows on a phone, as an empty view. This test hands the shaders to
 * the reference compiler of the Khronos group, if it is installed (package "glslang-tools").
 * (GlRigTest compiles them a second time, with the OpenGL of this PC, and draws with them.)
 */
class ShadersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun validator(): String? = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .map { File(it, "glslangValidator") }.firstOrNull { it.canExecute() }?.path

    @Test
    fun theShadersCompileAndFitTogether() {
        val validator = validator()
        assumeTrue("glslangValidator is not installed", validator != null)
        for ((name, vertexSource, fragmentSource) in Shaders.PROGRAMS) {
            val vertex = File(folder.root, "$name.vert").apply { writeText(vertexSource) }
            val fragment = File(folder.root, "$name.frag").apply { writeText(fragmentSource) }
            // -l also links the two stages: what one hands over has to be what the other expects
            val process = ProcessBuilder(validator, "-l", vertex.path, fragment.path).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals("$name: $output", 0, process.waitFor())
        }
    }

    @Test
    fun theShadersStartWithTheirVersion() {
        // the version has to be the very first thing in a shader, or the phone takes it for the old language
        for ((name, vertexSource, fragmentSource) in Shaders.PROGRAMS) {
            assertEquals(name, "#version 300 es", vertexSource.lineSequence().first())
            assertEquals(name, "#version 300 es", fragmentSource.lineSequence().first())
        }
    }

    @Test
    fun everyShaderOfTheAppIsChecked() {
        // a shader that is added to Shaders but not to its list of programs would slip through the two tests above
        val listed = Shaders.PROGRAMS.flatMap { listOf(it.second, it.third) }.toSet()
        val sources = Shaders::class.java.declaredFields
            .filter { it.type == String::class.java && (it.name.endsWith("_VERTEX") || it.name.endsWith("_FRAGMENT")) }
            .map { field ->
                field.isAccessible = true
                field.name to field.get(null) as String
            }
        assertTrue("no shaders found", sources.size >= 2 * 8)
        for ((name, source) in sources) assertTrue("$name is in no program of Shaders.PROGRAMS", source in listed)
        assertEquals(Shaders.PROGRAMS.size, Shaders.PROGRAMS.map { it.first }.toSet().size)
    }

    @Test
    fun noPowerIsTakenOfWhatCanComeOutBelowZero() {
        // 1.0 minus the dot product of two unit vectors can come out a hair below zero, and pow() of a negative
        // number is undefined: NaN on some phones, black pixels where a face is seen head on. Such a base is clamped.
        val unguarded = Regex("""pow\(\s*\(?\s*1\.0\s*-""")
        for ((name, vertexSource, fragmentSource) in Shaders.PROGRAMS) {
            for (source in listOf(vertexSource, fragmentSource)) {
                val found = source.lines().filter { unguarded.containsMatchIn(it) }
                assertTrue("$name: $found", found.isEmpty())
            }
        }
        // the four places that had it
        val clamped = Shaders.PROGRAMS.sumOf { (_, vertexSource, fragmentSource) ->
            Regex("""pow\(clamp\(1\.0 -""").findAll(vertexSource + fragmentSource).count()
        }
        assertTrue("$clamped", clamped >= 4)
    }
}
