package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChapterRecallPanel(session: ChapterRecall, onChange: (ChapterRecall?) -> Unit, onBook: () -> Unit) {
    val prompt = session.current
    // A long answer may have been scrolled. Start each new prompt at the top.
    key(session.retry, session.number) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { onChange(null) }) { Text("К списку") }
                TextButton(onClick = onBook) { Text("К книге") }
            }
            val title = if (session.retry) "Ещё раз" else "Вспомни значение"
            Text("$title · ${session.number} из ${session.total}", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(prompt.shown, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                fontFamily = WordFont, fontWeight = FontWeight.SemiBold)
            Text(buildAnnotatedString {
                append(prompt.sentence)
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline),
                    prompt.focus.first, prompt.focus.last + 1)
            }, style = MaterialTheme.typography.bodyLarge, fontFamily = WordFont)
            if (session.revealed) {
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (prompt.reading.isNotBlank()) Text(prompt.reading, color = MaterialTheme.colorScheme.primary)
                    Text(prompt.answer, style = MaterialTheme.typography.titleMedium)
                    Text(prompt.source.label, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onChange(session.next()) }) { Text(if (session.last) "Завершить" else "Дальше") }
                    if (session.canRepeat) {
                        OutlinedButton(onClick = { onChange(session.next(repeat = true)) }) { Text("Повторить в конце") }
                    }
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onChange(session.reveal()) }) { Text("Показать значение") }
                    TextButton(onClick = { onChange(session.next()) }) { Text("Пропустить") }
                }
            }
        }
    }
}
