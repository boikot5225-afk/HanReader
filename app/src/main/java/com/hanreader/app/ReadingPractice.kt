package com.hanreader.app

import com.hanreader.app.ai.StoryWords
import com.hanreader.app.reader.WordFamiliarity
import kotlinx.coroutines.flow.first

internal data class Retention(val days: Int, val correct: Int, val total: Int) {
    val label get() = if (total == 0) "Нет проверок" else "${correct * 100L / total}% · $correct из $total"
}

internal data class ReadingPlan(
    val cards: List<WordCard>,
    val encounters: Map<String, WordFamiliarity>,
    val sources: Map<Long, List<WordSource>>,
    val familiar: List<String>,
    val retention: List<Retention>
) {
    fun story(selected: List<WordCard>): StoryWords {
        val targets = selected.map { it.word to it.translation }
        return StoryWords(targets, familiar.filterNot { word -> targets.any { it.first.equals(word, true) } }.take(24))
    }
    fun counts(card: WordCard) = ReadingExamples.keys(card.word).mapNotNull(encounters::get)
}

internal object ReadingPractice {
    private val windows = mapOf(1 to 20..36, 7 to 144..192, 30 to 648..792)

    // One latest qualifying test per card and horizon. A hint breaks the independent streak.
    fun retention(histories: List<List<CardAnswer>>): List<Retention> = windows.map { (days, hours) ->
        val results = histories.mapNotNull { rows ->
            rows.zipWithNext().firstOrNull { (test, previous) ->
                val elapsed = test.time - previous.time
                !test.known && !previous.known && previous.correct && previous.hints == 0 &&
                    elapsed in hours.first * 3600000L..hours.last * 3600000L
            }?.first
        }
        Retention(days, results.count { it.correct && it.hints == 0 }, results.size)
    }

    fun plan(cards: List<WordCard>, counts: List<WordFamiliarity>, sources: List<WordSource>): ReadingPlan {
        val encounters = counts.associateBy { it.lemma }
        val histories = cards.associate { card -> card.id to CardLearning.recent(card) }
        val difficult = cards.filter { it.recentErrors() > 0 }.mapTo(hashSetOf()) { it.id }
        val ranked = cards.sortedWith(compareByDescending<WordCard> {
            histories[it.id]?.firstOrNull()?.correct == false || it.id in difficult
        }.thenBy { it.introducedAt == 0L }.thenBy { it.successfulReviews }
            .thenBy { card -> ReadingExamples.keys(card.word).sumOf { encounters[it]?.encounters ?: 0L } }
            .thenByDescending { it.createdAt })
        val familiar = cards.filter { it.successfulReviews >= 3 && histories[it.id]?.firstOrNull()?.correct != false &&
            it.word.length in 1..32 }.sortedByDescending { it.successfulReviews }.map { it.word }.distinct().take(32)
        return ReadingPlan(ranked, encounters, sources.groupBy { it.cardId }, familiar, retention(histories.values.toList()))
    }

    suspend fun load(db: LexiconDatabase, cards: List<WordCard>): ReadingPlan {
        val language = cards.first().language
        val counts = cards.flatMap { ReadingExamples.keys(it.word) }.distinct().chunked(500).flatMap {
            db.wordHistoryDao().familiarity(language, it).first()
        }
        return plan(cards, counts, db.cardDao().sourcesByLanguage(language))
    }
}
