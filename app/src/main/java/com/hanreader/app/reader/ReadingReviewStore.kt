package com.hanreader.app.reader

import androidx.room.withTransaction
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.WordCard

/** An answer and its daily counter are one operation, including for concurrent taps. */
internal suspend fun LexiconDatabase.saveReadingReview(
    card: WordCard,
    answer: ReadingAnswer,
    recallOpportunity: Boolean,
    day: Int
): String = withTransaction {
    val cards = cardDao()
    val current = cards.getById(card.id) ?: return@withTransaction "Карточка уже удалена."
    val result = readingReview(card, current, answer, System.currentTimeMillis(), recallOpportunity)
        ?: return@withTransaction "Карточка изменилась. Открой слово ещё раз."
    cards.update(result.card)
    if (result.countsAsReview) statsDao().addReview(day)
    result.feedback
}
