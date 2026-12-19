package com.hanreader.app

import org.junit.Assert.*
import org.junit.Test

class AdaptiveIntervalTest {
    private val day = 86_400_000L
    private val now = day * 100
    private fun answer(age: Int, ok: Boolean = true, skill: String = "RECOGNITION") =
        CardAnswer(now - day * age, skill, ok)
    private val steady = listOf(5, 8, 12, 17).map { answer(it) }
    private val struggling = listOf(answer(4), answer(7, false), answer(11, false))

    @Test fun adaptsOnlyToEstablishedIndependentEvidence() {
        assertEquals(17, CardLearning.calibratedDays(14, steady, now))
        assertEquals(7, CardLearning.calibratedDays(14, struggling, now))
        assertEquals(14, CardLearning.calibratedDays(14, List(8) { answer(4) }, now))
        assertEquals(14, CardLearning.calibratedDays(14, steady.take(3), now))
        assertEquals(14, CardLearning.calibratedDays(14, listOf(answer(1).copy(known = true)) + steady, now))
        assertEquals(3, CardLearning.calibratedDays(3, steady, now))
        assertEquals(14, CardLearning.calibratedDays(14, listOf(answer(-1)) + steady, now))
    }

    @Test fun writingAndRecognitionStayIndependent() {
        val history = (steady.map { it.copy(skill = "WRITING") } + struggling)
            .sortedBy { it.time }.fold("") { acc, a -> CardHistory.add(acc, a) }
        val card = WordCard(1, "en-US", "give", "", "дать", "", "", practiceResults = history,
            successfulReviews = 3, writingSuccessfulReviews = 3, intervalDays = 7)
        val plan = CardLearning.plan(card, RecallGrade.GOOD, 0, now)
        assertEquals(7, plan.days)
        val writing = CardHistory.rate(card, true, now, ReviewMode.WRITING)
        assertEquals(17, writing.writingIntervalDays)
        assertEquals(7, writing.intervalDays)
        assertEquals(card.nextReviewAt, writing.nextReviewAt)
    }
}
