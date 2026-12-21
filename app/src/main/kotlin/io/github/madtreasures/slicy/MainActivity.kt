package io.github.madtreasures.slicy

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import io.github.madtreasures.slicy.ui.SlicyRoot
import io.github.madtreasures.slicy.ui.SlicyTheme
import io.github.madtreasures.slicy.ui.UiState

/**
 * Turning the phone, a window of another size and the change between the system's light and dark look
 * do not rebuild the screen (see the manifest): Compose follows the first two by itself, and nothing
 * that the user has open is lost. The look of the app does not follow the system: it is dark always.
 */
class MainActivity : ComponentActivity() {
    private val app: SlicyApp get() = application as SlicyApp

    /** The same object that the screens use: which part of the app is open. */
    private val ui: UiState by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // light icons on the app's dark background in both system bars, whatever the system is set to
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // A file that the app was opened with; not again when the activity is merely rebuilt. And not
        // again when the app is fetched from the recent apps after Back has closed the screen (up to
        // Android 11): Android repeats the intent of last time then, and this process has taken its
        // file already. A new process has nothing of it, and opens the file as at the first start.
        val repeated = app.startTaken && ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !repeated) handleIntent(intent)
        setContent {
            SlicyTheme {
                SlicyRoot(app.engine, app.printers, app.prefs, app.history, app.runId)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        app.printers.setVisible(true)
    }

    override fun onStop() {
        app.printers.setVisible(false)
        super.onStop()
    }

    private fun handleIntent(intent: Intent?) {
        app.startTaken = true
        if (intent == null) return
        val uris: List<Uri> = try {
            when (intent.action) {
                Intent.ACTION_VIEW -> listOfNotNull(intent.data)
                Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE ->
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
                else -> emptyList()
            }
        } catch (e: RuntimeException) {
            emptyList() // an intent with unreadable extras
        }
        if (uris.isNotEmpty()) {
            // the file goes onto the plate, so the plate is what the user gets to see
            ui.showFiles()
            app.engine.open(uris)
        }
    }
}
