package com.hanreader.app.reader

import com.hanreader.app.lang.ContextRules
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A word or phrase of the chapter worth a second look at its end: [key] is what «Знаю» and the
 * cards are about (Spanish: the dictionary word or the phrase, «hablar», «dar cuenta de»; Chinese:
 * the word itself, a chengyu or proverb is a «phrase»), [shown]
 * how it first stood in the text, [block]/[token] where.
 */
data class SummaryItem(
    val key: String,
    val shown: String,
    val phrase: Boolean,
    /** Times it stood in the chapter. */
    val count: Int,
    /** More occurrences than GLOSS_REPEATS. This cannot establish whether the reader saw a hint. */
    val faded: Boolean,
    /** The reader tapped it in this chapter. */
    val tapped: Boolean,
    val block: Int,
    val token: Int,
    /** Every place it stood in the chapter, for its meanings there (see [ChapterMeanings]). */
    val places: List<Place> = emptyList()
)

/**
 * The end-of-chapter review. The reader mostly reads the hints over the words and seldom taps them,
 * so the words come from the hints: the words of the chapter that had one (not known yet), most
 * frequent first, repeated and tapped words
 * ahead; the phrases that had one are listed apart. Known words, names and words already in the
 * cards are left out.
 */
object ChapterSummary {
    const val WORDS = 12
    const val PHRASES = 4
    internal data class Candidate(val item: SummaryItem, val hinted: Boolean)

    /** The key of a word on the page: its phrase, its reading in context (limitarse) or its dictionary word. */
    fun keyOf(t: RToken, engine: LanguageModule): String? = when {
        engine is ZhEngine -> t.text
        t.pinyin == com.hanreader.app.lang.IN_PHRASE -> null
        // Only the lexical key can identify a phrase. A contextual gloss after # may contain spaces.
        t.pinyin.isNotEmpty() -> ContextRules.key(t.pinyin).let { if (' ' in it) it else it.substringBefore('/') }
        else -> engine.lemma(t.text)
    }

    fun items(
        chapter: ChapterContent,
        engine: LanguageModule,
        /** The hints of this chapter (null: hints are off, then every word not known counts). */
        glossFor: Map<String, String>?,
        repeats: Int,
        isKnown: (word: String, key: String) -> Boolean,
        skip: (word: String, key: String) -> Boolean,
        tapped: Set<String>
    ): List<SummaryItem> = items(collect(chapter, engine, glossFor, repeats, isKnown, skip), tapped)

    internal fun collect(
        chapter: ChapterContent,
        engine: LanguageModule,
        glossFor: Map<String, String>?,
        repeats: Int,
        isKnown: (word: String, key: String) -> Boolean,
        skip: (word: String, key: String) -> Boolean
    ): List<Candidate> {
        class Acc(val key: String, val shown: String, val phrase: Boolean, val block: Int, val token: Int) {
            var count = 0
            var hinted = 0
            val places = ArrayList<Place>()
        }
        val acc = LinkedHashMap<String, Acc>()
        chapter.blocks.forEachIndexed { bi, b ->
            val tokens = (b as? ReaderBlock.Text)?.tokens ?: return@forEachIndexed
            if (b.heading) return@forEachIndexed
            for ((ti, t) in tokens.withIndex()) {
                if (t.kind != TokenKind.HAN) continue
                val key = keyOf(t, engine) ?: continue
                if (engine is ZhEngine) {
                    // Chinese: set expressions (chengyu, proverbs) are listed apart from words.
                    val a = acc.getOrPut(key) {
                        Acc(key, b.text.substring(t.start, t.end), idiomKind(engine.lookup(key)?.gloss) != null, bi, ti)
                    }
                    a.count++
                    a.places += Place(bi, ti, t.end)
                    if (glossFor == null || glossOf(glossFor, t, bi) != null) a.hinted++
                    continue
                }
                val phrase = ' ' in key
                if (!phrase && (t.text.firstOrNull()?.isUpperCase() == true && ti > 0)) continue // a name inside a sentence
                val end = if (phrase) tokens[phraseLastIndex(tokens, ti)].end else t.end
                val a = acc.getOrPut(key) {
                    Acc(key, b.text.substring(t.start, end), phrase, bi, ti)
                }
                a.count++
                a.places += Place(bi, ti, end)
                if (glossFor == null || glossOf(glossFor, t, bi) != null) a.hinted++
            }
        }
        return acc.values.mapNotNull { a ->
            val word = (chapter.blocks[a.block] as ReaderBlock.Text).tokens[a.token].text
            if (isKnown(word, a.key) || skip(word, a.key)) null
            else Candidate(SummaryItem(a.key, a.shown, a.phrase, a.count, a.count > repeats, false,
                a.block, a.token, a.places), a.hinted > 0)
        }
    }

