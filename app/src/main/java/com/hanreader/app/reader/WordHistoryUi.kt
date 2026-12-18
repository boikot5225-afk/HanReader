package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.lang.LanguageModule
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.MutableStateFlow

/** Geometry is transient. Only source offsets are ever saved. Includes scroll and pager prefetch. */
internal class EncounterViewport {
    var viewport by mutableStateOf(Rect.Zero)
    val bounds = mutableStateMapOf<String, Pair<Int, Rect>>()
    val lines = mutableStateMapOf<String, List<ReaderLineRange>>()
    fun lineBounds(block: Int, char: Int): Rect? {
        for ((key, source) in bounds) {
            val (index, rect) = source
            if (index != block) continue
            val line = lines[key]?.firstOrNull { char >= it.start && char < it.end } ?: continue
            return Rect(rect.left, rect.top + line.top, rect.right, rect.top + line.bottom)
        }
        return null
    }

    // Keep the reader's and the article's original request areas. Their paid checks
    // must not start querying another paragraph because history excludes a clipped line.
    fun visible(article: Boolean = false): List<WikiVisibleSpan> = ranges(stable = false, article = article)
    fun stableVisible(): List<WikiVisibleSpan> = ranges(stable = true, article = false)

    private fun ranges(stable: Boolean, article: Boolean): List<WikiVisibleSpan> {
        val spans = bounds.mapNotNull { (key, source) ->
            val (block, rect) = source
            if (!rect.overlaps(viewport) || stable && !sufficientlyVisible(rect.left, rect.right, viewport.left, viewport.right))
                return@mapNotNull null
            // RubyParagraph emits ranges in line order. A late screen in a long block
            // should not rescan all prior lines on every scroll event.
            val ranges = lines[key].orEmpty()
            var lo = 0
            var hi = ranges.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (rect.top + ranges[mid].bottom <= viewport.top) lo = mid + 1 else hi = mid
            }
            var start = Int.MAX_VALUE
            var end = 0
            for (index in lo until ranges.size) {
                val line = ranges[index]
                if (rect.top + line.top >= viewport.bottom) break
                val shown = when {
                    stable -> sufficientlyVisible(rect.top + line.top, rect.top + line.bottom, viewport.top, viewport.bottom)
                    article -> true
                    else -> rect.top + (line.top + line.bottom) / 2 in viewport.top..viewport.bottom
                }
                if (shown) {
                    start = minOf(start, line.start)
                    end = maxOf(end, line.end)
                }
            }
            if (start >= end) null else WikiVisibleSpan(block, start, end)
        }
        if (stable) return encounterRanges(spans)
        return spans.groupBy { it.block }.map { (block, parts) ->
            WikiVisibleSpan(block, parts.minOf { it.start }, parts.maxOf { it.end })
        }.sortedBy { it.block }
    }
}

internal var wordHistoryRevision by mutableIntStateOf(0)
    private set

private val historyError = MutableStateFlow<String?>(null)

