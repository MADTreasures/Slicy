package io.github.madtreasures.slicy.journey

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.SlicyApp
import io.github.madtreasures.slicy.core.BusyKind
import io.github.madtreasures.slicy.core.step.StepServiceFixture
import io.github.madtreasures.slicy.engine.PaintKind
import io.github.madtreasures.slicy.gl.GlViews
import io.github.madtreasures.slicy.gl.RigGles20
import io.github.madtreasures.slicy.gl.RigGles30
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Robolectric runs the service in this process. Only the known good E4 fixtures may reach OCCT. */
abstract class StepJourney : PaintJourney() {
    protected lateinit var samples: File
    private var service: AutoCloseable? = null

    @Before
    fun setUpStep() {
        samples = StepServiceFixture.samples()
        service = StepServiceFixture.bind(ApplicationProvider.getApplicationContext<SlicyApp>())
    }

    @After
    fun closeStep() {
        service?.close()
    }

    protected fun options(name: String) {
        waitFor("STEP options for $name", 60) { engine.pendingStep?.displayName == name && engine.busy == null }
        assertShown(name)
        assertTrue(engine.pendingStep!!.isStep)
        assertTrue(engine.pendingStep!!.file.isFile)
        assertNull(engine.pendingImport)
        rule.onNode(clickable(text(R.string.step_normal))).assertIsSelected()
        rule.onNode(clickable(text(R.string.step_split))).assertIsOff()
    }

    protected fun settled(objects: Int): Boolean = engine.busy == null && engine.pendingStep == null &&
        engine.pendingImport == null && engine.scene.objects.size == objects

