package io.github.madtreasures.slicy.engine

import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import org.junit.Assert.assertTrue

/** No SlicerEngine or profiles. Borrow open files as the Android isolated service will do. */
internal object StepChild {
    private fun FileDescriptor.number(): Int =
        FileDescriptor::class.java.getDeclaredField("fd").apply { isAccessible = true }.getInt(this)

    @JvmStatic
    fun main(args: Array<String>) {
        System.loadLibrary("slicy")
        FileInputStream(args[0]).use { input ->
            RandomAccessFile(args[1], "rw").use { output ->
                // Neither position should be significant. The old tail must not survive.
                input.channel.position(input.channel.size())
                output.setLength(128 * 1024L)
                output.seek(16L)
                val source = input.fd.number()
                val dest = output.fd.number()
                System.err.println("Entering STEP reader")
                try {
                    StepConverter.convert(source, dest)
                } catch (e: EngineException) {
                    if (e.code != EngineException.FILE) throw e
                    System.err.println("error [file]")
                    exitProcess(1)
                }
                // A closed native descriptor would make these fail with EBADF.
                check(input.channel.size() > 0)
                check(output.length() > 0)
            }
        }
    }
}

/** Executes the same conversion in each child. The parent only consumes the output after a clean exit. */
internal class StepProcess private constructor(val name: String, private val command: List<String>) {
    companion object {
        fun converters() = buildList {
            val java = File(System.getProperty("java.home"), "bin/java")
            add(StepProcess("JNI", listOf(
                java.path, "--add-opens=java.base/java.io=ALL-UNNAMED",
                "-Djava.library.path=${File(System.getProperty("slicy.hostLib")).absolutePath}",
                "-cp", System.getProperty("slicy.testClasspath"), StepChild::class.java.name,
            )))
            add(StepProcess("CLI", listOf(PaintTest.cli().absolutePath, "step-convert")))
            System.getProperty("slicy.armCli")?.let { cli ->
                add(StepProcess("arm64", listOf(System.getProperty("slicy.qemu"), cli, "step-convert")))
            }
        }
    }

    fun convert(input: File, output: File, allowCrash: Boolean = false) {
        val log = File(output.parentFile, "child.log")
        val args = listOf("sh", "-c", "ulimit -c 0; exec \"\$@\"", "step") + command + input.absolutePath + output.absolutePath
        val builder = ProcessBuilder(args).directory(output.parentFile).redirectErrorStream(true).redirectOutput(log)
        builder.environment().remove("JAVA_TOOL_OPTIONS")
        val process = builder.start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor()
            error("$name timed out reading ${input.name}")
        }
        val status = process.exitValue()
        val message = log.readText()
        val description = "$name ${input.name} exited $status"
        println("[STEP] $description")
        if (name == "JNI") assertTrue("$description\n$message", "Entering STEP reader" in message)
        if (status == 0) return
        val fileError = status == 1 && "[file]" in message
        // SIGSEGV or HotSpot's fatal signal handler aborting after SIGSEGV. Fail for an
        // unrelated abort, missing class, bad JNI registration, usage error, etc.
        val died = status == 139 || (name == "JNI" && status == 134 && "SIGSEGV" in message)
        assertTrue("$description\n$message", fileError || (allowCrash && died))
        throw EngineException(EngineException.FILE, description)
    }
}
