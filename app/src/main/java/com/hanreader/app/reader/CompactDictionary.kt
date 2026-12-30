package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconIcons
import com.hanreader.app.WordFont

/** No history, grading, web or AI work belongs to this first view. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompactDictionary(
    title: String,
    subtitle: String,
    hint: DictionaryHint,
    personalScope: MeaningScope?,
    otherSense: Boolean,
    isPhrase: Boolean,
    known: Boolean,
    onKnown: ((Boolean) -> Unit)?,
    saveLabel: String,
    saving: Boolean,
    feedback: String?,
    onSave: () -> Unit,
    voiceLabel: String,
    onSpeak: () -> Unit,
    onDetails: () -> Unit,
    onDismiss: () -> Unit,
    extraAction: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontFamily = WordFont, style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = colors.primary)
        }
        TextButton(onClick = onSpeak, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(LexiconIcons.Volume, if (isPhrase) "Озвучить выражение" else "Озвучить слово")
                Text(voiceLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
        IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, "Вернуться к чтению") }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val source = when (hint.source) {
            DictionaryHint.Source.OWN -> personalScope?.let { "Моё значение · ${it.about}" } ?: "Моё значение"
            DictionaryHint.Source.AI -> "По контексту · DeepSeek"
            DictionaryHint.Source.NAME -> "Имя собственное"
            DictionaryHint.Source.CONTEXT -> "По контексту"
            DictionaryHint.Source.ALTERNATIVES -> "Одно из значений"
            DictionaryHint.Source.DICTIONARY -> if (isPhrase) "Выражение" else "Словарное значение"
            DictionaryHint.Source.FALLBACK -> "Русского значения нет"
            DictionaryHint.Source.MISSING -> null
        }
        if (source != null) Text(source, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        // The whole article is under «Подробнее»; the reader's own words and DeepSeek's are never cut.
        val article = hint.source == DictionaryHint.Source.DICTIONARY || hint.source == DictionaryHint.Source.ALTERNATIVES ||
            hint.source == DictionaryHint.Source.FALLBACK
        Text(hint.text ?: "Нет в словаре", style = MaterialTheme.typography.titleLarge,
            maxLines = if (article) 3 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (otherSense) Text("Здесь у слова другое значение", style = MaterialTheme.typography.bodyMedium,
            color = colors.primary)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        if (hint.text != null) {
            Button(onClick = onSave, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = padding) {
                Text(if (saving) "Сохраняю…" else saveLabel)
            }
        }
        if (onKnown != null) {
            OutlinedButton(onClick = { onKnown(!known) }, modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = padding) {
                Text(when {
                    known -> "Не знаю"
                    isPhrase -> "Знаю выражение"
                    else -> "Знаю слово"
                })
            }
        }
        TextButton(onClick = onDetails, modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Подробнее") }
        extraAction?.invoke()
    }
    if (feedback != null) Text(feedback, style = MaterialTheme.typography.bodyMedium, color = colors.primary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
