package com.hanreader.app.reader

import com.hanreader.app.ReadingExamples
import com.hanreader.app.StudyEncounter
import com.hanreader.app.zh.ZhReadings
import kotlinx.coroutines.flow.first

// Book examples were already encountered. They are self-assessments, never held-out trials.
internal enum class BookResult { VIEWED, HELP, ALONE, COMPLETED, DIFFERENT }
internal const val BOOK_LIMIT = 24
internal val historyId = Regex("[0-9a-f]{64}")

/** Only opaque references to existing lookups. Neither quotes nor glosses enter the practice backup. */
internal data class BookReview(val first: String, val second: String, val result: BookResult, val due: Long) {
    val finished get() = result == BookResult.DIFFERENT || result == BookResult.COMPLETED
}

internal data class BookExample(
    val id: String, val word: String, val reading: String, val meaning: String, val sentence: String, val focus: IntRange
)

internal data class BookPair(val earlier: BookExample, val later: BookExample) {
    // If a gloss changes, the old attempt no longer refers to this possible sense.
    val id = WordHistory.wordId(earlier.id + later.id, 0, 0, listOf(
        earlier.word, ZhReadings.current.before(earlier.word, earlier.reading), earlier.meaning
    ).joinToString("\u0000"))

    fun review(now: Long, result: BookResult): BookReview {
        val due = when (result) {
            BookResult.COMPLETED, BookResult.DIFFERENT -> 0L
            BookResult.ALONE -> now + 7 * TRANSFER_DAY
            BookResult.VIEWED, BookResult.HELP -> now + TRANSFER_DAY
        }
        return BookReview(earlier.id, later.id, result, due)
    }
}

private fun bookExample(language: String, row: StudyEncounter): BookExample? {
    val e = row.encounter
    if (e.language != language || !row.sourceKey.startsWith("book:") || e.lookups <= 0 ||
        !historyId.matches(e.id) || e.lookupWord != e.lemma || e.lemma.isBlank()) return null
    val meaning = e.lookupMeaning?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val reading = e.lookupReading.orEmpty().trim()
        .let { if (language == "zh-CN") ZhReadings.current.current(e.lemma, it) else it }
    if (reading.isEmpty() && (language == "zh-CN" || language == "ja-JP")) return null
    val sentence = ReadingExamples.sentence(row) ?: return null
    if (e.original.isBlank() || e.end.toLong() - e.start != e.original.length.toLong()) return null
    val quote = sentence.trim('…')
    val start = e.start - row.textStart
    val at = row.text.indexOf(quote, maxOf(0, start + e.original.length - quote.length))
    if (at !in 0..start || at + quote.length < start + e.original.length ||
        !row.text.startsWith(e.original, start)) return null
    val offset = start - at + sentence.indexOf(quote)
    val focus = offset until offset + e.original.length
    if (sentence.removeRange(focus).none { it.isLetterOrDigit() }) return null
    return BookExample(e.id, e.lemma, reading, meaning, sentence, focus)
}

internal fun bookPairs(language: String, rows: List<StudyEncounter>): List<BookPair> =
    rows.mapNotNull { bookExample(language, it) }
        .groupBy { Triple(it.word, it.reading, it.meaning) }
        .values.mapNotNull { group ->
            val distinct = group.distinctBy { it.id }.distinctBy {
                ReadingExamples.textKey(it.sentence).lowercase().filter(Char::isLetterOrDigit)
            }
            if (distinct.size < 2) null else BookPair(distinct.last(), distinct.first())
        }

internal data class BookQueue(
    val ready: List<BookPair>, val upcoming: Long?, val validIds: Set<String>
)

/** Resolve scheduled references again. Clearing history or changing a lookup invalidates a pair. */
internal suspend fun BookReview.resolve(dao: WordHistoryDao, language: String, id: String): BookPair? {
    val later = dao.studyContext(second) ?: return null
    val earlier = dao.studyContext(first) ?: return null
    return bookPairs(language, listOf(later, earlier)).singleOrNull()?.takeIf { it.id == id }
}

internal suspend fun bookQueue(
    dao: WordHistoryDao, language: String, focus: Set<String>, saved: Map<String, BookReview>, now: Long
): BookQueue {
    val valid = linkedMapOf<String, BookReview>()
    val ready = mutableListOf<BookPair>()
    val busy = hashSetOf<String>()
    for ((id, state) in saved.entries.sortedBy { it.value.due }) {
        if (state.finished) {
            valid[id] = state
            continue
        }
        val pair = state.resolve(dao, language, id) ?: continue
        valid[id] = state
        busy += pair.earlier.word
        if (state.due <= now) ready += pair
    }
    val slots = BOOK_LIMIT - valid.values.count { !it.finished }
    if (slots > 0) {
        val keys = if (focus.isNotEmpty()) focus.take(16) else {
            dao.recentWords(language, now - 14 * TRANSFER_DAY, now - TRANSFER_DAY, now + 1)
                .filter { it.assistedPlaces >= 2 }.sortedByDescending { it.assistedPlaces }
                .take(16).map { it.lemma }
        }
        if (keys.isNotEmpty()) {
            val recent = dao.studyContexts(language, keys).first()
            ready += bookPairs(language, recent).filter { it.id !in valid && it.earlier.word !in busy }
                .distinctBy { it.earlier.word }.take(slots)
        }
    }
    return BookQueue(ready, valid.values.firstOrNull { it.due > now }?.due, valid.keys)
}

internal data class ChapterTransfer(val item: TransferItem, val prompt: RecallPrompt)

/** Only a lookup with an exact gloss can bypass the bank introduction. Confirm the sense after recall. */
internal fun chapterTransfer(
    language: String, words: List<ReviewWord>, decisions: Map<String, SummaryDecision>, progress: TransferProgress
): ChapterTransfer? {
    fun normalized(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
    for ((word, _, prompt) in words) {
        if (prompt == null || !word.tapped || decisions[word.key] == SummaryDecision.KNOWN ||
            prompt.source == MeaningSource.PROPOSED) continue
        val item = TransferBank.forLanguage(language).singleOrNull { item ->
            word.key.lowercase() in item.keys && progress[item.id].round == Round.INTRO &&
                (item.synonyms + item.meaning).any { prompt.answer.trim().equals(it, ignoreCase = true) } &&
                (language !in setOf("zh-CN", "ja-JP") || normalized(prompt.reading) == normalized(item.reading))
        } ?: continue
        val source = normalized(prompt.sentence)
        if (listOf(item.practice, transferScenario(item.id).scene).any { normalized(it.text) in source }) continue
        return ChapterTransfer(item, prompt)
    }
    return null
}
