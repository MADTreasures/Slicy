package io.github.madtreasures.slicy.core.step

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.core.step.StepServiceFixture.await
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.StepOptions
import io.github.madtreasures.slicy.engine.StepReport
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

internal fun StepClient.startConversion(
    input: File,
    output: File,
    options: StepOptions = StepOptions.NORMAL,
    progress: (Int) -> Unit = {},
) = CoroutineScope(Dispatchers.Main.immediate).async {
    runCatching { convert(input, output, options, progress) }
}

internal fun Deferred<Result<StepReport>>.finish(seconds: Long = 10): Result<StepReport> {
    StepServiceFixture.await("conversion", seconds) { isCompleted }
    return runBlocking { await() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StepServiceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun serviceRefusesToStartConversionsInTheAppProcess() {
        val controller = Robolectric.buildService(StepService::class.java).create()
        try {
            assertNull(controller.get().onBind(Intent()))
        } finally {
            controller.destroy()
        }
    }

    /** Only known-good CAD files in this JVM. E4's child-process tests exercise damaged files. */
    @Test
    fun descriptorConversionAndProgressSurviveACancellation() {
        val samples = StepServiceFixture.samples()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val assembly = File(samples, "assembly-colors.step").copyTo(File(folder.root, "parts.step"))
        val output = File(folder.root, "parts.slicystep")
        StepServiceFixture.bind(app).use {
            val progress = mutableListOf<Int>()
            StepClient(app).startConversion(assembly, output, StepOptions(splitCompound = true)) { progress += it }
                .finish(120).getOrThrow()
            assertTrue(progress.toString(), progress.any { it in 1..99 })
            assertEquals(progress.sorted(), progress)
            assertEquals(100, progress.last())
            checkHandoff(output, 2)
            assertArrayEquals(File(samples, "assembly-colors.step").readBytes(), assembly.readBytes())

            val large = StepServiceFixture.largeAssembly(samples, File(folder.root, "pins.step"))
            val canceled = File(folder.root, "pins.slicystep")
            val client = StepClient(app)
            val conversion = client.startConversion(large, canceled, StepOptions.FINE) { progress ->
                if (progress in 41..84) client.cancel()
            }
            val error = conversion.finish(120).exceptionOrNull()
            assertEquals(EngineException.CANCELED, (error as? EngineException)?.code)
            assertFalse(canceled.exists())

            StepClient(app).startConversion(assembly, canceled).finish(120).getOrThrow()
            checkHandoff(canceled, 1)
            await("service disconnected") { shadowOf(app).boundServiceConnections.isEmpty() }
        }
    }

    @Test
    fun theWorkerTellsOfOpenSurfaces() {
        val samples = StepServiceFixture.samples()
        val app = ApplicationProvider.getApplicationContext<Application>()
        StepServiceFixture.bind(app).use {
            fun report(name: String) =
                StepClient(app).startConversion(File(samples, name), File(folder.root, "$name.slicystep")).finish(120).getOrThrow()
            // five faces of a box without its lid, which the slicer fills like a solid
            assertEquals(StepReport(openShells = 1), report("open-shell.step"))
            assertEquals(StepReport(), report("box.step"))
        }
    }

    /** E4's little-endian SLICYSTP v1 header and CRC trailer. */
    private fun checkHandoff(output: File, objects: Int) {
        val data = output.readBytes()
        assertEquals("SLICYSTP", String(data, 0, 8, Charsets.US_ASCII))
        val wire = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, wire.getInt(8))
        assertEquals(objects, wire.getInt(12))
        val crc = CRC32().apply { update(data, 0, data.size - 4) }
        assertEquals(crc.value.toInt(), wire.getInt(data.size - 4))
    }
}
