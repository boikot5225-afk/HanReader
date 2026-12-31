package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hanreader.app.Panel
import com.hanreader.app.WordFont
import com.hanreader.app.ja.JaEngine
import com.hanreader.app.ja.JaParticles
import com.hanreader.app.ja.JaTe
import com.hanreader.app.lang.LanguageModule
import kotlinx.coroutines.flow.Flow

/** Why a construction means what it means. [key]: its word in the reading history. */
internal data class GrammarHelp(val key: String, val scheme: String, val why: String, val example: String, val exampleRu: String)

/** From this meeting on the explanation opens by itself: the reader has seen the meaning enough to notice the pattern. */
internal const val GRAMMAR_OPENS_AT = 3

/** The constructions the word at [index] belongs to: ほうがいい itself, a marker of 虽然 … 但是. */
internal fun grammarHelp(engine: LanguageModule, block: ReaderBlock.Text, index: Int): List<GrammarHelp> {
    val token = block.tokens.getOrNull(index) ?: return emptyList()
    return when (engine) {
        is JaEngine -> listOfNotNull(engine.construction(token)?.let { GrammarHelp(it.lemma, it.scheme, it.why, it.example, it.exampleRu) })
        is ZhEngine -> {
            val r = Highlights.sentence(block, index, index)
            com.hanreader.app.zh.Grammar.at(block.tokens.subList(r.first, r.last + 1).map { it.text }, index - r.first)
                .map { GrammarHelp(token.text, it.point.title, it.point.explanation, it.point.example, it.point.exampleRu) }
        }
        else -> emptyList()
    }
}

/** What a Japanese particle does here, or what the endings of the word mean. Null when there is nothing to say. */
internal fun grammarNote(engine: LanguageModule, block: ReaderBlock.Text, index: Int, form: String?): String? =
    (engine as? JaEngine)?.let { ja ->
        if (ja.construction(block.tokens[index]) != null) null
        else JaParticles.note(ja, block.tokens, index) ?: run {
            // -て is told by its place in the sentence, the other endings as they are.
            val te = JaTe.note(ja, block.tokens, index)
            val rest = form.orEmpty().split(" · ").filter { it.isNotBlank() && (te == null || !it.endsWith("(-て)") && !it.endsWith("(-で)")) }
            listOfNotNull(te, rest.takeIf { it.isNotEmpty() }?.joinToString(" · ", "Форма: ")).joinToString("\n").ifEmpty { null }
        }
    }

/** Sentences with the construction the reader has already met, newest first, without the [current] one. */
internal fun metSentences(history: List<WordHistoryContext>, current: String, sentenceEnd: String): List<String> =
    history.mapNotNull { c ->
        val from = c.start - c.textStart
        val to = c.end - c.textStart
        if (from < 0 || to > c.text.length || from >= to) null
        else ChapterBuilder.sentence(c.text, from, to, sentenceEnd).takeIf { it.isNotBlank() && it != current && it !in current }
    }.distinct().take(2)

/**
 * First the meaning alone, then, from the third meeting, why it is so. The reader may open it at any time.
 * [history]: the places where the construction was met; null when the history is off: then nothing is held back.
 */
@Composable
internal fun GrammarHelpPanel(help: GrammarHelp, history: ((String) -> Flow<List<WordHistoryContext>>)?, sentence: String,
                              sentenceEnd: String, full: Boolean, modifier: Modifier = Modifier) {
    val met by remember(help.key, history) { history?.invoke(help.key) ?: kotlinx.coroutines.flow.flowOf(emptyList()) }
        .collectAsState(initial = emptyList())
    var chosen by remember(help) { mutableStateOf<Boolean?>(null) }
    val open = full || (chosen ?: (history == null || met.size >= GRAMMAR_OPENS_AT))
    val colors = MaterialTheme.colorScheme
    Panel(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Грамматика · ${help.scheme}", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            if (open) {
                Text(help.why, style = MaterialTheme.typography.bodyMedium)
                Text(help.example, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
                Text(help.exampleRu, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                val seen = remember(met, sentence) { metSentences(met, sentence, sentenceEnd) }
                if (seen.isNotEmpty()) {
                    Text("Уже встречалось", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    for (s in seen) Text(s, fontFamily = WordFont, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (!full) TextButton(onClick = { chosen = !open }, contentPadding = PaddingValues(0.dp)) {
                Text(if (open) "Свернуть" else "Почему так")
            }
        }
    }
}
