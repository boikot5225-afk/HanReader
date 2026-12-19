package com.hanreader.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeCountersTest {
    private val card = WordCard(
        id = 1L, language = "es", word = "árbol", reading = "arbol",
        translation = "дерево", example = "", exampleTranslation = ""
    )
    private val now = 100_000L
    private fun summary(cards: List<WordCard>, limit: Int = 10): String {
        val queue = ReviewQueue.build(cards, ReviewMode.RECOGNITION, now, dayStart = 0L, dailyLimit = limit)
        return recognitionSummary(queue, cards, now)
    }

    @Test fun onlyDueAndPreviouslyIntroducedWordsAreReviews() {
        val fresh = (1L..14L).map { card.copy(id = it) }
        assertEquals("10 новых · 0 повторений", summary(fresh))
        assertEquals("1 новое · 1 повторение", summary(fresh + card.copy(id = 20L, introducedAt = 1L), limit = 2))
    }

    @Test fun anEmptyRecognitionQueueDoesNotClaimWritingIsDone() {
        val dueToWrite = card.copy(introducedAt = 1L, nextReviewAt = now + 120_000L, writingNextReviewAt = 0L)
        assertEquals("Следующее повторение через 2 мин.", summary(listOf(dueToWrite)))
        assertEquals("Лимит новых слов на сегодня исчерпан.", summary(listOf(dueToWrite, card.copy(id = 2)), limit = 1))
    }

    @Test fun queryNarrowsTheCardsUsedForFilterCounts() {
        val old = card.copy(id = 2, word = "ave", reading = "ave", translation = "птица", introducedAt = 1L, intervalDays = 30)
        val cards = listOf(card, old)
        assertEquals(cards, matchingCards(cards, "   "))
        assertEquals(listOf(card), matchingCards(cards, " ÁR "))
        assertEquals(listOf(card), matchingCards(cards, "ARBOL"))
        assertEquals(0, matchingCards(cards, "птица").count(WordFilter.NEW::accepts))
        assertEquals(1, matchingCards(cards, "птица").count(WordFilter.LEARNED::accepts))
    }
}
