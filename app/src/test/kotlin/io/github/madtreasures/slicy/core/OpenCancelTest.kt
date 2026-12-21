package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.EngineException
import io.github.madtreasures.slicy.engine.SlicerEngine
import io.github.madtreasures.slicy.journey.TestModels
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Giving up a file that is being opened, with the real engine: while it is copied, when its last
 * byte has just arrived, and while the engine reads it. The project is as before each time, and
 * nothing of the file stays behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class OpenCancelTest : PrintFileCase() {
    /**
     * A file that is still arriving. With [bytes] it ends after them, without it never. Before the
     * read that follows byte [pause] its source waits until the test lets it [go] on.
     */
    private class Arriving(private val bytes: ByteArray?, private val pause: Long) : InputStream() {
        val waiting = CountDownLatch(1)
        val go = CountDownLatch(1)

        @Volatile
        var taken = 0L
            private set

        @Volatile
        var closed = false
            private set

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (taken >= pause) {
                waiting.countDown()
                check(go.await(60, TimeUnit.SECONDS)) { "nobody let the source go on" }
            }
            if (bytes == null) {
                // a test that would let the copy run on fails instead of filling the disk
                if (taken >= pause + 8 * MEBIBYTE) throw AssertionError("the copy went on after $taken bytes")
                target.fill(7, offset, offset + length)
                taken += length
                return length
            }
            val from = taken.toInt()
            if (from >= bytes.size) return -1
            val count = minOf(bytes.size - from, length)
            bytes.copyInto(target, offset, from, from + count)
            taken += count
            return count
        }

        override fun close() {
            closed = true
        }
    }

    private fun copies(): List<File> = File(app.cacheDir, "import").walkTopDown().filter { it.isFile }.toList()

    private fun assertNothingIsLeft() {
        assertEquals(emptyList<File>(), copies())
        assertTrue("no empty folder of a copy either", File(app.cacheDir, "import").listFiles().isNullOrEmpty())
    }

    /** A document of another app under [name] that arrives as [stream] does. */
    private fun document(name: String, stream: InputStream): Uri {
        val provider = Robolectric.setupContentProvider(ImportCopyTest.Provider::class.java, "models")
        provider.name = name
        val uri = Uri.parse("content://models/${System.nanoTime()}")
        shadowOf(app.contentResolver).registerInputStream(uri, stream)
        return uri
    }

    /** Presses Cancel at the moment at which [stream] waits, and lets the source go on. */
    private fun EngineRepository.cancelWhileWaiting(stream: Arriving): EngineState {
        assertTrue("the source was asked for its next bytes", stream.waiting.await(60, TimeUnit.SECONDS))
        assertEquals(BusyKind.OPENING, state.value.busy?.kind)
        cancel()
        assertTrue("the dialog says that it is being cancelled", state.value.busy?.cancelling == true)
        stream.go.countDown()
        return await()
    }

    @Test
    fun aFileThatIsBeingOpenedIsGivenUpAndLeavesNothingBehind() {
        // one engine for the whole test: the project is as before after each cancel
        val repo = project(1)
        val before = repo.state.value
        val cube = folder.newFile("Zweiter.stl")
        TestModels.cube(cube, 20f)

        // While it is copied. A model that never ends, as a broken source sends it: one mebibyte has arrived.
        val endless = Arriving(null, pause = MEBIBYTE)
        repo.open(listOf(document("riesig.stl", endless)))
        assertTrue("the source was asked for its next bytes", endless.waiting.await(60, TimeUnit.SECONDS))
        assertFalse("what has arrived is on the phone", copies().isEmpty())
        val copying = repo.cancelWhileWaiting(endless)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())
        assertTrue("the copy ended with the block that was on its way: ${endless.taken} bytes", endless.taken <= MEBIBYTE + 2 * BLOCK)
        assertTrue(endless.closed)
        assertNothingIsLeft()
        assertEquals(before, copying)

        // With its last byte. The whole file has arrived, only its end has not been said: no block
        // of the copy follows at which the cancel could count. A STEP file would ask for its quality next.
        val bytes = ("ISO-10303-21;\nHEADER;\n" + "/* a part */\n".repeat(120) + "ENDSEC;\nDATA;\nENDSEC;\nEND-ISO-10303-21;\n").toByteArray()
        val step = Arriving(bytes, pause = bytes.size.toLong())
        repo.open(listOf(document("Teil.step", step)))
        val arrived = repo.cancelWhileWaiting(step)
        assertEquals(bytes.size.toLong(), step.taken)
        assertNull("no question about a file that was given up", arrived.pendingStep)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())
        assertNothingIsLeft()
        assertEquals(before, arrived)

        // While the engine reads it. The engine reports how far it is: the copy is over, and the
        // engine cannot be stopped in the middle of a file. The first model is one that goes onto the
        // plate at once, the second so small that the app would ask whether it was drawn in inches.
        val tiny = folder.newFile("Winzig.stl")
        TestModels.cube(tiny, 1.5f)
        for (model in listOf(cube, tiny)) {
            repo.open(listOf(Uri.fromFile(model)))
            val reading = repo.cancelAt { it.kind == BusyKind.OPENING && it.percent >= 0 }
            assertEquals(model.name, listOf(R.string.notice_cancelled), repo.told())
            assertNull("${model.name}: no question about a file that was given up", reading.pendingImport)
            assertNothingIsLeft()
            assertEquals(model.name, before, reading)
            // what the engine has read does not wait for a later import
            assertThrows(model.name, EngineException::class.java) { runBlocking { SlicerEngine.run { importPending() } } }
            assertEquals(model.name, before.scene.objects.size, runBlocking { SlicerEngine.run { scene().objects.size } })
        }
        // without a cancel the small one does ask: it is the case that the test means
        repo.open(listOf(Uri.fromFile(tiny)))
        assertEquals("in", repo.await().pendingImport?.info?.unitHint)
        repo.cancelImport()
        assertNull(repo.await().pendingImport)
        // the dialog's own Cancel clears up behind the scenes
        val start = System.nanoTime()
        while (copies().isNotEmpty()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(60)) { "the copy of the model that was asked about is still there" }
            Thread.sleep(10)
        }
        repo.await()

        // Cancel gives up one file, as in the dialog of an import: the next one of the same share is still opened.
        val next = Arriving(null, pause = MEBIBYTE)
        repo.open(listOf(document("riesig.stl", next), Uri.fromFile(cube)))
        val both = repo.cancelWhileWaiting(next)
        assertEquals(listOf(R.string.notice_cancelled), repo.told())
        assertEquals(before.scene.objects.size + 1, both.scene.objects.size)
        assertNothingIsLeft()

        // and the file that was given up opens as ever
        repo.open(listOf(Uri.fromFile(cube)))
        assertEquals(before.scene.objects.size + 2, repo.await().scene.objects.size)
        assertEquals(emptyList<Int>(), repo.told())
        assertNothingIsLeft()
    }

    private companion object {
        const val MEBIBYTE = 1024L * 1024
        const val BLOCK = 256L * 1024
    }
}
