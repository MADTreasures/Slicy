package io.github.madtreasures.slicy

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import io.github.madtreasures.slicy.ui.SlicyRoot
import io.github.madtreasures.slicy.ui.SlicyTheme

class MainActivity : ComponentActivity() {
    private val app: SlicyApp get() = application as SlicyApp

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // a file that the app was opened with; not again when the activity is merely rebuilt
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            SlicyTheme {
                SlicyRoot(app.engine, app.printers, app.prefs)
            }
        }
    }

    /**
     * Turning the phone, a window of another size and the change between light and dark do not rebuild the
     * screen (see the manifest): Compose follows them by itself, and nothing that the user has open is lost.
     * Only the colour of the icons in the system bars has to be set again.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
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
        if (uris.isNotEmpty()) app.engine.open(uris)
    }
}
