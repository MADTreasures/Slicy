package io.github.madtreasures.slicy.core

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.foreign.FOREIGN_STORAGE_RESERVE
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the app reads of a file before it knows that it is a model, and how much of one it takes: a
 * tap on the wrong file, or a stream that never ends, must not fill the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ImportCopyTest {
    /** Says what a source knows of its document: a name, a size, both or neither. With [denial] it refuses to open it. */
    class Provider : ContentProvider() {
        var name: String? = null
        var size: Long? = null
        var denial: String? = null

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            denial?.let { throw SecurityException(it) }
            return super.openFile(uri, mode)
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) =
            MatrixCursor(projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).also { cursor ->
                cursor.addRow(cursor.columnNames.map { if (it == OpenableColumns.DISPLAY_NAME) name else if (it == OpenableColumns.SIZE) size else null })
            }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
    }

    /**
     * Bytes without an end, as a broken or hostile source sends them. It counts what was taken, and
     * a test that would let the copy run on fails after [most] bytes instead of filling the disk.
     */
    private class Endless(private val head: ByteArray, private val most: Long, private val filler: Byte = 7) : InputStream() {
        var taken = 0L
            private set
        var closed = false
            private set

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (taken >= most) throw AssertionError("the copy went on after $taken bytes")
            for (i in 0 until length) {
                val at = taken + i
                target[offset + i] = if (at < head.size) head[at.toInt()] else filler
            }
            taken += length
            return length
        }

        override fun close() {
            closed = true
        }
    }

    /** Files of other apps: outside the app's own folders. */
    @get:Rule
    val folder = TemporaryFolder()

    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private lateinit var provider: Provider
    private val uri = Uri.parse("content://models/42")
    private val mebibyte = 1024L * 1024
    private val plenty: (File) -> Long = { Long.MAX_VALUE }

    @Before
    fun prepare() {
        provider = Robolectric.setupContentProvider(Provider::class.java, "models")
    }

    private fun source(name: String?, size: Long?, stream: InputStream) {
        provider.name = name
        provider.size = size
        shadowOf(app.contentResolver).registerInputStream(uri, stream)
    }

    private fun copies(): List<File> = File(app.cacheDir, "import").walkTopDown().filter { it.isFile }.toList()

    private fun assertNothingIsLeft() {
        assertEquals(emptyList<File>(), copies())
        assertTrue("no empty folder of a copy either", File(app.cacheDir, "import").listFiles().isNullOrEmpty())
    }

    /**
     * The head of a video file: no model starts like this. Where an STL counts its triangles it holds
     * [count], as if it were an STL of 84 + 50 × [count] bytes.
     */
    private fun video(count: Int): ByteArray = ByteArray(512) { (it * 31 + 5).toByte() }.also { bytes ->
        "\u0000\u0000\u0000\u0018ftypmp42".toByteArray(Charsets.ISO_8859_1).copyInto(bytes)
        for (i in 0 until 4) bytes[80 + i] = (count shr (8 * i)).toByte()
    }

    /** A binary STL as programs write it; its first 80 bytes may hold anything. */
    private fun binaryStl(triangles: Int, declared: Int = triangles): ByteArray {
        val bytes = ByteArray(84 + triangles * 50) { (it % 251).toByte() }
        "made by a scanner".toByteArray().copyInto(bytes)
        for (i in 0 until 4) bytes[80 + i] = (declared shr (8 * i)).toByte()
        return bytes
    }

    @Test
    fun aModelWithALongNameInAnotherScriptIsCopied() {
        // 200 signs of three bytes each: more than a file name may have, in characters and in bytes
        val model = binaryStl(12)
        source("模".repeat(200) + ".stl", model.size.toLong(), ByteArrayInputStream(model))
        val copy = ImportFiles.copyToCache(app, uri)
        assertEquals("模".repeat(65) + ".stl", copy.displayName)
        assertEquals(copy.displayName, copy.file.name)
        assertArrayEquals(model, copy.file.readBytes())
        // a name without an extension gets one, and still fits
        source("模".repeat(200), model.size.toLong(), ByteArrayInputStream(model))
        val named = ImportFiles.copyToCache(app, uri)
        assertEquals("模".repeat(66) + ".stl", named.displayName)
        assertArrayEquals(model, named.file.readBytes())
    }

    @Test
    fun aFileThatIsNoModelIsRefusedAfterItsFirstBytes() {
        // A video of 3 GB, picked by mistake: its name and its first bytes say that it is no model.
        // Read as an STL its head would announce 2 GB, a size that the app opens, but not this file's.
        val stream = Endless(video(count = 40_000_000), most = 8 * mebibyte)
        source("Urlaub.mp4", 3072 * mebibyte, stream)
        val refused = assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, uri) }
        assertEquals("Urlaub.mp4", refused.displayName)
        assertTrue("only the head was read: ${stream.taken} bytes", stream.taken <= 512)
        assertTrue(stream.closed)
        assertNothingIsLeft()
    }

    @Test
    fun aStreamOfZerosWithoutAnEndIsRefusedAfterItsFirstBytes() {
        // what another app can make the phone read: nothing in it, and no end
        val stream = Endless(ByteArray(0), most = 8 * mebibyte, filler = 0)
        source(null, null, stream)
        assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, uri) }
        assertTrue("only the head was read: ${stream.taken} bytes", stream.taken <= 512)
        assertNothingIsLeft()
    }

    @Test
    fun aFileOfAnotherKindWithoutAStatedSizeIsReadNoFurtherThanAnStlOfItsHeadWouldGo() {
        // the bytes where an STL counts its triangles say 3000: such an STL has 150 084 bytes
        val stream = Endless(video(count = 3000), most = 8 * mebibyte)
        source("Sicherung.bin", null, stream)
        assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, uri) }
        assertTrue("the copy ended where the STL would have ended: ${stream.taken} bytes", stream.taken <= 150_084 + 256 * 1024)
        assertNothingIsLeft()

        // an STL of that head would be larger than anything the app opens: nothing of it is copied
        val other = Endless(video(count = 0x7F7F7F7F), most = 8 * mebibyte)
        source("Sicherung.bin", null, other)
        assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, uri) }
        assertTrue("only the head was read: ${other.taken} bytes", other.taken <= 512)
        assertNothingIsLeft()
    }

    @Test
    fun aModelWithoutAnEndStopsAtTheLimit() {
        // the name of a model, so the first bytes rule nothing out: the copy ends at the limit
        val limit = 3 * mebibyte
        for (name in listOf("endlos.stl", "endlos.3MF", "endlos.obj", "endlos.step")) {
            val head = if (name.endsWith(".step")) "ISO-10303-21;\nHEADER;\n".toByteArray() else ByteArray(0)
            val stream = Endless(head, most = limit + mebibyte)
            source(name, null, stream)
            val refused = assertThrows(name, ImportFailure::class.java) { ImportFiles.copyToCache(app, uri, limit, plenty) }
            assertEquals(name, R.string.error_file_too_large, refused.textRes)
            assertEquals(name, R.string.error_file_too_large_info, refused.infoRes)
            assertTrue("$name: read as far as the limit, ${stream.taken} bytes", stream.taken in limit..limit + 256 * 1024)
            assertTrue(name, stream.closed)
            assertNothingIsLeft()
        }
    }

    @Test
    fun aModelOfExactlyTheLimitIsTaken() {
        val bytes = binaryStl(triangles = 2000)
        source("Würfel.stl", bytes.size.toLong(), ByteArrayInputStream(bytes))
        val copy = ImportFiles.copyToCache(app, uri, bytes.size.toLong(), plenty)
        assertArrayEquals(bytes, copy.file.readBytes())
        copy.delete()
        source("Würfel.stl", bytes.size.toLong(), ByteArrayInputStream(bytes))
        assertThrows(ImportFailure::class.java) { ImportFiles.copyToCache(app, uri, bytes.size - 1L, plenty) }
        assertNothingIsLeft()
    }

    @Test
    fun theCopyLeavesTheReserveOfFreeStorage() {
        // a phone with 2 MiB more than the reserve; what the copy has written is no longer free
        val room = FOREIGN_STORAGE_RESERVE + 2 * mebibyte
        var least = Long.MAX_VALUE
        val free: (File) -> Long = { directory ->
            (room - directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }).also { least = minOf(least, it) }
        }
        val stream = Endless(ByteArray(0), most = 8 * mebibyte)
        source("gross.stl", null, stream)
        val refused = assertThrows(ImportFailure::class.java) { ImportFiles.copyToCache(app, uri, 64 * mebibyte, free) }
        assertEquals(R.string.error_file_storage, refused.textRes)
        assertEquals(R.string.error_file_storage_info, refused.infoRes)
        assertTrue("the reserve stayed free at every moment: $least bytes", least >= FOREIGN_STORAGE_RESERVE)
        assertTrue("the copy used the room that there was: ${stream.taken} bytes", stream.taken >= mebibyte)
        assertNothingIsLeft()

        // a model that fits is taken, however little is left after it
        val bytes = binaryStl(triangles = 20_000)
        source("passt.stl", null, ByteArrayInputStream(bytes))
        val copy = ImportFiles.copyToCache(app, uri, 64 * mebibyte, free)
        assertArrayEquals(bytes, copy.file.readBytes())
        copy.delete()
    }

    @Test
    fun theCopyCanBeGivenUpAtEveryBlock() {
        class GivenUp : RuntimeException()
        val stream = Endless(ByteArray(0), most = 8 * mebibyte)
        source("lang.stl", null, stream)
        var blocks = 0
        val thrown = GivenUp()
        val seen = assertThrows(GivenUp::class.java) {
            ImportFiles.copyToCache(app, uri) { if (++blocks > 4) throw thrown }
        }
        assertSame("what the caller throws is what the caller gets", thrown, seen)
        assertTrue("the copy ended with the block at which it was given up: ${stream.taken} bytes", stream.taken <= 512 + 4 * 256 * 1024)
        assertTrue(stream.closed)
        assertNothingIsLeft()

        // also before the first byte is written
        source("lang.stl", null, Endless(ByteArray(0), most = 8 * mebibyte))
        assertThrows(GivenUp::class.java) { ImportFiles.copyToCache(app, uri) { throw thrown } }
        assertNothingIsLeft()
    }

    @Test
    fun aBinaryStlIsRecognisedWithoutANameAsBefore() {
        val bytes = binaryStl(triangles = 12_000) // 600 084 bytes: more than one block of the copy
        // the source says the right size, says none, or says 0 for "unknown"
        for (stated in listOf(bytes.size.toLong(), null, 0L)) {
            source(null, stated, ByteArrayInputStream(bytes))
            val copy = ImportFiles.copyToCache(app, uri)
            assertEquals("42.stl", copy.displayName)
            assertFalse(copy.isStep)
            assertArrayEquals(bytes, copy.file.readBytes())
            copy.delete()
        }
        // the smallest ones end within the first bytes that are looked at
        for (triangles in listOf(0, 1, 8)) {
            val small = binaryStl(triangles)
            source("scan", small.size.toLong(), ByteArrayInputStream(small))
            val copy = ImportFiles.copyToCache(app, uri)
            assertEquals("scan.stl", copy.displayName)
            assertArrayEquals(small, copy.file.readBytes())
            copy.delete()
        }
        // one byte more or less than its head says, and it is no STL
        for (other in listOf(bytes + 0, bytes.copyOf(bytes.size - 1))) {
            source(null, null, ByteArrayInputStream(other))
            assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, uri) }
            assertNothingIsLeft()
        }
        // a size that the source states is believed: of another size than the head says, nothing is copied
        val stream = Endless(bytes, most = 8 * mebibyte)
        source(null, bytes.size + 50L, stream)
        assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, uri) }
        assertTrue("only the head was read: ${stream.taken} bytes", stream.taken <= 512)
        assertNothingIsLeft()
    }

    @Test
    fun aFileWithTheNameOfAModelIsCopiedWholeWhateverItsSourceSaysOfItsSize() {
        val stl = binaryStl(triangles = 12_000)
        val obj = ("# a comment\n" + "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".repeat(40_000)).toByteArray()
        val text = ("solid cube\n" + " facet normal 0 0 1\n  outer loop\n   vertex 0 0 0\n   vertex 1 0 0\n   vertex 0 1 0\n  endloop\n endfacet\n".repeat(6_000) + "endsolid\n").toByteArray()
        for ((name, bytes) in listOf("Teil.STL" to stl, "Teil.obj" to obj, "Text.stl" to text, "ohne Endung" to text)) {
            for (stated in listOf(null, 0L, 17L, bytes.size.toLong(), 9_999_999_999L)) {
                source(name, stated, ByteArrayInputStream(bytes))
                val copy = ImportFiles.copyToCache(app, uri)
                assertEquals("$name $stated", if (name.contains('.')) name else "$name.stl", copy.displayName)
                assertArrayEquals("$name $stated", bytes, copy.file.readBytes())
                copy.delete()
            }
        }
    }

    @Test
    fun aFileOnThePhoneIsJudgedByItsRealSize() {
        // a binary STL under a name that says nothing
        val bytes = binaryStl(triangles = 12_000)
        val model = File(folder.root, "scan").apply { writeBytes(bytes) }
        val copy = ImportFiles.copyToCache(app, Uri.fromFile(model))
        assertEquals("scan.stl", copy.displayName)
        assertArrayEquals(bytes, copy.file.readBytes())
        copy.delete()
        // something else of that head, longer than the STL would be
        val other = File(folder.root, "daten").apply { writeBytes(bytes + ByteArray(2 * 1024 * 1024)) }
        assertThrows(UnsupportedFileException::class.java) { ImportFiles.copyToCache(app, Uri.fromFile(other)) }
        assertNothingIsLeft()
    }

    /**
     * What Android does not let the app read gets one answer that says so and what to do instead:
     * the words of the system ("open failed: EACCES", "Permission Denial: …") help nobody.
     */
    @Test
    fun aFileThatTheAppMayNotReadIsAnsweredInTheAppSOwnWords() {
        fun assertRefused(uri: Uri) {
            val refused = assertThrows(uri.toString(), ImportFailure::class.java) { ImportFiles.copyToCache(app, uri) }
            assertEquals(uri.toString(), R.string.error_file_access, refused.textRes)
            assertEquals(uri.toString(), R.string.error_file_access_info, refused.infoRes)
            assertFalse("the words of the system are not passed on: ${refused.message}", refused.message.orEmpty().contains("cube"))
            assertNothingIsLeft()
        }
        // the path of a file in the shared storage, as an older file manager hands it over: not there for this app
        assertRefused(Uri.parse("file:///storage/emulated/0/Download/cube.stl"))
        // a file that is there and may not be read (who runs the tests may read every file: then this case says nothing)
        val locked = File(folder.root, "cube.stl").apply { writeBytes(binaryStl(triangles = 12)) }
        if (locked.setReadable(false, false) && !locked.canRead()) assertRefused(Uri.fromFile(locked))
        // a link without the permission to read it, or whose permission has ended
        provider.name = "cube.stl"
        provider.denial = "Permission Denial: reading models/cube uri content://models/cube requires that you obtain access using ACTION_OPEN_DOCUMENT or related APIs"
        assertRefused(Uri.parse("content://models/cube"))

        // what is wrong with a file for another reason keeps its own answer
        provider.denial = null
        assertThrows(FileNotFoundException::class.java) { ImportFiles.copyToCache(app, Uri.parse("content://models/cube")) }
        assertThrows(FileNotFoundException::class.java) { ImportFiles.copyToCache(app, Uri.fromFile(folder.newFolder("cube.stl.d"))) }
        assertNothingIsLeft()
    }

    @Test
    fun theTextsNameTheLimitThatApplies() {
        assertEquals(4L * 1024 * 1024 * 1024, ImportFiles.MAX_BYTES)
        for (locale in listOf(Locale.ENGLISH, Locale.GERMAN)) {
            val configuration = Configuration(app.resources.configuration).apply { setLocale(locale) }
            val text = (app as Context).createConfigurationContext(configuration).getString(R.string.error_file_too_large)
            assertTrue("$locale: $text", text.contains("${ImportFiles.MAX_BYTES shr 30} GB"))
        }
    }
}
