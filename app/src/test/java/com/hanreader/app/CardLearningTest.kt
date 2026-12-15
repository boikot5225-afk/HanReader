package com.hanreader.app

import com.hanreader.app.ai.LessonAi
import org.junit.Assert.*
import org.junit.Test

class CardLearningTest {
    private val card = WordCard(id = 1, language = "zh-CN", word = "拆开", reading = "chāikāi",
        translation = "распаковать", example = "他拆开了信封。", exampleTranslation = "", writingIntervalDays = 14)
    private fun rate(before: WordCard, grade: RecallGrade, time: Long = 5000, hints: Int = 0, id: Long = 1) =
        CardLearning.rate(before, CardLearning.plan(before, grade, hints, time), time, id)

    @Test fun fourGradesHaveSeparateConsequences() {
        val prior = card.copy(successfulReviews = 3, intervalDays = 7)
        val again = rate(prior, RecallGrade.AGAIN)
        assertEquals(605000L, again.nextReviewAt)
        assertEquals(1, again.recognitionLapses)
        assertEquals(1, again.successfulReviews)
        val helped = rate(prior, RecallGrade.HELPED)
        assertEquals(1, helped.intervalDays)
        assertEquals(0, helped.recognitionLapses)
        assertEquals(2, helped.successfulReviews)
        assertEquals(14, rate(prior, RecallGrade.GOOD).intervalDays)
        assertEquals(28, rate(prior, RecallGrade.EASY).intervalDays)
        assertEquals(14, helped.writingIntervalDays)
        assertEquals(5000L, helped.introducedAt)
    }

    @Test fun hintsCannotBeClaimedAsIndependentRecall() {
        val rated = rate(card, RecallGrade.EASY, hints = 4)
        val answer = CardHistory.read(rated.practiceResults).single()
        assertFalse(answer.correct)
        assertEquals(RecallGrade.HELPED, answer.grade)
        assertEquals(4, answer.hints)
        assertEquals(0, WordPractice.recognition(rated.practiceResults).remembered)
        assertEquals(0, rated.recognitionLapses)
        assertEquals(605000L, rated.nextReviewAt)
        assertEquals(0, rate(rated, RecallGrade.HELPED).recentErrors())
        assertEquals(1, rate(rated, RecallGrade.AGAIN, hints = 4).recognitionLapses)
        assertEquals("•", partialGloss("я", 4))
        assertFalse(partialGloss("воздух; газ", 4).contains("воздух"))
    }

    @Test fun failedAttemptsRotateExamplesAndKeepOtherSkillsSeparate() {
        val examples = listOf(1L,2L,3L).map { CardExample(it, 1, "пример $it", "") }
        val first = rate(card, RecallGrade.AGAIN)
        assertEquals(2L, ExampleSelection.choose(first, ReviewMode.RECOGNITION, examples).id)
        val second = rate(first, RecallGrade.AGAIN, time = 6000, id = 2)
        assertEquals(3L, ExampleSelection.choose(second, ReviewMode.RECOGNITION, examples).id)
        assertEquals(1L, ExampleSelection.choose(second, ReviewMode.WRITING, examples).id)
        assertEquals(2, second.recentErrors())
        assertEquals(1, CardLearning.plan(second, RecallGrade.AGAIN, 0, 7000).days)
        assertNull(CardLearning.plan(second, RecallGrade.AGAIN, 0, 7000).retryGap)
        assertEquals(2, CardLearning.plan(second, RecallGrade.AGAIN, 0, 90000000).retryGap)
        val good = rate(second, RecallGrade.GOOD, 7000)
        assertEquals(1, good.intervalDays)
        assertEquals(0, rate(good, RecallGrade.GOOD, 8000).recentErrors())
    }

    @Test fun requeueIsSpacedAndDoesNotDuplicateOrIntroduceOtherWords() {
        val other = card.copy(id = 2)
        val list = listOf(other, card, card.copy(id = 3))
        val retry = mapOf(1L to 3)
        assertEquals(listOf(other), CardLearning.queue(listOf(card, other), list, retry, 2))
        assertEquals(listOf(card, other), CardLearning.queue(listOf(card, other), list, retry, 3))
        assertTrue(CardLearning.queue(emptyList(), list, retry, 2).isEmpty())
        assertEquals(2, CardLearning.plan(card, RecallGrade.AGAIN, 0, 5000).retryGap)
        assertEquals(5, CardLearning.plan(rate(card, RecallGrade.AGAIN), RecallGrade.AGAIN, 0, 5100).retryGap)
    }

    @Test fun lessonDependsOnSenseAndRevisitsTheBookAfterRecovery() {
        val lesson = ChineseLessons.find(card)!!
        assertNull(ChineseLessons.find(card.copy(translation = "другой смысл")))
        assertNull(ChineseLessons.find(card.copy(language = "ja")))
        assertNull(lesson.practiceExample(card))
        val first = rate(card, RecallGrade.AGAIN)
        assertEquals(lesson.examples.first(), lesson.practiceExample(first))
        assertEquals(lesson.examples.last(), lesson.practiceExample(rate(first, RecallGrade.AGAIN)))
        assertNull(lesson.practiceExample(rate(first, RecallGrade.GOOD)))
        assertTrue(lesson.combinations.all { it.text.contains(card.word) })
    }

    @Test fun excerptsKeepTheOriginalClauseAndRejectAmbiguity() {
        val text = "一大早在小区门口等了半天以后，他拆开了信封，然后就去找他的朋友。"
        assertEquals("…他拆开了信封…", shortContext(card, text))
        assertNull(shortContext(card, text + "拆开另一个。"))
        assertNull(shortContext(card, card.example))
        assertNull(shortContext(card, text.replace("拆开", "打开")))
    }

    @Test fun recoveredWordGetsAControlAndIndependentLongTermFallback() {
        val failed = rate(card, RecallGrade.AGAIN)
        val plan = CardLearning.plan(failed, RecallGrade.GOOD, 0, 10000)
        assertEquals(5, plan.retryGap)
        assertEquals(1, plan.days)
        assertNull(CardLearning.plan(failed, RecallGrade.GOOD, 0, 90000000).retryGap)
        assertNull(CardLearning.plan(rate(failed, RecallGrade.GOOD), RecallGrade.GOOD, 0, 11000).retryGap)
    }

    @Test fun concreteSensesStayDistinct() {
        val tools = ChineseLessons.find(card.copy(translation = "разобрать"))!!
        assertFalse(tools.examples.any { "包装" in it.text })
        assertFalse(ChineseLessons.find(card)!!.examples.any { "机器" in it.text })
        assertNull(ChineseLessons.find(card.copy(translation = "распаковать; разобрать")))
    }

    @Test fun generatedLessonRequiresRealTargetAndDistinctExamples() {
        val json = """{"word":"拆开","explanation":"Открыть упаковку.","examples":[{"text":"请拆开信封。","translation":"Вскрой конверт."},{"text":"请拆开包装。","translation":"Открой упаковку."}],"combinations":[{"text":"拆开机器","translation":"разобрать механизм"}]}"""
        assertTrue(LessonAi.parse(card, json).generated)
        for (bad in listOf(json.replace("请拆开信封", "打开信封"), json.replace("包装", "信封"),
            json.replace("拆开机器", "拆开"), """{"uncertain":true}""")) {
            assertTrue(runCatching { LessonAi.parse(card, bad) }.isFailure)
        }
        assertNotEquals(LessonAi.key(card), LessonAi.key(card.copy(translation = "другое")))
        assertFalse(LessonAi.payload(card).toString().contains(card.example))
    }
}
