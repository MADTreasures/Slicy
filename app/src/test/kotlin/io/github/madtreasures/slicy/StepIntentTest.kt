package io.github.madtreasures.slicy

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Query the installed activity filters rather than building test copies of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 36], application = Application::class)
class StepIntentTest {
    private val types = listOf("model/step", "application/step", "application/x-step", "application/p21")
    private val sources = listOf("content://models/", "file:///sdcard/Download/")

    @Suppress("DEPRECATION")
    private fun opens(intent: Intent): Boolean {
        val app = ApplicationProvider.getApplicationContext<Application>()
        return app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.packageName == app.packageName && it.activityInfo.name == MainActivity::class.java.name }
    }

    private fun view(path: String, type: String?) = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(path), type)

    @Test
    fun viewByMimeTypeWithoutAFileName() {
        for (source in sources) for (type in types) {
            assertTrue("$source $type", opens(view(source + "42", type)))
        }
    }

    @Test
    fun viewByExtensionWithGenericOrMissingType() {
        val endings = listOf("step", "stp").flatMap { word ->
            word.fold(listOf("")) { prefixes, letter -> prefixes.flatMap { listOf(it + letter, it + letter.uppercaseChar()) } }
        }
        for (source in sources) for (ending in endings) {
            for (type in listOf(null, "application/octet-stream")) {
                val path = source + "gear.$ending"
                assertTrue("$path $type", opens(view(path, type)))
            }
            assertTrue("$source v2.$ending", opens(view(source + "gear.v2.$ending", "text/plain")))
            assertTrue("$source v2.3.$ending", opens(view(source + "gear.v2.3.$ending", null)))
        }
    }

    @Test
    fun shareAnUnnamedFileOrSeveralModelsOfDifferentTypes() {
        val opaque = Uri.parse("content://models/42")
        val other = Uri.parse("content://models/cube.stl")
        for (type in types + listOf("application/octet-stream", "*/*")) {
            val one = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, opaque)
            val mixed = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(other, opaque))
            assertTrue("SEND $type", opens(one))
            assertTrue("SEND_MULTIPLE $type", opens(mixed))
        }
    }

    @Test
    fun genericViewFiltersStayRestrictedToLocalModels() {
        for (source in sources) for (name in listOf("42", "part.slicystep", "part.step.txt", "part.pdf")) {
            assertFalse("$source$name", opens(view(source + name, "application/octet-stream")))
            assertFalse("$source$name", opens(view(source + name, null)))
        }
        assertFalse(opens(view("https://example.org/gear.step", "model/step")))
        assertFalse(opens(Intent(Intent.ACTION_SEND).setType("image/png")))
    }
}
