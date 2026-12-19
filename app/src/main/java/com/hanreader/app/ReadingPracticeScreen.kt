package com.hanreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanreader.app.reader.GeneratedTextSheet
import com.hanreader.app.reader.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ReadingPracticeScreen(cards: List<WordCard>, reader: ReaderViewModel, onClose: () -> Unit,
    onRead: (Long, Int, String?) -> Unit) {
    val context = LocalContext.current
    val db = remember(context) { LexiconDatabase.get(context) }
    val books by reader.library.collectAsState()
    val plan by produceState<ReadingPlan?>(null, cards) {
        if (cards.isNotEmpty()) value = withContext(Dispatchers.Default) { ReadingPractice.load(db, cards) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Слова в чтении", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClose) { Text("Закрыть") }
        }
        if (cards.isEmpty()) { Text("Добавь слова в словарь."); return@Column }
        val data = plan
        if (data == null) { CircularProgressIndicator(); return@Column }
        fun eligible(c: WordCard) = c.word.isNotBlank() && c.word.length <= 40 &&
            c.translation.isNotBlank() && c.translation.length <= 240
        var ids by rememberSaveable {
            mutableStateOf(data.cards.filter(::eligible).distinctBy { it.word }.take(5).map { it.id }.toLongArray())
        }
        val selected = data.cards.filter { it.id in ids && eligible(it) }
        var generating by rememberSaveable { mutableStateOf(false) }
        if (generating && selected.isNotEmpty()) GeneratedTextSheet(reader,
            onOpen = { id, chapter -> onRead(id, chapter, null) },
            onDismiss = { generating = false }, practice = data.story(selected))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                com.hanreader.app.reader.CompareContexts(cards.first().language, selected.map { it.word })
                Text("Узнавание без подсказок", style = MaterialTheme.typography.titleMedium)
                for (row in data.retention) Row(Modifier.fillMaxWidth()) {
                    Text("Через " + RussianText.days(row.days), Modifier.weight(1f))
                    Text(row.label)
                }
                Text("Последняя проверка каждой карточки после самостоятельного успеха. Интервалы 20–36 часов, 6–8 и 27–33 дня. Ответ с помощью не засчитывается.",
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                Text("Выбери до пяти слов для рассказа. Открой отрывки, чтобы перечитать их без ИИ.")
                Text("Встречи считаются по местам в тексте для всех значений слова. Они не меняют оценку.",
                    style = MaterialTheme.typography.bodySmall)
            }
            items(data.cards, key = { it.id }) { card ->
                val checked = card.id in ids
                Column {
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, enabled = eligible(card) && (checked || selected.size < 5 &&
                            selected.none { it.word == card.word }), onCheckedChange = { add ->
                            ids = if (add) ids + card.id else ids.filterNot { it == card.id }.toLongArray()
                        })
                        Column(Modifier.weight(1f)) {
                            Text(card.word, fontFamily = WordFont, style = MaterialTheme.typography.titleLarge)
                            Text(card.translation)
                        }
                    }
                    val counts = data.counts(card)
                    Text("Встречи · ${counts.sumOf { it.encounters }}    Без подсказки · ${counts.sumOf { it.unassisted }}",
                        style = MaterialTheme.typography.bodySmall)
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    TextButton({ expanded = !expanded }) { Text(if (expanded) "Скрыть" else "Открыть отрывки") }
                    if (expanded) {
                        val rows by remember(card) { ReadingExamplesRepository(db).observe(card) }.collectAsState(emptyList())
                        val sources = data.sources[card.id].orEmpty().distinctBy { it.sentence }
                        val original = (sources.map { it.sentence } + card.example).filter { it.isNotBlank() }.distinct()
                        val more = ReadingExamples.suggestions(card, rows, emptyList()).filterNot { it.sentence in original }
                        if (original.isEmpty() && more.isEmpty()) Text("Нет сохранённых отрывков")
                        for (sentence in original) {
                            Text(sentence, fontFamily = WordFont)
                            sources.firstOrNull { it.sentence == sentence }?.let { source ->
                                if (books.any { it.id == source.bookId }) TextButton({
                                    onRead(source.bookId, source.chapterIndex, sentence)
                                }) { Text("Читать в книге · " + source.bookTitle) }
                                else Text(source.bookTitle, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        for (example in more) {
                            Text(example.sentence, fontFamily = WordFont)
                            Text(example.source, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        Button({ generating = true }, Modifier.fillMaxWidth(), enabled = selected.isNotEmpty()) {
            Text("Рассказ с DeepSeek · ${selected.size}/5")
        }
    }
}