    internal fun items(candidates: List<Candidate>, tapped: Set<String>): List<SummaryItem> {
        val eligible = candidates.asSequence().filter { it.hinted || it.item.key in tapped }.map { it.item }
        // Tapped first, then those above the frequency threshold, then by count.
        val order = compareByDescending<SummaryItem> { it.key in tapped }
            .thenByDescending { it.faded }.thenByDescending { it.count }
        val phrases = eligible.filter { it.phrase }.sortedWith(order).take(PHRASES).toList()
        val words = eligible.filter { !it.phrase }.sortedWith(order).take(WORDS + PHRASES - phrases.size)
        return (words + phrases).map { if (it.key in tapped) it.copy(tapped = true) else it }.toList()
    }

}

/** «Итог главы: 12 слов и 3 выражения →» at the end of a chapter. */
@Composable
internal fun ChapterSummaryPlaque(items: List<SummaryItem>, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val words = items.count { !it.phrase }
    val phrases = items.size - words
    val what = listOfNotNull(
        if (words > 0) "$words ${plural(words, "слово", "слова", "слов")}" else null,
        if (phrases > 0) "$phrases ${plural(phrases, "выражение", "выражения", "выражений")}" else null
    ).joinToString(" и ").ifBlank { "пересказ" }
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 4.dp) {
        TextButton(onClick = onOpen) { Text("Итог главы: $what →", color = MaterialTheme.colorScheme.inverseOnSurface) }
    }
}

private fun plural(n: Int, one: String, few: String, many: String): String {
    val d = n % 10
    val dd = n % 100
    return when {
        d == 1 && dd != 11 -> one
        d in 2..4 && dd !in 12..14 -> few
        else -> many
    }
}

// Keep the original meaning and example across retries, even if a translation arrives meanwhile.
private data class SummarySave(
    val group: MeaningGroup?,
    val translation: String,
    val sentence: String,
    val failed: Boolean = false
)

