package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.hanreader.app.Panel
import com.hanreader.app.WordCard
import com.hanreader.app.WordFont
import com.hanreader.app.ai.AiCheck
import com.hanreader.app.ai.AiPinyin
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.lang.Languages
import com.hanreader.app.zh.TokenKind

internal data class FocusPhrase(val text: String, val selected: IntRange, val reading: String?)

/** Keep the exact occurrence and the script as printed. Never guess the location in a clipped sentence. */
internal fun focusPhrase(
    block: ReaderBlock.Text, sentence: String, span: IntRange, language: LanguageInfo, ai: AiCheck? = null,
): FocusPhrase? {
    if (span.isEmpty() || span.first < 0 || span.last >= block.text.length || sentence.isBlank()) return null
    val start = block.text.lastIndexOf(sentence, startIndex = span.first)
    val end = start + sentence.length
    if (start < 0 || span.last >= end || end > block.shown.length) return null
    val reading = if (language.readingTitle == null) null else buildString {
        for (token in block.tokens) {
            if (token.start >= end) break
            if (token.start < start || token.end > end || token.kind == TokenKind.SPACE) continue
            val sound = when {
                token.kind != TokenKind.HAN -> token.display
                language == Languages.JAPANESE -> AiPinyin.apply(token, ai).jaReading.orEmpty()
                else -> AiPinyin.apply(token, ai).pinyin
            }
            if (isNotEmpty() && token.kind != TokenKind.PUNCT) append(' ')
            append(sound.ifBlank { token.display })
        }
    }.takeIf { it.isNotBlank() }
    return FocusPhrase(block.shown.substring(start, end), span.first - start..span.last - start, reading)
}

/** Compare a resolved sense only with an actual, distinct example from the same entry. */
internal fun contrastCard(
    cards: List<WordCard>, word: String, language: LanguageInfo, sentence: String, hint: DictionaryHint,
): WordCard? {
    if (cards.isEmpty() || word.isBlank() || hint.studyMeaning.isBlank()) return null
    fun normalize(text: String) = senseText(text).filter(Char::isLetterOrDigit)
    val meaning = normalize(hint.studyMeaning)
    val here = normalize(sentence)
    if (meaning.isEmpty() || here.isEmpty()) return null
    fun containsEntry(text: String): Boolean {
        var start = text.indexOf(word, ignoreCase = true)
        while (start >= 0) {
            if (language.readingTitle != null ||
                (text.getOrNull(start - 1)?.isLetterOrDigit() != true &&
                    text.getOrNull(start + word.length)?.isLetterOrDigit() != true)) return true
            start = text.indexOf(word, start + 1, ignoreCase = true)
        }
        return false
    }
    return cards.asSequence().filter {
        it.language == language.tag && it.word == word && it.example.isNotBlank() &&
            normalize(it.example) != here && normalize(it.translation).let { old ->
                old.isNotEmpty() && old !in meaning && meaning !in old
            } && containsEntry(it.example)
    }.maxByOrNull { it.createdAt }
}

/** An opt-in view in the dictionary. The page keeps its layout and its hint settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DictionaryFocus(
    focus: FocusPhrase, hint: DictionaryHint, other: WordCard?, compact: Boolean,
) {
    var open by remember(focus, hint) { mutableStateOf(false) }
    var compare by remember(focus, hint, other) { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        TextButton(onClick = { open = !open; compare = false }, contentPadding = PaddingValues(0.dp)) {
            Text(if (open) "Свернуть разбор фразы" else "Фраза в фокусе")
        }
        if (other != null) TextButton(onClick = { compare = !compare; open = true },
            contentPadding = PaddingValues(0.dp)) {
            Text(if (compare) "Скрыть пример" else "Сравнить две фразы")
        }
    }
    if (compact && !open) return
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val selected = focus.selected
            Text(buildAnnotatedString {
                append(focus.text)
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline),
                    selected.first, selected.last + 1)
            }, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
            if (open) {
                focus.reading?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                hint.text?.let {
                    val prefix = if (hint.source == DictionaryHint.Source.ALTERNATIVES) "Одно из значений · " else ""
                    Text(prefix + focus.text.substring(selected) + " — " + it)
                }
                if (compare && other != null) {
                    Text("Из карточки", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(other.example, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
                    Text(listOf(other.word, other.reading).filter(String::isNotBlank).joinToString(" · ") +
                        " — " + other.translation)
                }
            }
        }
    }
}