@Composable
internal fun historyEnabled(): Boolean {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("word-history", android.content.Context.MODE_PRIVATE) }
    var enabled by remember(prefs) { mutableStateOf(prefs.getBoolean("enabled", true)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> enabled = prefs.getBoolean("enabled", true) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

/** A null snapshot means translations are still being prepared. A ready snapshot can have hints off. */
internal data class HistoryHints(
    val glosses: Map<String, String>?,
    val kept: Map<Int, Set<Int>>? = null,
    val hidden: ((Int, RToken) -> Boolean)? = null,
    val hiddenExtra: ((Int, RToken) -> Boolean)? = null
) {
    fun isUnassisted(block: Int, index: Int, token: RToken): Boolean {
        val hints = glosses ?: return false
        // A missing translation, disabled channel or dependent part of a phrase is
        // not a recall opportunity. Only an available translation can be withheld.
        if (token.pinyin == com.hanreader.app.lang.IN_PHRASE) return false
        // A withheld card translation can live in the adaptive decision alone.
        if (glossOf(hints, token, block).isNullOrBlank()) return hiddenExtra?.invoke(block, token) == true
        if (hidden?.invoke(block, token) == true) return true
        val allowed = kept == null || kept[block]?.contains(index) == true
        return visibleGloss(hints, token, block, allowed) == null
    }
}

/** The translation decision can settle later than the text itself. */
private class HintDwell(var since: Long? = null)

@Composable
internal fun TrackWordEncounters(source: EncounterSource, chapter: ChapterContent?, engine: LanguageModule?,
    visible: List<WikiVisibleSpan>, active: Boolean, daoOverride: WordHistoryDao? = null, hints: HistoryHints? = null,
    adaptive: Boolean = false) {
    val context = LocalContext.current
    val enabled = historyEnabled()
    val session = remember(source, chapter, engine, adaptive, enabled, wordHistoryRevision) {
        if (enabled && chapter != null && engine != null) WordHistorySession(source, chapter, engine, adaptive) else null
    }
    val window = remember(session, active, daoOverride) { EncounterWindow() }
    val hintDwell = remember(window, hints) { HintDwell() }
    LaunchedEffect(window, hintDwell, visible) {
        if (!active || chapter == null || session == null) return@LaunchedEffect
        if (visible.isEmpty()) {
            window.update(emptyList(), 0L)
            return@LaunchedEffect
        }
        var now = withFrameMillis { it }
        window.update(visible, now)
        val readyAt = hints?.glosses?.let {
            if (hintDwell.since == null) hintDwell.since = now
            checkNotNull(hintDwell.since) + WORD_ENCOUNTER_DWELL_MS
        }
        try {
            while (true) {
                val mature = window.ready(now)
                val stableHints = readyAt != null && now >= readyAt
                if (mature.isNotEmpty()) withContext(Dispatchers.Default) {
                    session.record(mature, daoOverride ?: LexiconDatabase.get(context).wordHistoryDao()) { block, token ->
                        stableHints && hints?.isUnassisted(block, token, (chapter.blocks[block] as ReaderBlock.Text).tokens[token]) == true
                    }
                }
                val wait = listOfNotNull(window.nextDelay(now), readyAt?.minus(now)?.takeIf { it > 0 }).minOrNull() ?: break
                delay(wait)
                now = withFrameMillis { it }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { historyError.value = "Не удалось сохранить историю. Проверь свободное место." }
    }
}

/** Exactly the editable fields offered by the dictionary. A missing gloss stays blank. */
internal data class LookupCard(val word: String, val reading: String, val meaning: String)

@Composable
internal fun RecordWordLookup(source: EncounterSource, chapter: ChapterContent, engine: LanguageModule,
    span: WikiVisibleSpan, daoOverride: WordHistoryDao? = null, adaptive: Boolean = false, card: LookupCard? = null) {
    val context = LocalContext.current
    val enabled = historyEnabled()
    val latest by rememberUpdatedState(card?.takeIf { enabled && it.word.isNotBlank() && it.word.length <= 180 &&
        it.reading.length <= 1024 && it.meaning.length <= 4096 })
    // An opening is an action. Rebuilding a chapter, changing preferences or enabling
    // history inside an already open panel must not manufacture another lookup.
    val block = chapter.blocks.getOrNull(span.block) as? ReaderBlock.Text
    val opening = remember(span, block?.text) { historyLookupSpan(block, span, adaptive) }
    LaunchedEffect(source.key, chapter.index, engine.info.tag, opening, block?.text) {
        if (!enabled) return@LaunchedEffect
        try {
            withContext(Dispatchers.Default) {
                val dao = daoOverride ?: LexiconDatabase.get(context).wordHistoryDao()
                val batch = WordHistory.batch(source, chapter, listOf(span), engine, selection = true, adaptive = adaptive)
                val occurrence = batch.words.singleOrNull() ?: return@withContext
                val initial = latest
                val saved = occurrence.copy(lookupWord = initial?.word, lookupReading = initial?.reading,
                    lookupMeaning = initial?.meaning)
                dao.record(batch.copy(words = listOf(saved)), lookup = true)
                if (card != null) {
                    var previous = initial
                    snapshotFlow { latest }.collect { update ->
                        if (update != null && update != previous) {
                            dao.updateLookup(saved.id, 0, update.word, update.reading, update.meaning)
                            previous = update
                        }
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { historyError.value = "Не удалось сохранить историю. Проверь свободное место." }
    }
}

@Composable
internal fun WordHistoryPanel(language: String, lemma: String, daoOverride: WordHistoryDao? = null) {
    val context = LocalContext.current
    var open by remember(language, lemma) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var confirm by remember(language, lemma) { mutableStateOf(false) }
    val enabled = historyEnabled()
    val error by historyError.collectAsState()
    TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
        Text(if (open) "Скрыть историю слова" else "История слова")
    }
    if (open) {
        val dao = remember(context, daoOverride) { daoOverride ?: LexiconDatabase.get(context).wordHistoryDao() }
        val statsFlow = remember(dao, language, lemma) { dao.evidence(language, lemma).catch { historyError.value = "Не удалось прочитать историю слова." } }
        val rowsFlow = remember(dao, language, lemma) { dao.contexts(language, lemma).catch { historyError.value = "Не удалось прочитать историю слова." } }
        val stats by statsFlow.collectAsState(initial = null)
        val rows by rowsFlow.collectAsState(initial = emptyList())
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(lemma, style = MaterialTheme.typography.titleSmall)
            stats?.let {
                Text("Мест в тексте — ${it.encounters} · источников — ${it.sources}", style = MaterialTheme.typography.bodySmall)
                Text("Без перевода и словаря — ${it.unassisted} · разных дней — ${it.unassistedDays}",
                    style = MaterialTheme.typography.bodySmall)
                Text("Со словарём — ${it.lookupPlaces} · открытий — ${it.lookups}", style = MaterialTheme.typography.bodySmall)
            }
            Text("Одно место учитывается один раз. По этим наблюдениям приложение не ставит отметку «Знаю». История входит в резервную копию библиотеки.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Сохранять историю чтения", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(checked = enabled, onCheckedChange = { on ->
                    context.getSharedPreferences("word-history", android.content.Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
                })
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (stats?.encounters == 0) Text("Сохранённых встреч пока нет.", style = MaterialTheme.typography.bodySmall)
            if ((stats?.encounters ?: 0) > 0)
                TextButton(onClick = { confirm = true }) { Text("Удалить историю этого слова") }
            if (rows.isNotEmpty() && (stats?.encounters ?: 0) > rows.size)
                Text("Последние ${rows.size} встреч", style = MaterialTheme.typography.labelSmall)
            rows.forEach { row ->
                HorizontalDivider()
                Text(listOf(row.title, row.chapterTitle).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall)
                val date = remember(row.firstSeen) { java.text.DateFormat.getDateInstance().format(java.util.Date(row.firstSeen)) }
                val help = when {
                    row.lookups > 0 -> "Открытий словаря — ${row.lookups}"
                    row.firstWithoutHint != null -> "Без перевода и словаря"
                    else -> "Показ в тексте"
                }
                Text("Первая встреча $date · $help", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val sentence = remember(row) {
                    val start = (row.start - row.textStart).coerceIn(0, row.text.length)
                    val end = (row.end - row.textStart).coerceIn(start, row.text.length)
                    ChapterBuilder.sentence(row.text, start, end)
                }
                Text(sentence, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Удалить историю слова?") },
            text = { Text("Контексты и счётчики «$lemma» будут удалены. Карточки и отметки «Знаю» сохранятся.") },
            confirmButton = { TextButton(onClick = {
                confirm = false
                scope.launch { try { dao.clearWord(language, lemma); wordHistoryRevision++ }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { historyError.value = "Не удалось удалить историю слова." } }
            }) { Text("Удалить") } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } })
    }
}
