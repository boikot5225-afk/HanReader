package com.hanreader.app.reader

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.Overline
import com.hanreader.app.Panel
import com.hanreader.app.ReaderSave
import com.hanreader.app.WordCard
import com.hanreader.app.contextSense
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.TextOptions
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DailyWords(
    val places: Int, val distinct: Int, val newWords: Int, val knownPlaces: Int, val suggested: List<RecentWord>
) {
    val coverage get() = if (places == 0) null else (100L * knownPlaces / places).toInt()
}

internal fun dailyWords(rows: List<RecentWord>, midnight: Long, saved: Set<String>,
    isKnown: (String) -> Boolean, isName: (String) -> Boolean): DailyWords {
    var places = 0
    var distinct = 0
    var newWords = 0
    var knownPlaces = 0
    val suggestions = mutableListOf<RecentWord>()
    for (row in rows) {
        if (isName(row.lemma)) continue
        val known = isKnown(row.lemma)
        if (row.todayPlaces > 0) {
            places += row.todayPlaces
            distinct++
            if (row.firstSeen >= midnight) newWords++
            if (known) knownPlaces += row.todayPlaces
        }
        if (!known && row.lemma !in saved && row.assistedPlaces >= 2 && row.lemma.length <= 60)
            suggestions.add(row)
    }
    return DailyWords(places, distinct, newWords, knownPlaces, suggestions
        .sortedWith(compareByDescending<RecentWord> { it.assistedPlaces }.thenByDescending { it.todayPlaces }.thenBy { it.lemma })
        .take(5))
}

