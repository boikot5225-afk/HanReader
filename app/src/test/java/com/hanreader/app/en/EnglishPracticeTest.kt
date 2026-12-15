package com.hanreader.app.en

import com.hanreader.app.*
import com.hanreader.app.WordPracticeSkill.*
import org.junit.Assert.*
import org.junit.Test

class EnglishPracticeTest {
    private val card = WordCard(1, "en-US", "account", "", "счёт", "We took into account the cost.", "",
        introducedAt = 1, successfulReviews = 4, nextReviewAt = 80000000)
    private fun grade(c: WordCard, grade: RecallGrade, example: Long = 0, hints: Int = 0) =
        c.copy(practiceResults = SkillPractice.rate(c.practiceResults, Collocation, grade, hints, 1234, example))

    @Test fun matchesInflectedVerbAndUsesMeaningOfWholeExpression() {
        val task = EnglishPractice.task(card, emptyList(), EnEngineTest.engine)!!
        assertEquals("We took ____ account the cost.", task.gap)
        assertEquals("into", task.answer)
        assertEquals("принимать во внимание", task.phraseMeaning)
        assertEquals("take into account", task.phrase)
        assertEquals("принимать во внимание", EnglishPractice.hints(task).first())
        assertTrue(EnglishPractice.hints(task).none { it == task.answer })
    }

    @Test fun separatedVerbLeavesObjectInPlaceAndRetainsSurfaceForm() {
        val c = card.copy(word = "turn off", translation = "выключить", example = "She turned it off.")
        val task = EnglishPractice.task(c, emptyList(), EnEngineTest.engine)!!
        assertEquals("She turned it ____.", task.gap)
        assertEquals("off", task.answer)
        val next = EnglishPractice.task(grade(c, RecallGrade.GOOD), emptyList(), EnEngineTest.engine)!!
        assertEquals("She ____ it off.", next.gap)
        assertEquals("turned", next.answer)
    }

    @Test fun punctuationBoundariesAndOtherLanguagesAreRespected() {
        for (s in listOf("They took, into account.", "Take\ninto account.", "She kept accounting for it.")) {
            val term = card.copy(word = "take into account", example = s)
            assertNull(EnglishPractice.task(term, emptyList(), EnEngineTest.engine))
        }
        assertNull(SkillPractice.task(card.copy(language = "es-ES"), Collocation, emptyList()))
        assertNull(EnglishPractice.task(card.copy(example = "My account is empty."), emptyList(), null))
    }

    @Test fun mistakesRepeatTheGapAndSuccessRotatesWithoutChangingReading() {
        val rows = listOf(CardExample(3, 2, "We account for nine.", ""),
            CardExample(4, 1, "They account for half.", ""), CardExample(5, 1, "On account of rain.", ""))
        val miss = grade(card, RecallGrade.AGAIN, 4)
        val assisted = grade(miss, RecallGrade.EASY, 4, 2)
        for (c in listOf(card, miss, assisted)) {
            val task = EnglishPractice.task(c, rows, null)!!
            assertEquals(4L, task.exampleId)
            assertEquals("for", task.answer)
        }
        val good = grade(assisted, RecallGrade.GOOD, 4)
        assertEquals(5L, EnglishPractice.task(good, rows, null)!!.exampleId)
        assertEquals(WordPracticeResult(3, 1), WordPractice.read(good.practiceResults)[Collocation])
        assertEquals(WordPracticeResult(), WordPractice.recognition(good.practiceResults))
        assertEquals(Collocation, SkillPractice.choose(listOf(miss), rows, emptySet(), 700000, true, 0)?.skill)
    }

    @Test fun reverseUsesMaskedContextBeforeShowingLetters() {
        val reverse = SkillPractice.task(card.copy(word = "overwhelming", translation = "подавляющий",
            example = "It was overwhelming."), Reverse, emptyList())!!
        val steps = EnglishPractice.hints(reverse)
        assertEquals("It was ____.", steps.first())
        assertTrue(steps.size >= 3)
        assertTrue(steps.none { reverse.answer in it })
        assertEquals("overwhelming", reverse.answer)
    }

    @Test fun manualQueueRejectsCardsWithoutAUsableExpression() {
        val bad = card.copy(id = 2, word = "rain", example = "Rain.")
        val fresh = card.copy(id = 3, introducedAt = 0, word = "take into account")
        assertArrayEquals(longArrayOf(1), SkillPractice.manualQueue(listOf(bad, card, fresh), emptyList(), Collocation))
    }
}
