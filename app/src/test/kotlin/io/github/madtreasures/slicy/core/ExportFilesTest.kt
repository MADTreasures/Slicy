package io.github.madtreasures.slicy.core

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The file dialog of the system may hand back a document that exists: the user tapped it to save
 * over it. Android 9 emptied such a file for the mode "w"; from Android 10 on only "wt" does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class ExportFilesTest {
    /** Opens its file as the storage provider of the system opens a document: with the mode that it is asked for. */
    class Provider : ContentProvider() {
        lateinit var file: File
        var refused = emptySet<String>()
        val asked = ArrayList<String>()

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            asked.add(mode)
            if (mode in refused) throw FileNotFoundException("Unsupported mode: $mode")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @get:Rule val folder = TemporaryFolder()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val document = Uri.parse("content://documents/print-file")
    private lateinit var provider: Provider
    private lateinit var saved: File

    @Before
    fun prepare() {
        saved = File(folder.root, "Saved.gcode.3mf")
        provider = Robolectric.setupContentProvider(Provider::class.java, "documents")
        provider.file = saved
    }

    /** A print file is an archive: what it holds is found from its end. */
    private fun archive(name: String, entry: String, size: Int): File = File(folder.root, name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.setLevel(0)
            zip.putNextEntry(ZipEntry(entry))
            zip.write(ByteArray(size) { (it * 31).toByte() })
            zip.closeEntry()
        }
    }

    private fun File.entries(): List<String> = ZipFile(this).use { zip -> zip.entries().asSequence().map { it.name }.toList() }

    @Test
    fun aShorterFileReplacesALongerDocumentCompletely() {
        archive(saved.name, "Metadata/plate_1.gcode", 200_000)
        val next = archive("next.gcode.3mf", "Metadata/plate_2.gcode", 3_000)
        ExportFiles.replace(app.contentResolver, document, next)
        assertEquals(next.length(), saved.length())
        assertArrayEquals(next.readBytes(), saved.readBytes())
        // (what a reader of the archive finds: the new job, not the directory of the old one at the old end)
        assertEquals(listOf("Metadata/plate_2.gcode"), saved.entries())
    }

    @Test
    fun aLongerFileAndANewDocumentAreWrittenAsBefore() {
        val small = archive("small.gcode.3mf", "Metadata/plate_1.gcode", 3_000)
        ExportFiles.replace(app.contentResolver, document, small)
        assertArrayEquals(small.readBytes(), saved.readBytes())
        val large = archive("large.gcode.3mf", "Metadata/plate_1.gcode", 200_000)
        ExportFiles.replace(app.contentResolver, document, large)
        assertArrayEquals(large.readBytes(), saved.readBytes())
    }

    @Test
    fun aFileOutsideAProviderIsReplacedCompletelyAsWell() {
        archive(saved.name, "Metadata/plate_1.gcode", 200_000)
        val next = archive("next.gcode.3mf", "Metadata/plate_2.gcode", 3_000)
        ExportFiles.replace(app.contentResolver, Uri.fromFile(saved), next)
        assertArrayEquals(next.readBytes(), saved.readBytes())
    }

    @Test
    fun aProviderThatKnowsOnlyThePlainModeStillEndsUpWithNothingButTheNewFile() {
        provider.refused = setOf("wt")
        archive(saved.name, "Metadata/plate_1.gcode", 200_000)
        val next = archive("next.gcode.3mf", "Metadata/plate_2.gcode", 3_000)
        ExportFiles.replace(app.contentResolver, document, next)
        assertEquals(listOf("wt", "w"), provider.asked)
        assertArrayEquals(next.readBytes(), saved.readBytes())
    }

    @Test
    fun aDocumentThatCannotBeOpenedIsReportedAndKeepsWhatItHeld() {
        provider.refused = setOf("wt", "w")
        val old = archive(saved.name, "Metadata/plate_1.gcode", 5_000).readBytes()
        val next = archive("next.gcode.3mf", "Metadata/plate_2.gcode", 3_000)
        assertThrows(FileNotFoundException::class.java) { ExportFiles.replace(app.contentResolver, document, next) }
        assertArrayEquals(old, saved.readBytes())
    }

    @Test
    fun aPrintFileThatIsGoneLeavesTheDocumentAsItWas() {
        val old = archive(saved.name, "Metadata/plate_1.gcode", 5_000).readBytes()
        val gone = File(folder.root, "gone.gcode.3mf")
        assertThrows(FileNotFoundException::class.java) { ExportFiles.replace(app.contentResolver, document, gone) }
        assertArrayEquals(old, saved.readBytes())
        assertEquals("the document is not even opened", emptyList<String>(), provider.asked)
    }
}