@Composable
internal fun DailyVocabulary(vm: ReaderViewModel, today: Int, known: Set<String>, cards: List<WordCard>) {
    if (!historyEnabled()) {
        Text("История встреч выключена. Для обзора слов включи её в настройках чтения.",
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val engine = vm.engine.collectAsState().value ?: return
    if (known !is KnownWords) return
    val context = LocalContext.current
    val dao = remember(context) { LexiconDatabase.get(context).wordHistoryDao() }
    val names by vm.userNames.collectAsState()
    val meanings by vm.userMeanings.collectAsState()
    val zone = ZoneId.systemDefault()
    val date = LocalDate.of(today / 10000, today / 100 % 100, today % 100)
    fun start(offset: Long) = date.plusDays(offset).atStartOfDay(zone).toInstant().toEpochMilli()
    val since = start(-13)
    val midnight = start(0)
    val tomorrow = start(1)
    val language = engine.info.tag
    val rows by produceState<List<RecentWord>?>(null, dao, language, midnight, wordHistoryRevision) {
        value = null
        value = try {
            dao.recentWords(language, since, midnight, tomorrow)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }
    val snapshot = rows ?: return
    val summary by produceState<DailyWords?>(null, snapshot, engine, known, cards, names, midnight) {
        value = withContext(Dispatchers.Default) {
            val matcher = KnownMatcher(known, engine)
            dailyWords(snapshot, midnight, cards.mapTo(hashSetOf()) { it.word }, matcher::isKnown) {
                it in names || engine.isName(it)
            }
        }
    }
    val result = summary ?: return
    var selected by remember(language, midnight) { mutableStateOf<String?>(null) }
    if (result.places == 0 && result.suggested.isEmpty()) return
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            result.coverage?.let { percent ->
                Overline("Слова в книгах сегодня")
                Text("Знакомо $percent% · " + ReadingStats.Difficulty.of(percent).title,
                    style = MaterialTheme.typography.titleMedium)
                Text("Встречено ${result.places} · разных ${result.distinct} · впервые ${result.newWords}",
                    style = MaterialTheme.typography.bodyMedium)
                Text("Учитываются новые места в тексте без имён и повторного просмотра страниц. Знание по текущему словарю.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (result.suggested.isNotEmpty()) {
                Overline("Для изучения")
                Text("В скольких разных местах ты открывал словарь. Учитываются отрывки, впервые встреченные за 14 дней.",
                    style = MaterialTheme.typography.bodySmall)
                result.suggested.forEach { row ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${row.lemma} · ${row.assistedPlaces}", Modifier.weight(1f))
                        TextButton(onClick = { selected = row.lemma }) { Text("Разобрать") }
                    }
                }
            }
        }
    }
    selected?.takeIf { word -> result.suggested.any { it.lemma == word } }?.let { word ->
        key(word) {
            val draft by produceState<Result<ReaderSave>?>(null, engine, since, meanings) {
                value = try {
                    val row = checkNotNull(dao.recentExample(language, word, since, tomorrow))
                    Result.success(withContext(Dispatchers.Default) { draftCard(row, engine, meanings[word]) })
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            }
            val save = draft?.getOrNull()
            var busy by remember { mutableStateOf(false) }
            var meaning by remember(save) { mutableStateOf(save?.translation.orEmpty()) }
            AlertDialog(
                onDismissRequest = { if (!busy) selected = null },
                title = { Text(word) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (save == null) Text(if (draft == null) "Открываю пример…" else "Пример недоступен")
                        else {
                            if (save.reading.isNotBlank()) Text(save.reading)
                            Text(save.sentence)
                            Text(save.bookTitle, style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(value = meaning, onValueChange = { meaning = it }, enabled = !busy,
                                label = { Text("Значение в этом примере") })
                        }
                    }
                },
                confirmButton = {
                    if (save != null) TextButton(enabled = !busy && meaning.isNotBlank(), onClick = {
                        busy = true
                        vm.saveWord(save.copy(translation = meaning.trim())) { answer ->
                            busy = false
                            if (answer.isSuccess) selected = null
                            val note = when (answer.getOrNull()) {
                                true -> "Карточка добавлена"
                                false -> "Пример добавлен в карточку"
                                null -> "Не удалось сохранить карточку"
                            }
                            Toast.makeText(context.applicationContext, note, Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("Изучать") }
                },
                dismissButton = { TextButton(enabled = !busy, onClick = { selected = null }) { Text("Закрыть") } }
            )
        }
    }
}

internal fun draftCard(row: RecentExample, engine: LanguageModule, meaning: String?): ReaderSave {
    val encounter = row.encounter
    val word = encounter.lookupWord ?: encounter.lemma
    val start = encounter.start - row.textStart
    val end = encounter.end - row.textStart
    require(start >= 0 && end in (start + 1)..row.text.length)
    val sentence = ChapterBuilder.sentence(row.text, start, end, engine.info.sentenceEnd)
    fun draft(reading: String, gloss: String) = ReaderSave(word, reading, gloss,
        sentence, checkNotNull(row.bookId), row.title, row.chapter, row.chapterTitle)
    // Do not reinterpret a saved reading, a scoped correction or an accepted phrase with today's dictionary.
    if (encounter.lookupWord != null)
        return draft(encounter.lookupReading.orEmpty(), encounter.lookupMeaning.orEmpty())

    // Old backups have only offsets. Re-analyse the exact position, not the first matching spelling.
    val token = engine.chapter(listOf(row.text), TextOptions())(row.text).tokens.firstOrNull {
        it.start == start && it.end == end && adaptiveUnit(it, engine) == word
    }
    val reading = when {
        token?.jaReading != null && token.text == word -> token.jaReading
        engine is ZhEngine -> token?.pinyin?.takeIf { it.isNotBlank() }
        else -> null
    } ?: engine.reading(word).orEmpty()
    val contextual = token?.contextMeaning ?: ContextRules.chosen(token?.pinyin)
        ?: if (engine is ZhEngine) engine.contextSense(word, sentence) else null
    val gloss = meaning ?: contextual ?: token?.let { engine.glossShort(it) }
        ?: engine.cardTranslation(word, reading.takeIf { it.isNotEmpty() }).orEmpty()
    return draft(reading, gloss)
}
