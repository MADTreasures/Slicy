package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.madtreasures.slicy.R

/**
 * The third part of the app: the print jobs that were sent from this phone. Nothing records them
 * yet, so the page says that there are none and promises nothing.
 */
@Composable
fun HistoryScreen() {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        TopBar(stringResource(R.string.tab_history))
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            EmptyState(SlicyIcons.Clock, stringResource(R.string.history_empty))
        }
    }
}
