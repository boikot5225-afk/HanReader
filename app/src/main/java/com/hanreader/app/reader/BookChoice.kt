package com.hanreader.app.reader

import com.hanreader.app.BookEntity
import com.hanreader.app.BookWord
import com.hanreader.app.epub.BookSource
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.TokenKind

/** A trial uses a separate, read-only source. Never opens a reader session or records encounters. */
internal fun readTrialText(source: BookSource, chapter: Int, block: Int, offset: Int): String {
    if (source.chapters.isEmpty()) return ""
    val first = chapter.coerceIn(source.chapters.indices)
    val sample = StringBuilder()
    // Look past a cover and short front matter, without decoding the entire spine.
    for (index in first..minOf(first + 5, source.chapters.lastIndex)) {
        val blocks = source.blocks(index)
        val start = if (index == first) block.coerceIn(0, blocks.size) else 0
        for (i in start until blocks.size) {
            val text = (blocks[i] as? EpubBlock.Text)?.text ?: continue
            var from = if (index == first && i == block) offset.coerceIn(0, text.length) else 0
            if (from in 1 until text.length && text[from].isLowSurrogate()) from--
            if (from >= text.length) continue
            val limit = minOf(text.length, from + 1200 - sample.length)
            val fragment = text.substring(from, limit).trim().trimEnd { it.isHighSurrogate() }
            if (fragment.isEmpty()) continue
            if (sample.isNotEmpty()) sample.append("\n\n")
            sample.append(fragment)
            if (limit < text.length) {
                val end = sample.indexOfLast { it in "。！？.!?\n" }
                if (end > 600) return sample.substring(0, end + 1).trimEnd()
                return sample.append('…').toString()
            }
            if (sample.length >= 800) break
        }
        if (sample.length >= 200) break
    }
    return sample.toString()
}

internal enum class ReadingGoal(val title: String) {
    SHORTLIST("Три варианта"), INTEREST("По интересу"), EASY("Полегче"), CHALLENGE("Посложнее"), REVIEW("Вернуться к словам"), AUTHOR("По автору")
}

internal enum class TrialRating(val title: String) {
    EASY("Легко"), FIT("В самый раз"), HARD("Трудно")
}

internal data class BookPreference(
    val interested: Boolean = false, val rating: TrialRating? = null, val profile: TrialProfile? = null
)

/** Last sample only. No passages, vocabulary, names, or progress saved in preferences. */
internal data class TrialProfile(
    val words: Int, val familiar: Int, val sentences: Int, val long: Int, val linked: Int,
    val windows: Int, val dense: Int
) {
    val percent: Int? get() = if (words > 0 && familiar >= 0) 100 * familiar / words else null
    // Hints for ordering, never a proficiency level. Ignore very short samples.
    val syntaxLoad get() = words >= 20 && sentences > 0 && maxOf(long, linked) * 3 >= sentences
    val lexicalLoad get() = familiar >= 0 && windows >= 2 && dense * 3 >= windows
    fun encode(): String = listOf(words, familiar, sentences, long, linked, windows, dense).joinToString(",")
    companion object {
        fun decode(raw: String?): TrialProfile? {
            val n = raw?.split(',')?.map { it.toIntOrNull() ?: return null } ?: return null
            if (n.size != 7 || n[0] !in 1..1500 || n[1] !in -1..n[0] || n[2] !in 1..n[0] ||
                n[3] !in 0..n[2] || n[4] !in 0..n[2] || n[5] !in 0..n[0] / 10 || n[6] !in 0..n[5]) return null
            return TrialProfile(n[0], n[1], n[2], n[3], n[4], n[5], n[6])
        }
    }
}

private val clauseLinks = setOf(
    "although", "unless", "because", "whenever", "whereas", "while", "if", "until", "though",
    "aunque", "porque", "mientras", "cuando", "si", "quien", "cuyo", "cual", "donde",
    "虽然", "然而", "如果", "因为", "即使", "尽管", "除非", "所以", "但是",
    "けれど", "けれども", "ので", "ながら", "なら", "のに"
)

/** Long sentences and clause cues are a transparent heuristic, not a syntax parser. */
internal fun trialProfile(blocks: List<ReaderBlock.Text>, known: Set<String>, names: Set<String>,
    engine: LanguageModule): TrialProfile? {
    val matcher = KnownMatcher(known, engine)
    val endings = engine.info.sentenceEnd
    var words = 0
    var familiar = 0
    var sentences = 0
    var long = 0
    var linked = 0
    var windows = 0
    var dense = 0
    for (block in blocks) {
        val excluded = VocabularyStats.nameTokens(block, names, engine)
        var length = 0
        var commas = 0
        var connector = false
        var window = 0
        var unmarked = 0
        fun endSentence() {
            if (length > 0) {
                sentences++
                if (length >= 24) long++
                if (commas >= 2 || connector) linked++
            }
            length = 0
            commas = 0
            connector = false
        }
        for ((i, token) in block.tokens.withIndex()) {
            if (token.kind != TokenKind.HAN) {
                if (token.text.any { it in endings }) endSentence()
                else if (token.text.any { it in ",，" }) commas++
                continue
            }
            if (i in excluded || token.text in names || engine.isName(token.text)) continue
            if (token.text.lowercase() in clauseLinks) connector = true
            words++
            length++
            if (matcher.isKnown(token.text)) familiar++ else unmarked++
            if (++window == 10) {
                windows++
                if (unmarked >= 3 && known.isNotEmpty()) dense++
                window = 0
                unmarked = 0
            }
        }
        endSentence()
    }
    return if (words == 0) null else TrialProfile(words, if (known.isEmpty()) -1 else familiar,
        sentences, long, linked, windows, dense)
}

