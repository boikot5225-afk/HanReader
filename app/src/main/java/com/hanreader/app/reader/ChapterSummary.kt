package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.TokenKind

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
    /** It stood more often than hints are drawn (Appearance.GLOSS_REPEATS): read without a hint at the end. */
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
 * frequent first, those whose hint faded (seen several times, last without help) and those tapped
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
        ' ' in t.pinyin -> t.pinyin
        // «poder/сущ.»: the noun reading of a word; «Знаю» is about the word.
        t.pinyin.isNotEmpty() -> com.hanreader.app.lang.ContextRules.key(t.pinyin).substringBefore('/')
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
                val a = acc.getOrPut(key) {
                    val end = if (phrase) {
                        var j = ti
                        var k = ti + 1
                        while (k < tokens.size && (tokens[k].kind != TokenKind.HAN || tokens[k].pinyin == com.hanreader.app.lang.IN_PHRASE)) {
                            if (tokens[k].kind == TokenKind.HAN) j = k
                            k++
                        }
                        j
                    } else ti
                    Acc(key, b.text.substring(t.start, tokens[end].end), phrase, bi, ti)
                }
                a.count++
                a.places += Place(bi, ti, if (phrase) phraseEnd(tokens, ti) else t.end)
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
        // Tapped first, then those whose hint faded, then by how often they stood in the chapter.
        fun score(item: SummaryItem) = (if (item.key in tapped) 1000 else 0) + (if (item.faded) 100 else 0) + item.count
        val phrases = eligible.filter { it.phrase }.sortedByDescending(::score).take(PHRASES).toList()
        val words = eligible.filter { !it.phrase }.sortedByDescending(::score).take(WORDS + PHRASES - phrases.size)
        return (words + phrases).map { if (it.key in tapped) it.copy(tapped = true) else it }.toList()
    }

    /** Where a phrase that starts at token [start] ends: its last word (the others are IN_PHRASE). */
    private fun phraseEnd(tokens: List<RToken>, start: Int): Int {
        var end = tokens[start].end
        var k = start + 1
        while (k < tokens.size && (tokens[k].kind != TokenKind.HAN || tokens[k].pinyin == com.hanreader.app.lang.IN_PHRASE)) {
            if (tokens[k].kind == TokenKind.HAN) end = tokens[k].end
            k++
        }
        return end
    }
}

/** «Итог главы: 12 слов и 3 выражения →» at the end of a chapter. */
@Composable
internal fun ChapterSummaryPlaque(items: List<SummaryItem>, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    if (items.isEmpty()) return
    val words = items.count { !it.phrase }
    val phrases = items.size - words
    val what = listOfNotNull(
        if (words > 0) "$words ${plural(words, "слово", "слова", "слов")}" else null,
        if (phrases > 0) "$phrases ${plural(phrases, "выражение", "выражения", "выражений")}" else null
    ).joinToString(" и ")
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

/**
 * The review: each word first without its translation (remember it, then look), then the meaning
 * here and the sentence of the chapter, and «Знаю» / «Не знаю» / «В карточки». «Знаю» takes the hint
 * off the word in the whole book.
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
    onSave: (SummaryItem, MeaningGroup?, String, String) -> Unit,
    onDismiss: () -> Unit,
    meanings: ChapterMeanings? = null
) {
    val startPercent = remember { percent }
    val decided = remember { mutableStateMapOf<String, String>() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                Text(
                    "Сначала вспомни значение, потом открой. «Знаю» убирает подсказку над словом во всей книге.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(items, key = { it.key }) { item ->
                SummaryRow(chapter, item, engine, decided[item.key], meanings,
                    onKnown = { known -> onKnown(item.key, known); decided[item.key] = if (known) "Знаю" else "Не знаю" },
                    onSave = { group, translation, sentence -> onSave(item, group, translation, sentence); decided[item.key] = "В карточках" })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            item { Spacer(Modifier.height(28.dp)) }
        }
    }
}

@Composable
private fun SummaryRow(
    chapter: ChapterContent,
    item: SummaryItem,
    engine: LanguageModule,
    decision: String?,
    meanings: ChapterMeanings?,
    onKnown: (Boolean) -> Unit,
    onSave: (MeaningGroup?, String, String) -> Unit
) {
    var open by remember(item.key) { mutableStateOf(false) }
    val block = chapter.blocks[item.block] as ReaderBlock.Text
    val t = block.tokens[item.token]
    // The meanings it had in this chapter, the one for the card first; without them, the first place's.
    val groups = remember(item, meanings) { meanings?.groups(item.places.ifEmpty { listOf(Place(item.block, item.token, t.end)) }).orEmpty() }
    val top = groups.firstOrNull()?.takeIf { it.meaning.isNotBlank() }
    val pinyin = if (engine is ZhEngine) top?.reading?.takeIf { it.isNotBlank() } ?: t.pinyin.ifBlank { engine.reading(item.key).orEmpty() }
        else if (t.ruby != null) t.jaReading ?: engine.reading(item.key).orEmpty() else ""
    val dictionary = remember(item.key, t, engine) {
        (if (engine is ZhEngine) engine.cardTranslation(t.text, (t.glossReading ?: t.pinyin).takeIf { it.isNotEmpty() }, t.contextMeaning)
            else if (item.phrase) engine.glossShort(t.text, item.key) else engine.cardTranslation(t.text, t.pinyin.takeIf { it.isNotEmpty() })
            ?: engine.glossShort(t.text, t.pinyin.takeIf { it.isNotEmpty() })).orEmpty()
    }
    val translation = top?.meaning ?: dictionary
    val first = remember(item.key) { ChapterBuilder.sentence(block.text, t.start, t.start + item.shown.length) }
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
                if (item.faded) "без подсказки" else null,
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
            Text("✓ $decision", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onKnown(true) }) { Text("Знаю") }
                OutlinedButton(onClick = { onKnown(false) }) { Text("Не знаю") }
                TextButton(onClick = { onSave(top, translation, sentence) }) { Text("В карточки") }
            }
            Spacer(Modifier.width(0.dp))
        }
    }
}
