package io.github.madtreasures.slicy.journey

import android.content.Context
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.SettingsLayout

/**
 * What counts as an explanation: texts that may only be read in an info box, behind their ⓘ. The
 * checks of every screen ([ScreenChecks]) fail when one of them stands on a screen unasked. A later
 * step that adds explanations adds them here, if their names do not say so already.
 */
object Explanations {
    /** The app's own explanations are the strings whose names end in this. */
    const val SUFFIX = "_info"

    /** Strings that explain although their names do not end in [SUFFIX]: none at the moment. */
    val alsoExplaining: List<String> = emptyList()

    /** Names of all the app's strings that explain. */
    fun names(): List<String> = R.string::class.java.fields.map { it.name }.filter { it.endsWith(SUFFIX) || it in alsoExplaining }.sorted()

    /** The id of the string with this name. */
    fun id(name: String): Int = R.string::class.java.getField(name).getInt(null)

    /**
     * The texts of the app's explanations in the language of [context], by name. Placeholders
     * ("%1$s") stand for anything that the app puts in.
     */
    fun texts(context: Context): Map<String, String> = names().associateWith { context.getString(id(it)) }

    /** Engine texts shorter than this are taken for labels, not explanations. */
    const val SHORTEST_ENGINE_TEXT = 30

    /**
     * What the engine has to say about its settings (the tooltips of the options), in the language
     * the engine runs in: for the print settings and the first filament's settings, as far as the
     * app's pages list them. By "scope/key".
     */
    suspend fun engineTooltips(engine: EngineRepository): Map<String, String> {
        // FilamentSettingsScreen adds the bed temperatures for the chosen plate to its first page.
        val bedKeys = SettingsLayout.bedTemperatureKeys(engine.state.value.catalog.bedType)
        val scopes = listOf(
            EngineSession.SCOPE_PROCESS to (SettingsLayout.essentials.flatMap { it.keys } + SettingsLayout.process.flatMap { page -> page.groups.flatMap { it.keys } }),
            EngineSession.filamentScope(0) to (SettingsLayout.filament.flatMap { page -> page.groups.flatMap { it.keys } } + bedKeys),
        )
        val tooltips = LinkedHashMap<String, String>()
        for ((scope, keys) in scopes) {
            for (info in engine.describeSettings(scope, keys.distinct())) {
                val text = info.tooltip.trim()
                if (text.length >= SHORTEST_ENGINE_TEXT) tooltips["$scope/${info.key}"] = text
            }
        }
        return tooltips
    }
}
