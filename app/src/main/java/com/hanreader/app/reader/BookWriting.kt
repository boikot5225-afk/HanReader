package com.hanreader.app.reader

import com.hanreader.app.BookEntity
import com.hanreader.app.CardExample
import com.hanreader.app.WordCard
import com.hanreader.app.ai.AiCheck
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.writing.HanziGoal
import com.hanreader.app.writing.HanziProfile
import com.hanreader.app.writing.HanziSkill
import com.hanreader.app.writing.studySigns
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.ZhReadings

/** Temporary negative ids keep examples grouped without creating cards or touching their due dates. */
internal data class BookWritingSet(val cards: List<WordCard>, val examples: List<CardExample>)
internal data class BookWritingChoices(val page: BookWritingSet, val recent: BookWritingSet?)

private data class WritingPlace(val word: String, val reading: String, val meaning: String, val sentence: String,
    val page: Boolean, val lookup: Boolean)

/** Freeze the passage at the tap. A following page, a preloaded chapter or the full book
 * vocabulary must never supply answers to this exercise. */
internal class BookWritingRequest(
    val book: BookEntity,
    private val chapter: ChapterContent,
    spans: List<WikiVisibleSpan>,
    private val engine: ZhEngine,
    private val userMeanings: Map<String, String>,
    private val aiRows: List<AiCheck>,
    private val names: Set<String>,
    private val known: Set<String>,
    private val saved: Set<String>,
    val historyEnabled: Boolean,
) {
    private val visible = encounterRanges(spans).filter {
        val block = chapter.blocks.getOrNull(it.block) as? ReaderBlock.Text
        block != null && it.end <= block.text.length
    }
    private val last = visible.lastOrNull()
    private val limitBlock = last?.block ?: if (book.chapterIndex == chapter.index) book.blockIndex else 0
    private val limitChar = last?.end ?: if (book.chapterIndex == chapter.index) book.charOffset else 0

    // The menu has just displayed the book and chapter titles as well as the passage.
    // The trainer will intersect this set with its actual targets.
    val visibleSigns = buildSet {
        addAll(book.title.studySigns())
        addAll(chapter.title.studySigns())
        for (span in visible) {
            val text = (chapter.blocks[span.block] as ReaderBlock.Text).text
            addAll(text.substring(span.start, span.end).studySigns())
        }
    }

    suspend fun history(dao: WordHistoryDao): EncounterBatch? = if (historyEnabled)
        dao.writingFromBook(book.id, engine.info.tag, chapter.index, limitBlock, limitChar) else null

    fun choices(
        history: EncounterBatch?,
        profiles: Map<String, HanziProfile>,
        now: Long,
        hasModel: (String) -> Boolean,
    ): BookWritingChoices {
        val meanings = ChapterMeanings(book.id, chapter, engine, userMeanings, aiRows)
        val page = visible.flatMap { span ->
            val block = chapter.blocks[span.block] as ReaderBlock.Text
            if (block.heading) return@flatMap emptyList()
            // Skip a clipped first word without scanning everything before a late page.
            val start = block.tokens.binarySearchBy(span.start) { it.start }.let { if (it < 0) -it - 1 else it }
            var end = start
            while (end < block.tokens.size && block.tokens[end].end <= span.end) end++
            val tokens = block.tokens.subList(start, end)
            places(block.text.substring(span.start, span.end), tokens, span.start, page = true) { t ->
                val at = meanings.at(span.block, t)
                val gloss = if (at.source == MeaningSource.PROPOSED) engine.cardTranslation(t.text, t.pinyin) else at.meaning
                Triple(t.pinyin, gloss.orEmpty(), false)
            }
        }
        val past = if (historyEnabled && history != null) previous(history) else emptyList()

        fun select(input: List<WritingPlace>): BookWritingSet {
            val ranked = input.groupBy { Triple(it.word, it.reading.replace(" ", ""), it.meaning) }.values.mapNotNull { group ->
                val first = group.first()
                val signs = first.word.studySigns()
                val required = signs.filter { profiles[it]?.goal != HanziGoal.Recognize }
                if (required.isEmpty() || !required.all(hasModel)) return@mapNotNull null
                val contexts = group.distinctBy { it.sentence.filter(Char::isLetterOrDigit) }
                // Repetitions rank contexts, never recognition or mastery.
                var rank = if (first.word in known) 5 else 0
                if (first.word in saved || group.any { it.lookup }) rank += 4
                if (signs.size > 1) rank += 3
                if (first.page) rank += 2
                if (required.any { profiles[it]?.goal == HanziGoal.Write }) rank += 3
                if (required.any { profiles[it]?.skill(HanziSkill.Memory)?.let { m ->
                        m.attempts > 0 && m.due <= now
                    } == true }) rank += 6
                rank + minOf(contexts.size, 3) to contexts
            }.sortedByDescending { it.first }.distinctBy { it.second.first().word }.take(8)

            val examples = mutableListOf<CardExample>()
            val cards = ranked.mapIndexed { i, (_, places) ->
                val first = places.first()
                val id = -1L - i
                for (p in places.take(4)) examples += CardExample(cardId = id, example = p.sentence, exampleTranslation = "")
                WordCard(id, engine.info.tag, first.word, first.reading, first.meaning, first.sentence, "",
                    createdAt = now, introducedAt = now)
            }
            return BookWritingSet(cards, examples)
        }

        val current = select(page)
        val recent = if (past.isEmpty()) null else select(page + past).takeIf { it.cards.isNotEmpty() && it != current }
        return BookWritingChoices(current, recent)
    }

    private fun places(text: String, tokens: List<RToken>, offset: Int, page: Boolean,
        meaning: (RToken) -> Triple<String, String, Boolean>?): List<WritingPlace> {
        val ignored = VocabularyStats.nameTokens(ReaderBlock.Text(text, false, tokens), names, engine)
        return tokens.mapIndexedNotNull { i, token ->
            val word = token.text
            if (token.kind != TokenKind.HAN || i in ignored || word in names ||
                com.hanreader.app.ja.JaGrammar.isKey(token.pinyin) || word.length !in 1..4 || !engine.studyable(word) || engine.isName(word)) return@mapIndexedNotNull null
            val (reading, gloss, lookup) = meaning(token) ?: return@mapIndexedNotNull null
            val pronunciation = reading.ifBlank { engine.reading(word).orEmpty() }.trim()
            if (pronunciation.isEmpty() || gloss.isBlank()) return@mapIndexedNotNull null
            val sentence = ChapterBuilder.sentence(text, token.start - offset, token.end - offset, engine.info.sentenceEnd)
            WritingPlace(word, pronunciation, gloss.trim(), sentence, page, lookup)
        }
    }

    private fun previous(batch: EncounterBatch): List<WritingPlace> {
        val groups = batch.words.groupBy(WordEncounter::fragmentId)
        val prepare = engine.chapter(emptyList(), TextOptions())
        return batch.fragments.sortedWith(compareByDescending<ReadingFragment> { it.chapter }
            .thenByDescending { it.block }.thenByDescending { it.textStart }).flatMap { f ->
            if (f.bookId != book.id || f.sourceKey != "book:${book.id}" || f.chapter > chapter.index ||
                f.chapter == chapter.index && f.block > limitBlock) return@flatMap emptyList()
            val seen = groups[f.id].orEmpty().filter { w ->
                w.language == engine.info.tag && w.start >= f.textStart && w.end > w.start &&
                    w.end - w.start == w.original.length && f.text.startsWith(w.original, w.start - f.textStart) &&
                    (f.chapter < chapter.index || f.block < limitBlock || w.end <= limitChar)
            }.sortedBy { it.start }
            val index = seen.associateBy { it.start to it.end }
            // History keeps a whole paragraph, even when only one token was visible. Join
            // adjacent observed words across punctuation only, never across an unread word.
            val ranges = mutableListOf<IntRange>()
            for (w in seen) {
                val prev = ranges.lastOrNull()
                val start = w.start - f.textStart
                val end = w.end - f.textStart
                if (prev != null && (start <= prev.last + 1 || start - prev.last <= 5 &&
                    f.text.substring(prev.last + 1, start).none(Char::isLetterOrDigit))) {
                    ranges[ranges.lastIndex] = prev.first..maxOf(prev.last, end - 1)
                } else ranges += start until end
            }
            ranges.flatMap { range ->
                val slice = prepare(f.text.substring(range))
                val base = f.textStart + range.first
                places(slice.text, slice.tokens, 0, page = false) { t ->
                    val w = index[base + t.start to base + t.end] ?: return@places null
                    if (w.original != t.text) return@places null
                    val lookup = w.lookups > 0 && w.lookupWord == t.text
                    val reading = w.lookupReading?.takeIf { lookup && it.isNotBlank() }?.let { ZhReadings.current.current(t.text, it) } ?: t.pinyin
                    val gloss = userMeanings[ContextMeanings.here(book.id, f.chapter, f.block, w.start)]
                        ?: userMeanings[ContextMeanings.inBook(book.id, t.text)] ?: userMeanings[t.text]
                        ?: w.lookupMeaning?.takeIf { lookup && it.isNotBlank() }
                        ?: t.contextMeaning ?: engine.cardTranslation(t.text, reading)
                    Triple(reading, gloss.orEmpty(), lookup)
                }
            }
        }
    }
}