internal data class ReadingFit(
    val percent: Int? = null,
    val distinctReturns: Int = 0,
    val examples: List<String> = emptyList()
)

/** Count each returning lemma once. Words with no evidence of knowledge stay unclassified. */
internal fun readingFit(
    words: List<BookWord>, hasVocabulary: Boolean, known: (String) -> Boolean,
    excluded: (String) -> Boolean, targets: Set<String>
): ReadingFit {
    var total = 0L
    var familiar = 0L
    var returns = 0
    val examples = mutableListOf<String>()
    // BookWord rows are unique per (book, word).
    for (row in words) {
        if (row.ignored || row.count <= 0 || excluded(row.word)) continue
        total += row.count
        if (known(row.word)) familiar += row.count
        else if (row.word in targets) {
            returns++
            if (examples.size < 3) examples.add(row.word)
        }
    }
    val percent = if (hasVocabulary && total > 0) (100L * familiar / total).toInt() else null
    return ReadingFit(percent, returns, examples)
}

internal data class BookPick(
    val book: BookEntity, val preference: BookPreference, val fit: ReadingFit, val familiarAuthor: Boolean
) {
    // A personal rating takes precedence over an approximate lexical profile.
    val ease: Int? get() = when (preference.rating) {
        TrialRating.EASY -> 4
        TrialRating.FIT -> 3
        TrialRating.HARD -> -1
        null -> {
            val profile = preference.profile
            val percent = fit.percent ?: profile?.percent
            val base = percent?.let { 3 - ReadingStats.Difficulty.of(it).ordinal }
                ?: if (profile != null && profile.words >= 20) 2 else null
            base?.let {
                (it - (if (profile?.syntaxLoad == true) 1 else 0) -
                    (if (profile?.lexicalLoad == true) 1 else 0)).coerceAtLeast(0)
            }
        }
    }
}

internal fun bookPicks(
    books: List<BookEntity>, prefs: Map<Long, BookPreference>, fits: Map<Long, ReadingFit>,
    goal: ReadingGoal, author: String = ""
): List<BookPick> {
    fun authorKey(book: BookEntity) = book.author.trim().lowercase()
    val authors = books.filter { it.author.isNotBlank() && (it.lastOpenedAt > 0 || prefs[it.id]?.interested == true) }
        .groupBy(::authorKey)
    val picks = books.map { book ->
        val familiar = authors[authorKey(book)]?.any { it.id != book.id } == true
        BookPick(book, prefs[book.id] ?: BookPreference(), fits[book.id] ?: ReadingFit(), familiar)
    }
    val standard = compareByDescending<BookPick> { it.preference.interested }
        .thenByDescending { it.preference.rating == TrialRating.FIT }
        .thenByDescending { it.familiarAuthor }
        .thenByDescending { it.fit.distinctReturns > 0 }
        .thenByDescending { it.ease }
    return when (goal) {
        ReadingGoal.SHORTLIST -> {
            val ordered = picks.sortedWith(standard)
            val first = ordered.firstOrNull { it.preference.interested || it.familiarAuthor }
            val easy = ordered.filter { it != first && it.ease != null }.maxByOrNull { it.ease!! }
            val new = ordered.firstOrNull { it != first && it != easy && it.book.lastOpenedAt == 0L && !it.familiarAuthor }
            (listOfNotNull(first, easy, new) + ordered).distinctBy { it.book.id }.take(3)
        }
        ReadingGoal.INTEREST -> picks.sortedWith(standard)
        ReadingGoal.EASY -> picks.sortedWith(compareByDescending<BookPick> { it.ease }
            .thenByDescending { it.fit.percent }.then(standard))
        ReadingGoal.CHALLENGE -> picks.sortedWith(compareBy<BookPick> { it.ease ?: Int.MAX_VALUE }
            .thenBy { it.fit.percent ?: Int.MAX_VALUE }.then(standard))
        ReadingGoal.REVIEW -> picks.filter { it.fit.distinctReturns > 0 }
            .sortedWith(compareByDescending<BookPick> { it.fit.distinctReturns }.then(standard))
        ReadingGoal.AUTHOR -> picks.filter { author.isBlank() || it.book.author.contains(author.trim(), ignoreCase = true) }
            .sortedWith(compareByDescending<BookPick> { it.familiarAuthor }.then(standard))
    }
}
