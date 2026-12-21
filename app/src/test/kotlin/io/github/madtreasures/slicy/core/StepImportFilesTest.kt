package io.github.madtreasures.slicy.core

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A provider may return an opaque URI, an unreliable MIME type and no display name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class StepImportFilesTest {
    class Provider : ContentProvider() {
        var name: String? = null
        var mime: String? = null
        override fun onCreate() = true
        override fun getType(uri: Uri) = mime
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).also { it.addRow(arrayOf(name)) }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
    }

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var provider: Provider
    private val step = "ISO-10303-21;\nHEADER;\n"
    private val types = listOf("model/step", "application/step", "application/x-step", "application/p21")

    @Before
    fun prepare() {
        provider = Robolectric.setupContentProvider(Provider::class.java, "models")
    }

    private fun copy(name: String?, type: String?, text: String, path: String = "42"): ImportedFile {
        val uri = Uri.parse("content://models/$path")
        provider.name = name
        provider.mime = type
        shadowOf(app.contentResolver).registerInputStream(uri, text.byteInputStream())
        return ImportFiles.copyToCache(app, uri)
    }

    @Test
    fun theHeaderAlsoIdentifiesUnnamedOrMislabelledStepFiles() {
        for (type in types + listOf("application/octet-stream", "text/plain", null)) {
            val part = copy(null, type, step)
            assertTrue(part.isStep)
            assertEquals("42.step", part.displayName)
            assertEquals(step, part.file.readText())
            part.delete()
        }
        for (name in listOf("Gear.StEp", "Teil.STP", "box.stp", "Kit.1.STEP")) {
            val part = copy(name, "application/octet-stream", step)
            assertTrue(part.isStep)
            assertEquals(name, part.displayName)
            part.delete()
        }
        val disguised = copy("renamed.stl", "model/stl", step)
        assertTrue(disguised.isStep)
        disguised.delete()
    }

    @Test
    fun aNameOrMimeHintWithoutASignatureNeverStartsTheConverter() {
        for (name in listOf("Gear.Step", "Gear.STP")) {
            for (text in listOf("", "not a model", "solid wrong\nfacet normal 0 0 1")) {
                assertThrows(InvalidStepFileException::class.java) { copy(name, null, text) }
            }
        }
        for (type in types + "Application/X-Step; charset=UTF-8") {
            assertThrows(InvalidStepFileException::class.java) { copy(null, type, "not a STEP file") }
        }
        assertThrows(UnsupportedFileException::class.java) { copy(null, "application/octet-stream", "not a model") }
        assertTrue(File(app.cacheDir, "import").listFiles().isNullOrEmpty())
    }

    @Test
    fun thePrivateHandoffCannotBeImportedFromAnotherApp() {
        assertThrows(UnsupportedFileException::class.java) { copy("part.SLICYSTEP", "model/step", step) }
        assertThrows(UnsupportedFileException::class.java) { copy("part.stp", null, step, path = "wire.slicystep") }
        assertThrows(UnsupportedFileException::class.java) { copy("part.stl", "model/stl", "SLICYSTP") }
        assertTrue(File(app.cacheDir, "import").listFiles().isNullOrEmpty())
    }

    @Test
    fun genericTypesStillWorkForOtherModelFormats() {
        for ((name, data) in listOf("A.STL" to "solid test\nfacet normal", "B.3mf" to "PK\u0003\u0004", "C.obj" to "v 0 0 0")) {
            val part = copy(name, "application/octet-stream", data)
            assertFalse(part.isStep)
            assertEquals(name, part.file.name)
            part.delete()
        }
    }

    @Test
    fun anObjFileWhoseNameLacksTheExtensionIsTakenByItsType() {
        val obj = "# a triangle\nv 0 0 0\nv 10 0 0\nv 0 10 0\nf 1 2 3\n"
        for (type in listOf("model/obj", "Model/OBJ; charset=utf-8")) {
            val part = copy("Teil", type, obj)
            assertFalse(part.isStep)
            assertEquals("Teil.obj", part.displayName)
            assertEquals(obj, part.file.readText())
            part.delete()
        }
        // the name keeps its say, and without either the file stays unknown, as before
        val named = copy("Teil.obj", "application/octet-stream", obj)
        assertEquals("Teil.obj", named.displayName)
        named.delete()
        assertThrows(UnsupportedFileException::class.java) { copy("Teil", "application/octet-stream", obj) }
        // the type does not turn a STEP file into an OBJ file
        val step = copy("Teil", "model/obj", this.step)
        assertTrue(step.isStep)
        assertEquals("Teil.step", step.displayName)
        step.delete()
    }
}
