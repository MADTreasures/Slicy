package io.github.madtreasures.slicy.journey

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.SavedPrinter
import io.github.madtreasures.slicy.gl.GlRig
import io.github.madtreasures.slicy.gl.GlViews
import io.github.madtreasures.slicy.gl.JobView
import io.github.madtreasures.slicy.gl.RigGles20
import io.github.madtreasures.slicy.gl.RigGles30
import io.github.madtreasures.slicy.printerlink.LinkState
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w440dp-h893dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForeignCancelJourneyTest : ConnectedModelJourney() {
    private val cache get() = File(app.cacheDir, "dashboard")
    private fun views() = GlViews.find(activity.window.decorView).filterIsInstance<JobView>()

    @Test
    fun cancelTheTransferLoseTheConnectionOnRetryAndRecoverOnTheNextJob() {
        GlRig.assumeAvailable()
        openCube()
        waitFor("the printer and history lists") { printers.loaded && app.history.state.value.loaded }
        val saved = SavedPrinter(
            app.printers.newPrinterId(), "H2D", fake.host, fake.serial, fake.accessCode, pinnedCertificate = fake.certificate,
        )
        app.printers.save(saved)
        waitFor("the H2D", 60) { printers.isOnline && printers.status.gcodeState == "IDLE" }
        sliceCube("Bambu Lab H2D", 0.4)
        val local = checkNotNull(engine.slice)
        val layers = local.result.layers
        openTab(R.string.tab_printer)
        val name = "Cancel_${System.nanoTime()}"
        val large = paddedCopy(local.file)
        fake.withPrintFile(large, "$name.gcode.3mf") {
            fake.publishForeign(name, "1501", 1, layers)
            assertShown(text(R.string.foreign_confirm))
            clean()
            press(R.string.foreign_load)

            // Capture the visible button's accessibility action before waiting for actual bytes.
            // Invoking it immediately avoids waiting for another UI frame while FTPS runs.
            assertShown(text(R.string.foreign_fetch))
            val button = rule.onNode(clickable(text(R.string.action_cancel))).assertIsDisplayed()
            val click = checkNotNull(button.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            downloading(large.length())
            assertTrue(click())
            assertShown(text(R.string.foreign_cancelled))
            clean()
            assertTrue(fake.commands("print", "stop").isEmpty())
            assertTrue(views().isEmpty())

            // A layer update cannot silently undo cancellation or ask for approval again.
            fake.publishForeign(name, "1501", 2, layers)
            assertShown(text(R.string.print_layer, 2, layers))
            assertShown(text(R.string.foreign_cancelled))
            assertFalse(cache.exists())
            val session = checkNotNull(app.printers.foreignSession(saved.id, printers.connectionId))
            press(R.string.link_retry)
            downloading(large.length())
            session.close()
            waitFor("the printer connection to close") { printers.link == LinkState.Closed }
            clean()
            assertFalse(exists(hasText(text(R.string.foreign_fetch))))
            assertTrue(views().isEmpty())
        }

        val next = "Recover_${System.nanoTime()}"
        fake.withPrintFile(local.file, "$next.gcode.3mf") {
            fake.publishForeign(next, "1502", 3, layers, plate = 2)
            app.printers.reconnect()
            waitFor("the printer reporting a different job", 60) {
                printers.isOnline && printers.status.jobName == next && printers.status.plateIndex == 2
            }
            // The real archive has plate 1 only. Plate 2 must not silently fall back to it.
            assertShown(text(R.string.job_3d_missing))
            assertShown(text(R.string.link_retry))
            clean()
            assertTrue(views().isEmpty())
            fake.publishForeign(next, "1502", 3, layers, plate = 1)
            waitFor("the recovered 3D view of plate 1", 60) {
                views().singleOrNull()?.shownGeometry?.scene?.toolpaths?.layerCount == layers
            }
            clean()
            assertFalse(exists(hasText(text(R.string.job_3d_missing))))
            assertEquals(1, printers.status.plateIndex)
        }
        assertSame(local, engine.slice)
        assertTrue(local.file.isFile)
        assertTrue(app.history.state.value.jobs.isEmpty())
        assertTrue(fake.commands("print", "stop").isEmpty())
    }

    private fun clean() = waitFor("the complete removal of temporary print files") { !cache.exists() }

    private fun downloading(size: Long) {
        waitFor("an incomplete FTPS download") {
            cache.walkTopDown().any { it.extension == "part" && it.length() in 1 until size }
        }
    }

    /** Exceed the automatic download limit without creating a huge model or holding the archive in memory. */
    private fun paddedCopy(source: File): File {
        val file = folder.newFile("large.gcode.3mf")
        ZipOutputStream(file.outputStream().buffered(256 * 1024)).use { output ->
            ZipFile(source).use { input ->
                for (entry in input.entries()) {
                    output.putNextEntry(ZipEntry(entry.name))
                    input.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
            }
            output.setLevel(Deflater.NO_COMPRESSION)
            output.putNextEntry(ZipEntry("Metadata/padding.bin"))
            val block = ByteArray(1024 * 1024)
            repeat(201) { output.write(block) }
            output.closeEntry()
        }
        assertTrue(file.length() > 200L * 1024 * 1024)
        return file
    }
}
