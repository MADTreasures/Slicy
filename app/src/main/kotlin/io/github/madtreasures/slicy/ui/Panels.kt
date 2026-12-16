package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged

/**
 * What a [ScrollingPanel] learns while it is laid out: the height of its highest row that has to be
 * seen whole, and the height of the part in which its rows scroll.
 */
@Stable
class PanelRoom {
    var tallest by mutableIntStateOf(0)
        private set

    /** The height of the part in which the rows scroll; [UNKNOWN] until it has been laid out. */
    var viewport by mutableIntStateOf(UNKNOWN)
        internal set

    fun report(height: Int) {
        if (height > tallest) tallest = height
    }

    /** A row would not fit into the part that scrolls: it could never be seen whole there. */
    val tight: Boolean get() = viewport != UNKNOWN && tallest > viewport + 1

    companion object {
        const val UNKNOWN = -1
    }
}

/** Tells the panel how high this row is: it has to fit whole into the part of the panel that scrolls. */
fun Modifier.wholeIn(room: PanelRoom): Modifier = onSizeChanged { room.report(it.height) }

/**
 * A panel with [head] at the top and [buttons] at the bottom, both in view, and [rows] between them,
 * which scroll where the room is short. Where the room is so short that a row would not fit between
 * head and buttons (a small phone held sideways with the largest font, half of a screen), that row
 * could never be seen whole: then the whole panel scrolls instead, buttons included.
 *
 * @param rowsModifier for the part that scrolls, while head and buttons stay; e.g. a limit of its height
 * @param rows rows that have to be seen whole report themselves with [wholeIn]
 */
@Composable
fun ScrollingPanel(
    modifier: Modifier = Modifier,
    rowsModifier: Modifier = Modifier,
    head: @Composable ColumnScope.() -> Unit = {},
    buttons: @Composable ColumnScope.() -> Unit = {},
    rows: @Composable ColumnScope.(PanelRoom) -> Unit,
) {
    BoxWithConstraints(modifier) {
        // learnt anew for every size of the panel; once the whole panel scrolls, it stays so for that size
        val room = remember(constraints.maxWidth, constraints.maxHeight) { PanelRoom() }
        if (room.tight) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                head()
                rows(room)
                buttons()
            }
        } else {
            Column {
                head()
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .then(rowsModifier)
                        .onSizeChanged { room.viewport = it.height }
                        .verticalScroll(rememberScrollState()),
                ) {
                    rows(room)
                }
                buttons()
            }
        }
    }
}
