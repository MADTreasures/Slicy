package io.github.madtreasures.slicy.core.foreign

import android.app.Application
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForeignArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val name = "Metadata/plate_1.gcode"
    private val gcode = "G1 X5 Y15 E1\n".repeat(20_000).toByteArray()

    private fun archive(vararg entries: Pair<String, ByteArray>): File {
        val file = File.createTempFile("job-", ".gcode.3MF", folder.root)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private suspend fun expect(problem: ForeignProblem, file: File, plate: Int = 1) {
        val before = folder.root.listFiles()!!.toSet()
        try {
            extractForeign(file, plate, {}, {})
            fail("Accepted $file instead of $problem")
        } catch (failure: ForeignFailure) {
            assertEquals(problem, failure.problem)
        }
        assertEquals(before, folder.root.listFiles()!!.toSet())
    }

    @Test
    fun theRequestedPlateAndItsOwnPictureAreSelectedRegardlessOfEntryOrderAndCase() = runBlocking {
        val png = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888)
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, png))
        val file = archive(
            name to byteArrayOf(1),
            "Metadata/plate_1.png" to byteArrayOf(2),
            "Metadata/plate_2.gcode.md5" to byteArrayOf(3),
            "MEtadata/PLATE_2.Gcode" to gcode,
            "metadata/Plate_2.PNG" to png.toByteArray(),
        )
        val updates = mutableListOf<Int>()
        var previews = 0
        val extracted = extractForeign(file, 2, {
            assertEquals(listOf(0), updates)
            assertEquals(512, it.width)
            assertEquals(256, it.height)
            previews++
        }, { updates.add(it) })
        assertEquals(1, previews)
        assertEquals(0, updates.first())
        assertEquals(100, updates.last())
        assertTrue(updates.size > 2 && updates.zipWithNext().all { it.first < it.second })
        assertArrayEquals(gcode, extracted.readBytes())
        assertEquals(folder.root, extracted.parentFile)
        assertEquals("gcode", extracted.extension)
        assertEquals(setOf(file, extracted), folder.root.listFiles()!!.toSet())
    }

    @Test
    fun noGuessingWhenPlateMissingAmbiguousOrOutsideMetadata() = runBlocking {
        expect(ForeignProblem.MISSING, archive(name to gcode), 2)
        expect(ForeignProblem.BROKEN, archive(name to gcode, name.uppercase() to gcode))
        expect(ForeignProblem.BROKEN, archive(name to byteArrayOf()))
        expect(ForeignProblem.BROKEN, archive("$name.md5" to gcode, "other/$name" to gcode))
        expect(ForeignProblem.BROKEN, archive("../$name" to gcode))
        assertFalse(File(folder.root.parentFile, name).exists())
    }

    @Test
    fun plainFilesStayInPlaceAndHaveTheSameExpandedLimit() = runBlocking {
        val file = folder.newFile("plain.GCODE")
        expect(ForeignProblem.BROKEN, file)
        file.writeBytes(gcode)
        val updates = mutableListOf<Int>()
        assertEquals(file, extractForeign(file, 1, { fail() }, { updates.add(it) }))
        assertEquals(listOf(0, 100), updates)
        RandomAccessFile(file, "rw").use { it.setLength(MAX_FOREIGN_GCODE_BYTES + 1) }
        expect(ForeignProblem.TOO_LARGE, file)
    }

    @Test
    fun malformedOrOversizedThumbnailsAreOptional() = runBlocking {
        val hugeHeader = ByteBuffer.allocate(40)
            .putLong(0x89504e470d0a1a0auL.toLong()).putInt(13).putInt(0x49484452)
            .putInt(Int.MAX_VALUE).putInt(320).array()
        for (picture in listOf(hugeHeader, byteArrayOf(1, 2, 3), ByteArray(2 * 1024 * 1024 + 1))) {
            val file = archive("Metadata/plate_1.png" to picture, name to gcode)
            val result = extractForeign(file, 1, { fail("Unexpected thumbnail") }, {})
            assertArrayEquals(gcode, result.readBytes())
        }
    }

    /** Change a small ZIP's central record without changing the compressed data. */
    private fun changed(offset: Int, value: Int): File {
        val file = archive(name to gcode)
        val data = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val central = data.getInt(data.capacity() - 6)
        data.putInt(central + offset, value)
        file.writeBytes(data.array())
        return file
    }

    @Test
    fun truncationBadCrcAndForgedSizesNeverLeavePartialOutput() = runBlocking {
        expect(ForeignProblem.BROKEN, changed(16, 0))
        expect(ForeignProblem.BROKEN, changed(24, 100))
        expect(ForeignProblem.BROKEN, changed(24, gcode.size + 1))
        expect(ForeignProblem.TOO_LARGE, changed(24, MAX_FOREIGN_GCODE_BYTES.toInt() + 1))
        val truncated = archive(name to gcode)
        RandomAccessFile(truncated, "rw").use { it.setLength(it.length() - 7) }
        expect(ForeignProblem.BROKEN, truncated)
    }

    @Test
    fun aZip64DirectoryIsSupportedAndBoundedBeforeOpeningTheArchive() = runBlocking {
        val file = archive(name to gcode)
        val ordinary = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val end = ordinary.capacity() - 22
        val zip64 = ByteBuffer.allocate(ordinary.capacity() + 56 + 20).order(ByteOrder.LITTLE_ENDIAN)
            .put(ordinary.array(), 0, end)
            .putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
            .putLong(1).putLong(1).putLong(ordinary.getInt(end + 12).toLong()).putLong(ordinary.getInt(end + 16).toLong())
            .putInt(0x07064b50).putInt(0).putLong(end.toLong()).putInt(1)
            .put(ordinary.array(), end, 22)
        file.writeBytes(zip64.array())
        assertArrayEquals(gcode, extractForeign(file, 1, {}, {}).readBytes())
        zip64.putLong(end + 40, 512L * 1024 * 1024)
        file.writeBytes(zip64.array())
        expect(ForeignProblem.TOO_LARGE, file)
    }

    @Test
    fun cancellationDuringDecompressionLeavesOnlyTheDownload() = runBlocking {
        val file = archive(name to gcode)
        val extraction = async {
            extractForeign(file, 1, {}, { if (it in 1..99) cancel() })
        }
        extraction.join()
        assertTrue(extraction.isCancelled)
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())
    }
}
