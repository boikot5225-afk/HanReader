package com.hanreader.app.reader

import com.hanreader.app.CardHistory
import com.hanreader.app.RecallGrade
import com.hanreader.app.WordCard
import org.junit.Assert.*
import org.junit.Test

class ReadingReviewTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val card = WordCard(id = 5, language = "en-US", word = "charge", reading = "",
        translation = "плата", example = "", exampleTranslation = "", createdAt = 1,
        writingIntervalDays = 14, writingNextReviewAt = now + day, writingSuccessfulReviews = 4)

    @Test fun matchMustBeUniqueAndComplete() {
        val other = card.copy(id = 6, translation = "обвинение")
        assertNull(readingCard(listOf(card), ""))
        assertNull(readingCard(listOf(card), "плата за услугу"))
        assertNull(readingCard(listOf(card), "заряд"))
        assertNull(readingCard(listOf(card, card.copy(id = 9)), "плата"))
        assertNull(readingCard(listOf(card.copy(translation = "плата; заряд")), "плата; заряд"))
        assertEquals(other, readingCard(listOf(card, other), " Обвинение "))
    }

    @Test fun savingFromTheOpenDictionaryDoesNotCreateAnImmediateReview() {
        assertTrue(readingChoices(card.copy(createdAt = now), now, true, now).isEmpty())
        assertTrue(readingChoices(card.copy(createdAt = now + 1), now + 2, false, now).isEmpty())
        assertTrue(readingChoices(card, now, false, 0L).isEmpty())
        assertTrue(ReadingAnswer.INDEPENDENT in readingChoices(card, now, true, now))
        for (translation in listOf("плата, заряд", "плата…", "плата / сбор", "плата ·")) {
            assertNull(readingCard(listOf(card.copy(translation = translation)), translation))
        }
    }

    @Test fun helpedIsNotIndependentAndWritingIsUnaffected() {
        val options = readingChoices(card, now, false)
        assertFalse(ReadingAnswer.INDEPENDENT in options)
        assertTrue(ReadingAnswer.HELPED in options)
        assertNull(readingReview(card, card, ReadingAnswer.INDEPENDENT, now, false))
        val result = readingReview(card, card, ReadingAnswer.HELPED, now, false)!!
        val answer = CardHistory.read(result.card.practiceResults).single()
        assertEquals(RecallGrade.HELPED, answer.grade)
        assertEquals(1, answer.hints)
        assertFalse(answer.correct)
        assertTrue(result.countsAsReview)
        assertEquals(card.recognitionLapses, result.card.recognitionLapses)
        assertEquals(card.writingNextReviewAt, result.card.writingNextReviewAt)
        assertEquals(card.writingSuccessfulReviews, result.card.writingSuccessfulReviews)
    }

    @Test fun onlyTheDueUnassistedAnswerCanAdvance() {
        val result = readingReview(card, card, ReadingAnswer.INDEPENDENT, now, true)!!
        assertEquals(RecallGrade.GOOD, CardHistory.read(result.card.practiceResults).single().grade)
        assertEquals(1, result.card.successfulReviews)
        assertNull(readingReview(card, result.card, ReadingAnswer.INDEPENDENT, now, true))
        assertNull(readingReview(result.card, result.card, ReadingAnswer.INDEPENDENT, now, true))
        assertNull(readingReview(card, card.copy(translation = "атака"), ReadingAnswer.FORGOT, now, true))
        assertEquals(RecallGrade.AGAIN, CardHistory.read(
            readingReview(card, card, ReadingAnswer.FORGOT, now, false)!!.card.practiceResults).single().grade)
    }

    @Test fun movingReviewForwardIsOptionalAndDoesNotGrade() {
        val future = card.copy(nextReviewAt = now + 7 * day, introducedAt = 1, successfulReviews = 3)
        assertEquals(listOf(ReadingAnswer.SOONER), readingChoices(future, now, true))
        val earlier = readingReview(future, future, ReadingAnswer.SOONER, now, true)!!
        assertFalse(earlier.countsAsReview)
        assertEquals(future.copy(nextReviewAt = now + day), earlier.card)
        assertTrue(readingChoices(earlier.card, now, true).isEmpty())
    }
}
