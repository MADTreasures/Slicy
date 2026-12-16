package io.github.madtreasures.slicy.journey

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The list of explanations that the checks of the screens use ([Explanations]) is whole: every text
 * that the app puts behind a ⓘ is on it, and each has a German and an English text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExplanationsTest {
    private fun texts(locale: Locale): Map<String, String> {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val configuration = Configuration(base.resources.configuration).apply { setLocale(locale) }
        return Explanations.texts(base.createConfigurationContext(configuration))
    }

    @Test
    fun everyExplanationHasAGermanAndAnEnglishText() {
        val names = Explanations.names()
        assertTrue("the explanations are known: ${names.size}", names.size > 50)
        val english = texts(Locale.ENGLISH)
        val german = texts(Locale.GERMAN)
        for (name in names) {
            val en = english.getValue(name).trim()
            val de = german.getValue(name).trim()
            assertTrue("\"$name\" explains something in English: \"$en\"", en.length > 10)
            assertTrue("\"$name\" explains something in German: \"$de\"", de.length > 10)
            assertNotEquals("\"$name\" is translated", en, de)
        }
    }

    /**
     * The arguments of each call of [function] in [source], split at the commas between them; named
     * arguments keep their names ("info = …").
     */
    private fun calls(source: String, function: String): List<List<String>> {
        val found = ArrayList<List<String>>()
        var from = 0
        while (true) {
            val at = source.indexOf("$function(", from)
            if (at < 0) return found
            from = at + function.length + 1
            if (at > 0 && (source[at - 1].isLetterOrDigit() || source[at - 1] == '_')) continue
            val args = ArrayList<String>()
            var depth = 0
            var begin = from
            var i = from
            while (i < source.length) {
                val c = source[i]
                when {
                    c == '(' || c == '{' || c == '[' -> depth++
                    (c == ')' || c == '}' || c == ']') && depth > 0 -> depth--
                    c == ')' -> {
                        args.add(source.substring(begin, i).trim())
                        break
                    }
                    c == ',' && depth == 0 -> {
                        args.add(source.substring(begin, i).trim())
                        begin = i + 1
                    }
                }
                i++
            }
            found.add(args.filter { it.isNotEmpty() })
        }
    }

    private val string = Regex("""R\.string\.(\w+)""")

    /**
     * The strings that the code hands to a ⓘ – the text of an [io.github.madtreasures.slicy.ui.InfoButton],
     * the `info` of the components that have one, of an issue and of a failure – are explanations by
     * their names: the checks that know the explanations by their names know them all.
     */
    @Test
    fun everyStringBehindAnInfoIsKnownAsAnExplanation() {
        val sources = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.map { it.readText() }.toList()
        assertTrue("the sources are found from ${File("").absolutePath}", sources.size > 20)
        val handed = sortedSetOf<String>()
        for (source in sources) {
            // info = … wherever it is passed by name
            Regex("""\binfo\s*=\s*([^\n]*)""").findAll(source).forEach { line -> string.findAll(line.groupValues[1]).forEach { handed.add(it.groupValues[1]) } }
            fun argument(function: String, position: Int, name: String) {
                for (args in calls(source, function)) {
                    val named = args.firstOrNull { it.startsWith("$name =") || it.startsWith("$name=") }
                    val arg = named ?: args.filterNot { Regex("""^\w+\s*=""").containsMatchIn(it) }.getOrNull(position) ?: continue
                    string.findAll(arg).forEach { handed.add(it.groupValues[1]) }
                }
            }
            argument("InfoButton", 1, "text")
            argument("Issue", 1, "info")
            argument("Failure", 2, "infoRes")
        }
        assertTrue("the code hands strings to its ⓘ: ${handed.size}", handed.size > 50)
        val known = Explanations.names().toSet()
        assertEquals("strings behind a ⓘ that the checks do not know as explanations", emptyList<String>(), handed.filter { it !in known })
    }
}
