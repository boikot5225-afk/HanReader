package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.ReadingExamples
import com.hanreader.app.StudyEncounter
import com.hanreader.app.WordFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext

/** One pair per headword. Even matching user glosses are clues, not a sense ID. */
internal data class ContextSnippet(val text: String, val source: String, val reading: String?, val meaning: String?)
internal data class ContextPair(val word: String, val left: ContextSnippet, val right: ContextSnippet)

internal fun contextPairs(language: String, targets: List<String>, rows: List<StudyEncounter>): List<ContextPair> {
    val recent = rows.filter { it.encounter.language == language }.groupBy { it.encounter.lemma }
    return targets.distinct().mapNotNull { word ->
        val places = recent[word].orEmpty().mapNotNull snippet@ { row ->
            val sentence = ReadingExamples.sentence(row) ?: return@snippet null
            if (sentence.trim() == row.encounter.original.trim()) return@snippet null
            val lookup = row.encounter.takeIf { it.lookupWord == word && it.lookups > 0 }
            ContextSnippet(sentence, listOf(row.title, row.chapterTitle).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                lookup?.lookupReading, lookup?.lookupMeaning)
        }.distinctBy { ReadingExamples.textKey(it.text) }
        if (places.size < 2) return@mapNotNull null
        val first = places.first()
        val other = places.drop(1).firstOrNull { it.source != first.source } ?: places.last()
        ContextPair(word, other, first)
    }.take(3)
}

@Composable
internal fun CompareContexts(language: String, targets: List<String>) {
    if (targets.isEmpty() || !historyEnabled()) return
    var open by remember(language) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Сравнить примеры из моих книг") }
    if (!open) return
    val app = LocalContext.current
    val keys = remember(targets) { targets.distinct().take(16) }
    var failed by remember { mutableStateOf(false) }
    val flow = remember(app, keys, language) {
        LexiconDatabase.get(app).wordHistoryDao().studyContexts(language, keys)
            .catch { if (it is CancellationException) throw it; failed = true; emit(emptyList()) }
    }
    val rows by flow.collectAsState(initial = null)
    val pairs by produceState<List<ContextPair>?>(null, keys, rows) {
        val snapshot = rows ?: return@produceState
        value = withContext(Dispatchers.Default) { contextPairs(language, keys, snapshot) }
    }
    var index by remember(pairs) { mutableIntStateOf(0) }
    val pair = pairs?.getOrNull(index)
    var choice by remember(pair) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(pair?.word ?: "Два контекста") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    failed -> Text("История сейчас недоступна.")
                    pairs == null -> CircularProgressIndicator()
                    pair == null -> Text("Для этих слов пока не нашлось двух разных фраз среди недавних встреч.")
                    else -> {
                        for (fragment in listOf(pair.left, pair.right)) {
                            Text(fragment.text, fontFamily = WordFont, style = MaterialTheme.typography.bodyLarge)
                            Text(fragment.source, style = MaterialTheme.typography.bodySmall)
                            if (choice != null) {
                                val hint = listOfNotNull(fragment.reading, fragment.meaning).filter { it.isNotBlank() }
                                Text(if (hint.isEmpty()) "Нет сохранённой подсказки" else hint.joinToString(" · "),
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (choice == null) {
                            Text("Совпадает ли смысл? Попробуй объяснить обе фразы.")
                            listOf("Один смысл", "Разные смыслы", "Пока не уверен").forEach { label ->
                                OutlinedButton(onClick = { choice = label }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                            }
                        } else {
                            Text("Твой выбор · $choice")
                            Text("Даже одинаковые подсказки могут относиться к разным значениям. Это сравнение без оценки и изменений в карточках.")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (index + 1 < (pairs?.size ?: 0)) TextButton(onClick = { index++ }) { Text("Дальше") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Закрыть") } }
    )
}
