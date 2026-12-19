package com.hanreader.app.reader

import com.hanreader.app.BookWord
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.lang.LanguageModule
import kotlin.math.ln
import com.hanreader.app.lang.AlphabeticModule
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.IN_PHRASE

/** The reader's level on the HSK 3.0 scale (1..7, 7 = 7–9), and whether it was worked out automatically. */
data class ReaderLevel(val hsk3: Int, val auto: Boolean, val label: String? = null) {
    val title: String get() = label ?: "HSK ${HskSystem.HSK3.levelTitle(hsk3)}"
}

/** Why a word is recommended: shown in the word sheet. */
data class Recommendation(val word: String, val bookCount: Int, val chapterCount: Int, val level: Int, val score: Double)

object Recommendations {
    /**
     * The chosen HSK level if there is one (HSK 2.0 mapped onto 3.0 by vocabulary size), otherwise
     * the highest HSK 3.0 level whose words the reader knows for at least [AUTO_SHARE], minimum 1.
     */
    fun level(mark: LevelMark, known: KnownMatcher, hsk: HskLevels): ReaderLevel {
        if (mark.level > 0) {
            val l = if (mark.system == HskSystem.HSK3) mark.level else HskLevels.equivalent(HskSystem.HSK2, mark.level)
            return ReaderLevel(l, auto = false)
        }
        var level = 1
        for (l in HskSystem.HSK3.levels) {
            val words = hsk.wordsUpTo(HskSystem.HSK3, l).filter { hsk.hsk3(it) == l }
            if (words.isEmpty()) continue
            val share = words.count { known.isKnown(it) }.toDouble() / words.size
            if (share >= AUTO_SHARE) level = l else break
        }
        return ReaderLevel(level, auto = true)
    }

    /**
     * Another language's levels ([levels], e.g. A1–C2 by frequency): the chosen one, or the highest
     * level whose words the reader knows for at least [AUTO_SHARE], minimum 1.
     */
    fun level(chosen: Int, known: KnownMatcher, levels: com.hanreader.app.lang.WordLevels): ReaderLevel {
        if (chosen > 0) return ReaderLevel(chosen, auto = false, label = levels.label(chosen))
        var level = 1
        var below = emptySet<String>()
        for (l in levels.all) {
            val upTo = levels.knownAt(l)
            val words = upTo - below
            below = upTo
            if (words.isEmpty()) continue
            val share = words.count { known.isKnown(it) }.toDouble() / words.size
            if (share >= AUTO_SHARE) level = l else break
        }
        return ReaderLevel(level, auto = true, label = levels.label(level))
    }

    /**
     * Up to [limit] words of the chapter worth learning now: unknown, not in the cards, not a name,
     * with a dictionary meaning; ranked by how often they occur in the book and the chapter, and by
     * how close their level is to one above the reader's ("i+1").
     */
    fun forChapter(
        chapter: ChapterContent,
        known: KnownMatcher,
        saved: Set<String>,
        names: Set<String>,
        bookWords: Map<String, BookWord>,
        engine: LanguageModule,
        level: ReaderLevel,
        limit: Int
    ): List<Recommendation> {
        // Page marks use surface words and cannot represent a discontiguous phrase. Keep
        // expressions for the preparation list, where their actual spans are available.
        return rank(chapter, known, saved, names, bookWords, engine, level, emptySet(), emptyMap(),
            includePhrases = false).take(limit.coerceAtLeast(0)).map { it.recommendation }
    }

    private data class Ranked(
        val recommendation: Recommendation, val places: List<Place>, val phrase: Boolean,
        val marked: Boolean, val lookups: Int
    )

    private fun rank(
        chapter: ChapterContent, known: KnownMatcher, saved: Set<String>, names: Set<String>,
        bookWords: Map<String, BookWord>, engine: LanguageModule, level: ReaderLevel,
        markedUnknown: Set<String>, assisted: Map<String, Int>, includePhrases: Boolean
    ): List<Ranked> {
        val counts = hashMapOf<String, Int>()
        val places = hashMapOf<String, MutableList<Place>>()
        val phrases = hashSetOf<String>()
        val marked = hashSetOf<String>()
        for ((bi, b) in chapter.blocks.withIndex()) {
            if (b !is ReaderBlock.Text || b.heading) continue
            val inNames = VocabularyStats.nameTokens(b, names, engine)
            for ((i, t) in b.tokens.withIndex()) {
                if (t.kind != TokenKind.HAN || i in inNames || t.text in names || t.pinyin == IN_PHRASE) continue
                val isGroup = engine is AlphabeticModule &&
                    (t.phraseLemma != null || ' ' in ContextRules.key(t.pinyin))
                val last = if (isGroup) phraseLastIndex(b.tokens, i) else i
                val phrase = last > i
                if (phrase && (!includePhrases || (i..last).any { it in inNames || b.tokens[it].text in names })) continue
                val word = if (includePhrases) adaptiveUnit(t, engine) else engine.lemma(t.text)
                if (word.isBlank() || word in names || word in saved || bookWords[word]?.ignored == true) continue
                if (known.isKnown(word) || (!phrase && (known.isKnown(t.text) || t.text in saved))) continue
                if (phrase) phrases += word
                if (word in markedUnknown || !phrase && t.text in markedUnknown) marked += word
                counts[word] = (counts[word] ?: 0) + 1
                // The in-reader marks only need counts. Avoid retaining every position on that path.
                if (includePhrases) places.getOrPut(word) { arrayListOf() } += Place(bi, i, b.tokens[last].end)
            }
        }
        return counts.mapNotNull { (word, count) ->
            if (engine.isName(word) || (word !in phrases && !engine.studyable(word))) return@mapNotNull null
            // Chinese lexicalized idioms are often one token. Only use an explicit dictionary
            // marker, never the number of characters alone.
            val idiom = includePhrases && engine is ZhEngine && word.length >= 2 &&
                engine.dictionary.lookup(word)?.gloss?.contains("(idiom)", ignoreCase = true) == true
            val phrase = word in phrases || idiom
            val inBook = maxOf(bookWords[word]?.count ?: 0, count)
            val wl = if (word in phrases) 0 else wordLevel(word, engine)
            val lookups = assisted[word]?.takeIf { it >= 2 } ?: 0
            val priority = priorityScore(inBook, count, wl, level.hsk3, word in marked, lookups, phrase)
            Ranked(Recommendation(word, inBook, count, wl, priority), places[word].orEmpty(), phrase, word in marked, lookups)
        }.sortedWith(compareByDescending<Ranked> { it.recommendation.score }.thenBy { it.recommendation.word })
    }

