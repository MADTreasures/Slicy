package io.github.madtreasures.slicy.core

import android.app.Application
import android.net.Uri
import io.github.madtreasures.slicy.R
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the user is told when Android does not let the app read a file that another app handed
 * over: the app's own words with their explanation, not those of the system.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class OpenRefusedTest : PrintFileCase() {
    @Test
    fun aFileThatTheAppMayNotReadGetsAMessageThatSaysWhatToDo() {
        val repo = project(1)
        val before = repo.state.value
        val provider = Robolectric.setupContentProvider(ImportCopyTest.Provider::class.java, "models")
        provider.name = "cube.stl"
        provider.denial = "Permission Denial: reading models/cube uri content://models/cube requires that you obtain access using ACTION_OPEN_DOCUMENT or related APIs"
        val links = listOf(
            // the path of a file in the shared storage, as an older file manager hands it over
            Uri.parse("file:///storage/emulated/0/Download/cube.stl"),
            // a link without the permission to read it, or whose permission has ended
            Uri.parse("content://models/cube"),
        )
        for (link in links) {
            repo.open(listOf(link))
            val after = repo.await()
            val failure = runBlocking { withTimeout(10_000) { repo.notices.first() } } as Notice.Failure
            assertEquals(link.toString(), R.string.error_file, failure.titleRes)
            assertEquals(link.toString(), app.getString(R.string.error_file_access), failure.detail)
            assertEquals(link.toString(), R.string.error_file_access_info, failure.infoRes)
            assertEquals(link.toString(), before, after)
            assertTrue(File(app.cacheDir, "import").listFiles().isNullOrEmpty())
        }
        assertEquals(emptyList<Int>(), repo.told())
    }
}
