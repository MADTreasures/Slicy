package io.github.madtreasures.slicy.gl

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A mistake in a shader only shows on a phone, as an empty view. This test hands the shaders to
 * the reference compiler of the Khronos group, if it is installed (package "glslang-tools").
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
        val programs = mapOf(
            "mesh" to (Shaders.MESH_VERTEX to Shaders.MESH_FRAGMENT),
            "flat" to (Shaders.FLAT_VERTEX to Shaders.FLAT_FRAGMENT),
            "path" to (Shaders.PATH_VERTEX to Shaders.PATH_FRAGMENT),
        )
        for ((name, sources) in programs) {
            val vertex = File(folder.root, "$name.vert").apply { writeText(sources.first) }
            val fragment = File(folder.root, "$name.frag").apply { writeText(sources.second) }
            // -l also links the two stages: what one hands over has to be what the other expects
            val process = ProcessBuilder(validator, "-l", vertex.path, fragment.path).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals("$name: $output", 0, process.waitFor())
        }
    }

    @Test
    fun theShadersStartWithTheirVersion() {
        // the version has to be the very first thing in a shader, or the phone takes it for the old language
        val all = listOf(
            Shaders.MESH_VERTEX, Shaders.MESH_FRAGMENT, Shaders.FLAT_VERTEX, Shaders.FLAT_FRAGMENT, Shaders.PATH_VERTEX, Shaders.PATH_FRAGMENT,
        )
        for (source in all) assertEquals("#version 300 es", source.lineSequence().first())
    }
}