/**
 * The review: each word first without its translation (remember it, then look), then the meaning
 * here and the sentence of the chapter, and «Знаю» / «Не знаю» / «В карточки». Manual marks apply
 * across books in this language.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChapterSummarySheet(
    chapter: ChapterContent,
    items: List<SummaryItem>,
    engine: LanguageModule,
    /** Share of the chapter's words known now. */
    percent: Int?,
    onKnown: (String, Boolean) -> Unit,
    /** The item, and the meaning it is saved with: translation, reading and sentence of this chapter. */
    onSave: (SummaryItem, MeaningGroup?, String, String, (Result<Boolean>) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    meanings: ChapterMeanings? = null,
    tappedAt: Map<String, Pair<Int, Int>> = emptyMap(),
    onHelp: (() -> Unit)? = null,
    onChangeBook: (() -> Unit)? = null
) {
    val startPercent = remember(chapter.index, items) { percent }
    val outcomes = rememberOutcomes(engine.info.tag)
    var transfer by remember(chapter.index, items) { mutableStateOf<ChapterTransfer?>(null) }
    var offered by remember(chapter.index, items) { mutableStateOf(false) }
    val decided = remember(chapter.index, items) { mutableStateMapOf<String, SummaryDecision>() }
    val saves = remember(chapter.index, items) { mutableStateMapOf<String, SummarySave>() }
    val listState = rememberLazyListState()
    var session by remember(chapter.index, items) { mutableStateOf<ChapterRecall?>(null) }
    // Resolve each entry once for the list and the practice, off the main thread. An updated
    // translation can refresh the list without changing a question already on screen.
    val words by key(chapter, items, meanings, tappedAt) {
        produceState<List<ReviewWord>?>(null) {
            value = withContext(Dispatchers.Default) { reviewWords(chapter, items, meanings, tappedAt) }
        }
    }
    // The lazy list measures to the expanded height. A half-open sheet can put an entire
    // action row below the visible screen even when the list reports it as in view.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val practice = transfer
        if (practice != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                TextButton(onClick = onDismiss) { Text("Читать дальше") }
                val trial = remember(practice) { Trial(SenseProgress(), fresh = true, now = System.currentTimeMillis()) }
                TransferSession(practice.item, trial, { transfer = null }, practice.prompt)
            }
            return@ModalBottomSheet
        }
        val current = session
        if (current != null) {
            ChapterRecallPanel(current, onChange = { session = it }, onBook = onDismiss)
            return@ModalBottomSheet
        }
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 24.dp), state = listState,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Итог главы", style = MaterialTheme.typography.titleLarge)
                Text(chapter.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (percent != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Знакомо $percent% слов главы" + if (startPercent != null && startPercent != percent) " (было $startPercent%)" else "",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary
                    )
                }
                val next = chapterTransfer(engine.info.tag, words.orEmpty(), decided, outcomes)
                if (next != null && !offered) {
                    OutlinedButton(onClick = { offered = true; transfer = next }) { Text("Вспомнить в другой фразе · " + next.prompt.shown) }
                }
                TextButton(onClick = onDismiss) { Text("Читать дальше") }
                if (onHelp != null && onChangeBook != null) ChapterResponse(onDismiss, onHelp, onChangeBook)
                ChapterPractice(chapter, engine.info.tag)
                CompareContexts(engine.info.tag, (tappedAt.keys + items.map { it.key }).toList())
                TransferEntry(engine.info.tag, focus = tappedAt.keys + items.flatMap { listOf(it.key, it.shown) })
                // Read the asynchronous results in this item. A header that captures the
                // initial empty queue can otherwise outlive the loading state of the rows.
                val start = ChapterRecall.start(words.orEmpty(), decided)
                if (start != null) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { session = start }) { Text("Вспомнить в контексте") }
                    Text("Без оценок и изменений в карточках.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (words == null) {
                    Text("Подбираем примеры…", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Отметки «Знаю» и «Не знаю» действуют во всех книгах на этом языке.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(words.orEmpty(), key = { it.item.key }) { word ->
                val item = word.item
                SummaryRow(chapter, item, engine, decided[item.key], word.groups, saves[item.key],
                    onKnown = { known ->
                        if (saves[item.key]?.failed == false) return@SummaryRow
                        saves.remove(item.key)
                        onKnown(item.key, known)
                        decided[item.key] = if (known) SummaryDecision.KNOWN else SummaryDecision.NEEDS_HELP
                    },
                    onSave = save@{ group, translation, sentence ->
                        val previous = saves[item.key]
                        if (previous?.failed == false || item.key in decided) return@save
                        val request = previous?.copy(failed = false) ?: SummarySave(group, translation, sentence)
                        saves[item.key] = request
                        onSave(item, request.group, request.translation, request.sentence) done@{ result ->
                            if (saves[item.key] !== request) return@done
                            val created = result.getOrNull()
                            if (created == null) {
                                saves[item.key] = request.copy(failed = true)
                            } else {
                                saves.remove(item.key)
                                decided[item.key] = if (created) SummaryDecision.SAVED else SummaryDecision.EXISTING
                            }
                        }
                    })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            item { Spacer(Modifier.height(28.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryRow(
    chapter: ChapterContent,
    item: SummaryItem,
    engine: LanguageModule,
    decision: SummaryDecision?,
    groups: List<MeaningGroup>,
    save: SummarySave?,
    onKnown: (Boolean) -> Unit,
    onSave: (MeaningGroup?, String, String) -> Unit
) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    val block = chapter.blocks[item.block] as ReaderBlock.Text
    val t = block.tokens[item.token]
    // The meanings it had in this chapter, the one for the card first; without them, the first place's.
    val top = groups.firstOrNull()?.takeIf { it.meaning.isNotBlank() }
    val pinyin = if (engine is ZhEngine) top?.reading?.takeIf { it.isNotBlank() } ?: t.pinyin.ifBlank { engine.reading(item.key).orEmpty() }
        else if (t.ruby != null) top?.reading?.takeIf { it.isNotBlank() } ?: t.jaReading ?: engine.reading(item.key).orEmpty() else ""
    val translation = top?.meaning ?: remember(item.key, t, engine) {
        (if (engine is ZhEngine) engine.cardTranslation(t.text, (t.glossReading ?: t.pinyin).takeIf { it.isNotEmpty() }, t.contextMeaning)
            else if (item.phrase) engine.glossShort(t.text, item.key) else engine.cardTranslation(t.text, t.jaReading ?: t.pinyin.takeIf { it.isNotEmpty() })
            ?: engine.glossShort(t.text, t.jaReading ?: t.pinyin.takeIf { it.isNotEmpty() })).orEmpty()
    }
    val first = remember(item, block.text, engine) {
        ChapterBuilder.sentence(block.text, t.start, t.start + item.shown.length, engine.info.sentenceEnd)
    }
    val sentence = top?.sentence ?: first
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.key, style = MaterialTheme.typography.titleMedium, fontFamily = WordFont, fontWeight = FontWeight.SemiBold)
                if (pinyin.isNotBlank()) {
                    Text(pinyin, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            val note = listOfNotNull(
                "${item.count}×",
                if (item.tapped) "смотрел" else null
            ).joinToString(" · ")
            Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!open) {
            TextButton(onClick = { open = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("Показать значение") }
        } else {
            if (groups.isNotEmpty()) MeaningLines(groups, pinyin)
            else if (translation.isNotEmpty()) Text(translation, style = MaterialTheme.typography.bodyLarge)
            Text(sentence, style = MaterialTheme.typography.bodyMedium, fontFamily = WordFont, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (decision != null) {
            Text("✓ ${decision.label}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            if (decision == SummaryDecision.SAVED || decision == SummaryDecision.EXISTING) {
                Text("Практика · Учить → Вторая встреча", style = MaterialTheme.typography.bodySmall)
            }
        } else if (save?.failed == false) {
            Text("Сохраняю…", style = MaterialTheme.typography.labelLarge)
        } else {
            if (save != null) {
                Text("Не удалось сохранить карточку. Можно повторить с тем же примером.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onKnown(true) }) { Text("Знаю") }
                OutlinedButton(onClick = { onKnown(false) }) { Text("Не знаю") }
                TextButton(onClick = { onSave(top, translation, sentence) }) {
                    Text(if (save == null) "В карточки" else "Повторить сохранение")
                }
            }
        }
    }
}
