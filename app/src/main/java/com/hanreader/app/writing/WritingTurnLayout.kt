package com.hanreader.app.writing

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Long prompts and pronunciation diagnostics must leave a usable square and reachable controls.
 * The pad consumes stylus/finger strokes. The surrounding column can scroll between turns. */
@Composable
internal fun ColumnScope.WritingTurnLayout(
    scrollable: Boolean, longPrompt: Boolean, content: @Composable ColumnScope.(Modifier) -> Unit,
) {
    if (!scrollable) {
        content(Modifier.weight(1f).fillMaxWidth())
        return
    }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val room = maxHeight - if (longPrompt) 358.dp else 266.dp
        val side = minOf(maxWidth, room.coerceAtLeast(212.dp), 520.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content(Modifier.fillMaxWidth().height(side))
        }
    }
}
