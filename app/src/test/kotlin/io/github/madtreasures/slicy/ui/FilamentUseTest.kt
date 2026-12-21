package io.github.madtreasures.slicy.ui

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.engine.Scene
import java.util.Locale
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When removing a filament takes something with it, and what the app says about it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FilamentUseTest {
    private fun scene(vararg objects: String) = Scene.parse("""{"objects":[${objects.joinToString(",")}]}""")

    @Test
    fun aFilamentThatNothingIsPrintedWithIsNotInUse() {
        assertFalse(Scene.EMPTY.usesFilament(1))
        val plain = scene("""{"filament":1,"filaments":[1],"parts":[{"index":0,"filament":1}],"instances":[{"index":0}]}""")
        assertTrue(plain.usesFilament(1))
        assertFalse(plain.usesFilament(2))
        assertFalse(plain.usesFilament(3))
    }

    @Test
    fun objectsPartsAndPaintKeepAFilamentInUse() {
        // the object itself
        assertTrue(scene("""{"filament":2,"filaments":[2],"instances":[{"index":0}]}""").usesFilament(2))
        // one part of an object that is printed with another filament
        val part = scene("""{"filament":1,"filaments":[1,3],"parts":[{"index":0,"filament":1},{"index":1,"filament":3}],"instances":[{"index":0}]}""")
        assertTrue(part.usesFilament(3))
        assertFalse(part.usesFilament(2))
        // colour paint: the engine counts the painted colours among the filaments of the object
        val painted = scene(
            """{"filament":1,"filaments":[1,4],"painted":true,"paint":{"color":true},"parts":[{"index":0,"filament":1,"painted":true}],"instances":[{"index":0}]}""",
        )
        assertTrue(painted.usesFilament(4))
        assertFalse(painted.usesFilament(3))
        // an object on another plate counts as well: the filaments belong to the whole project
        val elsewhere = scene(
            """{"filament":1,"filaments":[1],"instances":[{"index":0,"plate":0}]}""",
            """{"filament":2,"filaments":[2],"instances":[{"index":0,"plate":1}]}""",
        )
        assertTrue(elsewhere.usesFilament(2))
    }

    private fun text(locale: Locale, id: Int): String {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(base.resources.configuration).apply { setLocale(locale) }
        return base.createConfigurationContext(configuration).getString(id)
    }

    /**
     * Taking over fewer spools than the project has filaments removes the surplus filaments. The
     * question before it used to say only that objects keep their filament number.
     */
    @Test
    fun theQuestionBeforeTakingOverThePrintersSpoolsSaysWhatFewerSpoolsCost() {
        val english = text(Locale.ENGLISH, R.string.filament_sync_info)
        assertTrue(english, "fewer spools" in english && "filament 1" in english && "painted" in english)
        val german = text(Locale.GERMAN, R.string.filament_sync_info)
        assertTrue(german, "weniger Spulen" in german && "Filament 1" in german && "bemalt" in german)
    }
}