    protected fun noCopiesLeft() {
        val cache = File(app.cacheDir, "import")
        waitFor("removal of both the input copy and the temporary conversion") { cache.listFiles().isNullOrEmpty() }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi", shadows = [RigGles20::class, RigGles30::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StepSamplesJourneyTest : StepJourney() {
    @Test
    fun openAndSliceEverySampleThenChangeTheQualityAndSplitAnAssembly() {
        val cases = mapOf(
            "assembly-colors.step" to "Bracket",
            "box.step" to "Box",
            "box-inch.step" to "InchBox",
            "cylinder-hole.step" to "CylinderWithHole",
            "names-utf8.step" to "Gehäuse",
            "names-escaped.step" to "Gehäuse",
            "open-shell.step" to "OpenBox",
        )
        assertEquals(cases.keys, samples.listFiles()!!.filter { it.extension == "step" }.map { it.name }.toSet())
        for ((name, expected) in cases) {
            val file = File(samples, name)
            if (scenario == null) launchWith(file) else pick(file)
            options(name)
            if (name == "assembly-colors.step") shot("import")
            add(file)
            val model = engine.scene.objects.single()
            assertEquals(name, expected, model.name)
            when (expected) {
                "Bracket" -> {
                    assertEquals(listOf("Base", "Pin"), model.parts.map { it.name })
                    assertEquals(17.0, model.size.z, 0.001)
                    platePicture()
                }
                "InchBox" -> assertEquals(12.7, model.size.z, 0.001)
                "CylinderWithHole" -> assertEquals(1188L, model.triangles)
                "Gehäuse" -> assertEquals(listOf("Würfel", "Stift Ø3 – 2 €", "Smiley 😀"), model.parts.map { it.name })
                "OpenBox" -> {
                    assertEquals(10L, model.triangles)
                    // the box without a lid is sliced as a solid: the import says so, as Bambu Studio does
                    assertShown(text(R.string.step_surfaces))
                    assertShown(app.getString(R.string.step_open_surfaces, 1))
                    pressInDialog(R.string.action_ok)
                }
            }
            sliceAndClear()
        }

        val cylinder = File(samples, "cylinder-hole.step")
        for ((quality, triangles) in listOf(R.string.step_coarse to 380L, R.string.step_fine to 2056L)) {
            pick(cylinder)
            options(cylinder.name)
            pressInDialog(quality)
            add(cylinder)
            assertEquals(triangles, engine.scene.objects.single().triangles)
            clear()
        }

        // The same assembly, this time as individually movable bodies. Keep the choices on rotation.
        val split = File(samples, "assembly-colors.step").copyTo(File(folder.root, "Halter.StP"))
        deliver(view(split))
        options(split.name)
        pressInDialog(R.string.step_split)
        pressInDialog(R.string.step_fine)
        rebuild()
        rule.onNode(clickable(text(R.string.step_fine))).assertIsSelected()
        rule.onNode(clickable(text(R.string.step_split))).assertIsOn()
        add(split, objects = 2)
        assertEquals(listOf("Base", "Pin"), engine.scene.objects.map { it.name })
        for (body in engine.scene.objects) {
            assertEquals(1, body.parts.size)
            assertEquals(0.0, body.instances.single().min.z, 0.001)
        }
        sliceAndClear()
    }

    private fun pick(file: File) {
        press(R.string.action_open_file)
        scenario!!.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
            assertTrue(picker.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
            shadowOf(it).receiveResult(picker, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        }
    }

    private fun add(file: File, objects: Int = 1) {
        assertTrue(engine.scene.isEmpty)
        pressInDialog(R.string.action_add)
        waitFor("the geometry of ${file.name}", 60) { settled(objects) }
        noCopiesLeft()
        assertTab(R.string.tab_files)
        assertEquals(file.nameWithoutExtension, engine.projectName)
        assertTrue(engine.scene.allInside)
        assertEquals(objects, engine.meshes.size)
        assertTrue(engine.meshes.all { it.data.triangleCount > 0 })
    }

    private fun sliceAndClear() {
        press(R.string.action_slice)
        waitFor("the sliced ${engine.projectName}", 900) { engine.busy == null && engine.slice != null }
        val outcome = engine.slice!!
        assertTrue(outcome.result.errors.toString(), outcome.result.printable)
        assertTrue(outcome.result.layers > 0 && outcome.result.weightGrams > 0 && outcome.file.length() > 0)
        assertShown(text(R.string.preview_title))
        press(R.string.action_back)
        clear()
    }

    private fun clear() {
        press(R.string.action_more)
        press(R.string.action_clear_plate)
        pressInDialog(R.string.action_clear_plate)
        waitFor("an empty plate") { settled(0) && engine.slices.isEmpty() }
    }

    private fun platePicture() {
        assertThePlateHasRoom()
        checks.assertExplanationsAreHidden()
        checks.assertNothingIsCut("assembly")
        Screens.directory?.let { directory ->
            val bitmap = GlViews.screenshot(activity.window.decorView)
            try {
                File(directory, "stepsamples-plate.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "de-rDE-w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StepDeliveryJourneyTest : StepJourney() {
    @Test
    fun keepAPaintedPlateOnErrorAndCancelThenAcceptAMixedShare() {
        launchWith(File(samples, "box.step"))
        options("box.step")
        pressInDialog(R.string.action_add)
        waitFor("a STEP box") { settled(1) }
        enter(PaintKind.SEAM)
        stroke(listOf(front(0.0, 5.0)))
        history(1)
        assertTrue(paint.surface.triangleCount > 0)
        done()
        selectCube()
        press(R.string.plate_move)
        pressInDialog(R.string.plate_new)
        waitFor("the STEP body on plate 2") { settled(1) && engine.scene.objects.single().plates == listOf(1) }
        press(text(R.string.plate_number, 2))
        waitFor("plate 2") { settled(1) && engine.scene.currentPlate == 1 }
        assertTrue(engine.scene.objects.single().paint.seam)
        press(R.string.plate_slice)
        waitFor("the painted box", 900) { engine.slice != null && engine.busy == null }
        assertTrue(engine.slice!!.result.printable)
        assertShown(text(R.string.preview_title))
        press(R.string.action_back)
        val before = engine
        fun unchanged() {
            waitFor("the original box") { settled(1) }
            noCopiesLeft()
            assertSame(before.scene, engine.scene)
            assertSame(before.slice, engine.slice)
            assertTrue(engine.slice!!.file.length() > 0)
        }

        // Both fail the header check, before anything reaches the native reader.
        val broken = File(folder.root, "defekt.STEP")
        for (contents in listOf("This is not a STEP file", "")) {
            broken.writeText(contents)
            deliver(view(broken))
            assertShown(text(R.string.error_file))
            assertShown(text(R.string.step_failed))
            if (contents.isNotEmpty()) {
                shot("invalid")
                readInfo(text(R.string.step_failed), text(R.string.step_failed_info))
            }
            pressInDialog(R.string.action_ok)
            unchanged()
        }

        val large = StepServiceFixture.largeAssembly(samples, File(folder.root, "pins.step"))
        deliver(view(large))
        options(large.name)
        pressInDialog(R.string.step_fine)
        pressInDialog(R.string.action_add)
        assertShown(text(R.string.busy_step))
        waitFor("the service tessellating the pins", 60) {
            engine.busy?.let { it.kind == BusyKind.STEP && it.percent in 41..84 } == true
        }
        shot("progress")
        pressInDialog(R.string.action_cancel)
        unchanged()
        assertFalse(exists(hasText(text(R.string.step_failed))))

        // The first plate is still empty. Share a document whose provider gives no name or extension.
        press(text(R.string.plate_number, 1))
        waitFor("plate 1") { settled(1) && engine.scene.currentPlate == 0 }
        openTab(R.string.tab_profile)
        val document = Uri.parse("content://example.test")
        shadowOf(app.contentResolver).registerInputStreamSupplier(document) { File(samples, "box-inch.step").inputStream() }
        deliver(
            Intent(Intent.ACTION_SEND).setClass(activity, activity.javaClass)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, document),
        )
        options("model.step")
        pressInDialog(R.string.action_add)
        waitFor("the unnamed document") { settled(2) }
        assertTab(R.string.tab_files)
        assertEquals("InchBox", engine.scene.objects.last().name)
        assertEquals("box", engine.projectName)

        // Skip just the first item. The STL and second STEP must both get their turn.
        val stl = File(folder.root, "Deckel.stl").also { TestModels.cube(it, 12f) }
        val files = arrayListOf(
            Uri.fromFile(File(samples, "assembly-colors.step")),
            Uri.fromFile(stl),
            Uri.fromFile(File(samples, "cylinder-hole.step")),
        )
        deliver(
            Intent(Intent.ACTION_SEND_MULTIPLE).setClass(activity, activity.javaClass)
                .setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, files),
        )
        options("assembly-colors.step")
        assertEquals(2, engine.scene.objects.size)
        pressInDialog(R.string.step_fine)
        pressInDialog(R.string.step_split)
        pressInDialog(R.string.action_cancel)
        options("cylinder-hole.step")
        assertEquals(3, engine.scene.objects.size)
        assertEquals(12.0, engine.scene.objects.last().size.z, 0.001)
        pressInDialog(R.string.action_add)
        waitFor("the shared STEP and STL together") { settled(4) }
        noCopiesLeft()
        assertEquals("CylinderWithHole", engine.scene.objects.last().name)
        assertEquals(1188L, engine.scene.objects.last().triangles)
        assertEquals(listOf(3, 1), engine.scene.plates.map { it.instances })
        assertTrue(engine.scene.plates.all { it.allInside })
        assertTrue(engine.scene.objects.first().paint.seam)
        assertTrue(engine.slices.getValue(1).result.printable)
    }
}
