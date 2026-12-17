package com.hanreader.app.reader

import com.hanreader.app.CardLearning
import com.hanreader.app.RecallGrade
import com.hanreader.app.WordCard

/** Only an explicit self-report can change the recognition schedule. */
internal enum class ReadingAnswer(val label: String, val grade: RecallGrade?) {
    INDEPENDENT("Вспомнил сам", RecallGrade.GOOD),
    HELPED("С подсказкой", RecallGrade.HELPED),
    FORGOT("Не вспомнил", RecallGrade.AGAIN),
    SOONER("Повторить в течение суток", null)
}

internal data class ReadingResult(val card: WordCard, val feedback: String, val countsAsReview: Boolean)

/** When the displayed meaning is ambiguous the dictionary still works, but no card is graded. */
internal fun readingCard(cards: List<WordCard>, meaning: String): WordCard? {
    val key = meaning.trim().lowercase().replace('ё', 'е')
    if (key.isBlank() || key.endsWith('…') || key.any { it in ";；,，/·\n" }) return null
    return cards.singleOrNull { it.translation.trim().lowercase().replace('ё', 'е') == key }
}

internal fun readingChoices(
    card: WordCard, now: Long, recallOpportunity: Boolean, openedAt: Long = Long.MAX_VALUE
): List<ReadingAnswer> {
    // Saving a card and immediately expanding the same dictionary entry is not a review.
    if (card.createdAt >= openedAt) return emptyList()
    if (card.nextReviewAt > now) {
        return if (StudyStages.earlierReview(card, now) != null) listOf(ReadingAnswer.SOONER) else emptyList()
    }
    return buildList {
        if (recallOpportunity) add(ReadingAnswer.INDEPENDENT)
        add(ReadingAnswer.HELPED)
        add(ReadingAnswer.FORGOT)
    }
}

/** Recheck the snapshot in the transaction. A second tap, edit, or concurrent review invalidates it. */
internal fun readingReview(
    shown: WordCard, current: WordCard, answer: ReadingAnswer, now: Long, recallOpportunity: Boolean
): ReadingResult? {
    if (shown != current || answer !in readingChoices(current, now, recallOpportunity)) return null
    val grade = answer.grade ?: return StudyStages.earlierReview(current, now)?.let {
        ReadingResult(it, "Повтор в течение суток. Прогресс сохранён.", false)
    }
    val plan = CardLearning.plan(current, grade, if (grade == RecallGrade.HELPED) 1 else 0, now)
    return ReadingResult(CardLearning.rate(current, plan, now, 0L), "Следующий повтор ${plan.interval}.", true)
}
