package io.github.madtreasures.slicy

import android.app.Application
import android.content.res.Configuration
import android.os.Process
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.core.Prefs
import io.github.madtreasures.slicy.core.PrinterRepository
import io.github.madtreasures.slicy.core.PrinterStore
import io.github.madtreasures.slicy.core.history.JobHistory
import java.io.File
import kotlin.random.Random

/**
 * The app has no account, no analytics and no server of its own. Everything it knows lives in
 * these objects and in the app's private storage.
 */
class SlicyApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var engine: EngineRepository
        private set
    lateinit var printers: PrinterRepository
        private set
    lateinit var history: JobHistory
        private set

    /**
     * The screen has taken what it was started or called with since this process began. Whatever a
     * file among that has put onto the plate lives as long as the process does, also when the screen
     * is closed and started again.
     */
    var startTaken = false

    /**
     * Tells this run of the app from an earlier one. What the screen saves for Android to hand back
     * when it builds the screen anew belongs to the plate and the jobs of the run that saved it.
     */
    var runId = Random.nextLong()
        internal set

    private var language = ""

    override fun onCreate() {
        super.onCreate()
        // Android also creates the Application in the isolated STEP service. That process
        // receives only file descriptors and must not start the slicer or printer connection.
        if (Process.isIsolated()) return
        prefs = Prefs(this)
        engine = EngineRepository(this, prefs)
        history = JobHistory(File(filesDir, "history"))
        printers = PrinterRepository(this, prefs, PrinterStore(this), history)
        language = currentLanguage(resources.configuration)
        engine.start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::engine.isInitialized) return
        val now = currentLanguage(newConfig)
        if (now != language) {
            language = now
            engine.onLanguageChanged()
        }
    }

    private fun currentLanguage(configuration: Configuration): String =
        if (configuration.locales.isEmpty) "" else configuration.locales[0].language
}
