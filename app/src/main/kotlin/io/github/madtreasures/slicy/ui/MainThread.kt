package io.github.madtreasures.slicy.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

// The repositories change their state on other threads: the engine's own, those of the printer
// connection, those of file work. None of them has a Looper, and Android builds a dialog only on a
// thread that has one. So whatever the screen takes over from them, it takes over on the main thread.
// On a phone the coroutines of a screen run there anyway; under test they run on whichever thread
// resumes them, and a frame could then be composed on the engine's thread.

/** The state of a repository as the screen reads it: written only on the main thread. */
@Composable
fun <T> StateFlow<T>.collectOnMain(): State<T> = collectAsStateWithLifecycle(context = Dispatchers.Main.immediate)

/** A scope for the coroutines of a screen that hands results of other threads to the screen. */
@Composable
fun rememberMainScope(): CoroutineScope = rememberCoroutineScope { Dispatchers.Main.immediate }

/** Runs [block] on the main thread: what it writes for the screen is written there. */
suspend fun <T> onMain(block: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.Main.immediate, block)

/** Collects [this] on the main thread. */
suspend fun <T> Flow<T>.collectOnMain(collector: suspend (T) -> Unit) = onMain { collect { collector(it) } }
