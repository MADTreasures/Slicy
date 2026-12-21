package io.github.madtreasures.slicy.engine

import java.io.BufferedOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Asks the engine for a mesh that does not fit into the heap of its Java VM, and goes on afterwards. Runs in a
 * process of its own with a small heap, see [TinyHeapTest].
 */
internal object TinyHeapChild {
    const val ASKING = "CHILD asks for the mesh"
    const val REFUSED = "CHILD out of memory"
    const val ALIVE = "CHILD goes on"

    @JvmStatic
    fun main(args: Array<String>) {
        NativeEngine.nativeInit(args[0], args[1], "en", 1, 2)
        NativeEngine.nativeOpenFile(args[2], null)
        NativeEngine.nativeImportPending(ImportOptions().toJson())
        System.err.println(ASKING)
        try {
            val mesh = NativeEngine.nativeObjectMesh(0)
            System.err.println("CHILD got a mesh of ${mesh.indices.size / 3} triangles")
        } catch (e: OutOfMemoryError) {
            System.err.println(REFUSED)
        }
        // the bridge and the engine still work
        check(NativeEngine.nativeScene().isNotEmpty())
        check(NativeEngine.nativeObjectPaint(0, 0).indices.isEmpty())
        System.err.println(ALIVE)
    }
}

/**
 * When the Java heap has no room for an array, the bridge has to return with the OutOfMemoryError: with an exception
 * pending JNI allows no further calls that make objects, and the bridge used to make the remaining arrays first. The
 * Java VM of the PC only reports such a call (-Xcheck:jni); on a phone it can end the app.
 */
class TinyHeapTest {
    /** A sphere as binary STL; returns the number of its triangles. */
    private fun writeSphere(file: File, rings: Int, segments: Int): Int {
        val radius = 20.0
        fun point(ring: Int, segment: Int): FloatArray {
            val polar = PI * ring / rings
            val around = 2 * PI * (segment % segments) / segments
            // the poles are one point each, whatever the segment
            val flat = if (ring == 0 || ring == rings) 0.0 else radius * sin(polar)
            return floatArrayOf((flat * cos(around)).toFloat(), (flat * sin(around)).toFloat(), (radius + radius * cos(polar)).toFloat())
        }
        val triangles = 2 * segments * (rings - 1)
        val record = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN)
        BufferedOutputStream(file.outputStream(), 1 shl 20).use { out ->
            out.write(ByteArray(80))
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(triangles).array())
            fun triangle(a: FloatArray, b: FloatArray, c: FloatArray) {
                record.clear()
                repeat(3) { record.putFloat(0f) } // the normal: readers work it out themselves
                for (corner in arrayOf(a, b, c)) for (value in corner) record.putFloat(value)
                record.putShort(0)
                out.write(record.array())
            }
            for (ring in 0 until rings) for (segment in 0 until segments) {
                val upperLeft = point(ring, segment)
                val upperRight = point(ring, segment + 1)
                val lowerLeft = point(ring + 1, segment)
                val lowerRight = point(ring + 1, segment + 1)
                if (ring > 0) triangle(upperLeft, lowerLeft, upperRight)
                if (ring < rings - 1) triangle(upperRight, lowerLeft, lowerRight)
            }
        }
        return triangles
    }

    @Test
    fun aMeshThatDoesNotFitIntoTheHeapIsRefusedAndTheBridgeGoesOn() {
        val hostLib = System.getProperty("slicy.hostLib")
        val resources = System.getProperty("slicy.resources")
        assumeTrue("engine library not given (-PslicyHostLib)", hostLib != null && resources != null)
        val work = Files.createTempDirectory("slicy-tiny-heap").toFile()
        try {
            // about a million triangles: 12 MB of indices alone, more than the whole heap of the child
            val model = File(work, "sphere.stl")
            assertEquals(1_006_560, writeSphere(model, rings = 700, segments = 720))
            val log = File(work, "child.log")
            val command = listOf(
                File(System.getProperty("java.home"), "bin/java").path, "-Xmx8m", "-XX:+UseSerialGC", "-Xcheck:jni",
                "-Djava.library.path=${File(hostLib).absolutePath}", "-cp", System.getProperty("slicy.testClasspath"),
                TinyHeapChild::class.java.name, File(resources).absolutePath, File(work, "data").absolutePath, model.absolutePath,
            )
            val builder = ProcessBuilder(command).directory(work).redirectErrorStream(true).redirectOutput(log)
            builder.environment().remove("JAVA_TOOL_OPTIONS")
            val process = builder.start()
            if (!process.waitFor(300, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor()
                error("the child did not end\n${log.readText()}")
            }
            val output = log.readText()
            println("[tiny heap] exit ${process.exitValue()}\n${output.lines().filter { "CHILD" in it || "WARNING" in it }.joinToString("\n")}")
            assertEquals(output, 0, process.exitValue())
            // the mesh must not fit, or the test shows nothing
            assertTrue(output, TinyHeapChild.REFUSED in output)
            assertTrue(output, TinyHeapChild.ALIVE in output)
            // what the Java VM says about a JNI call that is made while an exception waits to be thrown
            assertFalse(output.substringAfter(TinyHeapChild.ASKING), "exception pending" in output)
        } finally {
            TestFiles.removeWorkDirectory(work.toPath())
        }
    }
}