    /** Difficulty signals can boost rare items. Absence of a tap is never evidence of knowledge. */
    internal fun priorityScore(inBook: Int, inChapter: Int, wordLevel: Int, readerLevel: Int,
        marked: Boolean, lookupPlaces: Int, phrase: Boolean): Double {
        val base = score(inBook, inChapter, wordLevel, readerLevel)
        return base + (if (marked) 5.0 else 0.0) +
            (if (lookupPlaces >= 2) 3.0 + ln(lookupPlaces.coerceAtMost(12).toDouble()) else 0.0) +
            (if (phrase) 1.0 else 0.0)
    }

    internal fun prepare(
        chapter: ChapterContent, known: Set<String>, saved: Set<String>, names: Set<String>,
        bookWords: Map<String, BookWord>, engine: LanguageModule, mark: LevelMark,
        assisted: Map<String, Int>, meanings: ChapterMeanings
    ): List<StudySuggestion> {
        val matcher = KnownMatcher(known, engine)
        val level = if (engine is ZhEngine) level(mark, matcher, engine.hsk)
            else engine.levels?.let { level(mark.level, matcher, it) } ?: ReaderLevel(1, true)
        val ranked = rank(chapter, matcher, saved, names, bookWords, engine, level,
            (known as? KnownWords)?.unknown.orEmpty(), assisted, includePhrases = true)
        // Bound dictionary/context work, keeping even rare phrases and difficult words accessible.
        val selected = (ranked.take(30) + ranked.filter { it.phrase }.take(30) +
            ranked.filter { it.marked || it.lookups >= 2 }.take(30) +
            ranked.sortedByDescending { it.recommendation.chapterCount }.take(30))
            .mapTo(hashSetOf()) { it.recommendation.word }
        return ranked.mapNotNull { row ->
            val rec = row.recommendation
            val word = rec.word
            if (word !in selected) return@mapNotNull null
            val groups = meanings.groups(row.places).filter { it.meaning.isNotBlank() }
            val top = groups.firstOrNull() ?: return@mapNotNull null
            val candidate = StudyCandidate(word, rec.chapterCount, top.reading.ifBlank { engine.reading(word).orEmpty() },
                top.meaning, chapter.index, groups)
            val reasons = listOfNotNull(
                if (row.marked) "Есть отметка «Не знаю»" else null,
                if (row.lookups >= 2) "Словарь открывали в разных местах — ${row.lookups}" else null,
                if (row.phrase) "Целое выражение" else null,
                if (rec.chapterCount > 1) "Повторяется в разделе" else null,
                if (bookWords[word] != null && rec.bookCount > rec.chapterCount) "Во всей книге — ${rec.bookCount}" else null,
                if (rec.level > 0 && rec.level == level.hsk3 + 1) "На уровень выше" else null
            )
            StudySuggestion(candidate, reasons.joinToString(" · ").ifEmpty { "Пример из раздела" },
                row.phrase, row.marked || row.lookups >= 2)
        }
    }

    /** The level of a word (Chinese: HSK 3.0, words outside the lists guessed from frequency); 0 without levels. */
    fun wordLevel(word: String, engine: LanguageModule): Int = engine.levels?.estimate(word) ?: 0

    /** i+1: a word one level up scores highest; gaps below the level still help; far above fades out. */
    fun closeness(wordLevel: Int, readerLevel: Int): Double = when (wordLevel - readerLevel) {
        in Int.MIN_VALUE..0 -> 0.9
        1 -> 1.0
        2 -> 0.6
        3 -> 0.25
        else -> 0.08
    }

    fun score(inBook: Int, inChapter: Int, wordLevel: Int, readerLevel: Int): Double {
        if (inChapter <= 0) return 0.0
        return ln(1.0 + inBook) * (1.0 + 0.35 * ln(1.0 + inChapter)) * closeness(wordLevel, readerLevel)
    }

    private const val AUTO_SHARE = 0.8
}


internal data class StudySuggestion(
    val candidate: StudyCandidate, val reason: String, val expression: Boolean, val difficult: Boolean
)

internal enum class SuggestionFocus(val title: String) {
    PERSONAL("Для тебя"), DIFFICULT("Трудные"), EXPRESSIONS("Выражения"), FREQUENT("Частые");

    fun select(rows: List<StudySuggestion>): List<StudySuggestion> = when (this) {
        PERSONAL -> rows
        DIFFICULT -> rows.filter { it.difficult }
        EXPRESSIONS -> rows.filter { it.expression }
        FREQUENT -> rows.sortedByDescending { it.candidate.count }
    }
}
