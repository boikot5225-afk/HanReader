package com.hanreader.app.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.hanreader.app.Appearance

/** The whole choice wraps at large font scales. Don't push the headword into a narrow column. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DictionaryMarks(
    source: String?,
    onKnown: (Boolean) -> Unit,
    onMeaningOnly: (() -> Unit)?,
) {
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // A level or the absence of a mark is not the reader's answer.
        MarkChoice("Знаю", source == "manual") { onKnown(true) }
        if (onMeaningOnly != null) MarkChoice("Знаю смысл", source == MEANING_ONLY, onMeaningOnly)
        MarkChoice("Не знаю", source == ReaderViewModel.UNKNOWN) { onKnown(false) }
    }
}

@Composable
private fun MarkChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape)
            .border(1.dp, if (selected) colors.primary else colors.outline, shape)
            .background(if (selected) colors.primary else Color.Transparent)
            .selectable(selected, role = Role.RadioButton, onClick = { if (!selected) onClick() })
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge,
            textDecoration = if (selected) TextDecoration.Underline else null,
            color = if (selected) colors.onPrimary else colors.onSurface)
    }
}

@Composable
internal fun DictionaryMode(
    appearance: Appearance, temporary: Boolean, readingTitle: String?,
    known: Boolean, source: String?, name: Boolean, onSelectiveReading: (() -> Unit)?,
    clear: Boolean = false,
) {
    Text(dictionaryHelp(appearance, temporary, readingTitle, known, source, name, clear),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!temporary && readingTitle != null && appearance.pinyinMode == PinyinMode.ALL && onSelectiveReading != null) {
        TextButton(onClick = onSelectiveReading, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("Только незнакомые")
        }
    }
}
