package com.hanreader.app

import com.hanreader.app.reader.RToken
import com.hanreader.app.reader.adaptiveCardSignals
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Test

class DelayedPronunciationTest {
    private val delayed = WordPracticeSkill.DelayedPronunciation
    private val spoken = WordPracticeSkill.Pronunciation
    private val at = 1_700_000_000_000L
    private val due = at + DelayedPronunciation.WEEK
    private val card = WordCard(15, "en-US", "book", "bʊk", "книга", "This book is old.", "",
        introducedAt = 1, successfulReviews = 3, nextReviewAt = due + 5000)
    private val rows = listOf(
        CardExample(7, 15, card.example, ""),
        CardExample(8, 15, " THIS Book is OLD! ", "Ещё один перевод"),
        CardExample(9, 21, "Don't book a hotel.", ""),
        CardExample(10, 15, "A booklet costs less.", ""),
        CardExample(11, 15, "The book's pages.", ""),
        CardExample(12, 15, "Book, book…", ""),
        CardExample(13, 15, "She borrowed a book.", ""))
    private fun success(c: WordCard = card, time: Long = at) = c.copy(
        practiceResults = SkillPractice.rate(c.practiceResults, spoken, RecallGrade.GOOD, 0, time, 7))
    private fun queue(c: WordCard, now: Long = due, examples: List<CardExample> = rows) =
        DelayedPronunciation.queue(listOf(c), examples, now)

    @Test fun onlyUnassistedProductionStartsTheWeek() {
        for (entry in listOf(
            CardAnswer(at, spoken.name, true),
            CardAnswer(at, spoken.name, true, known = true, grade = RecallGrade.GOOD),
            CardAnswer(at, spoken.name, true, grade = RecallGrade.GOOD, hints = 1),
            CardAnswer(at, spoken.name, false, grade = RecallGrade.AGAIN),
            CardAnswer(at, spoken.name, true, grade = RecallGrade.HELPED),
            CardAnswer(at, WordPracticeSkill.Listening.name, true, grade = RecallGrade.GOOD)
        )) assertTrue(queue(card.copy(practiceResults = CardHistory.add("", entry))).isEmpty())
        assertTrue(queue(success(), due - 1).isEmpty())
        assertEquals(13L, queue(success()).single().exampleId)
        assertEquals(13L, queue(success(success(), due - 2)).single().exampleId)
        val forgotten = success().copy(practiceResults =
            SkillPractice.rate(success().practiceResults, spoken, RecallGrade.AGAIN, 0, due - 2, 7))
        assertTrue(queue(forgotten).isEmpty())
        assertTrue(queue(success(forgotten, due - 1)).isEmpty())
    }

    @Test fun changingPunctuationOrSenseIsNotTransfer() {
        val c = success()
        assertTrue(queue(c, examples = rows.dropLast(1)).isEmpty())
        assertTrue(queue(c, examples = rows.takeLast(1)).isEmpty())
        val es = success(card.copy(language = "es-ES", word = "casa", example = "En casa."))
        val esRows = listOf(CardExample(7, 15, es.example, ""), CardExample(8, 15, "Casi siempre.", ""))
        assertTrue(queue(es, examples = esRows).isEmpty())
        assertEquals(9L, queue(es, examples = esRows + CardExample(9, 15, "La casa es azul.", "")).single().exampleId)
    }

    @Test fun anyOutcomeConsumesOneCheckAndKeepsTheSkillsIndependent() {
        val c = success()
        val task = queue(c).single()
        for (grade in listOf(RecallGrade.GOOD, RecallGrade.HELPED, RecallGrade.AGAIN)) {
            val result = SkillPractice.rate(c.practiceResults, delayed, grade, 0, due, task.exampleId)
            val rated = c.copy(practiceResults = result)
            assertFalse(DelayedPronunciation.current(task, rated, rows, due))
            assertEquals(adaptiveCardSignals(listOf(c)), adaptiveCardSignals(listOf(rated)))
            assertEquals(WordPracticeResult(1, 1), WordPractice.read(result)[spoken])
            assertEquals(WordPracticeResult(1, if (grade == RecallGrade.GOOD) 1 else 0), WordPractice.read(result)[delayed])
            val more = rows + CardExample(14, 15, "Open that book.", "")
            assertTrue(queue(rated, due + DelayedPronunciation.WEEK, more).isEmpty())
            val next = success(rated, due + 1)
            assertEquals(14L, queue(next, due + 1 + DelayedPronunciation.WEEK, more).single().exampleId)
        }
    }

    @Test fun transferMissDoesNotChangeDifficultiesOrMixedPractice() {
        val c = success()
        fun miss(result: String) = SkillPractice.rate(result, delayed, RecallGrade.AGAIN, 0, due, 13)
        val rated = c.copy(practiceResults = miss(miss(c.practiceResults)))
        assertEquals(0, rated.recentErrors())
        assertEquals(WordPracticeSkill.Listening, SkillPractice.choose(listOf(rated), rows,
            emptySet(), due, audioReady = true, turn = 0)?.skill)
    }

    @Test fun gradingRechecksTheActualExampleAndReading() {
        val c = success()
        val task = queue(c).single()
        assertTrue(DelayedPronunciation.current(task, c, rows, due))
        assertFalse(DelayedPronunciation.current(task, c, rows.dropLast(1), due))
        assertFalse(DelayedPronunciation.current(task, c.copy(reading = "different"), rows, due))
        assertFalse(DelayedPronunciation.current(task, c, rows.dropLast(1) + rows.last().copy(example = "A new book."), due))
    }

    @Test fun wholeTokenAndReadingMustAgreeForChineseAndJapanese() {
        val zh = card.copy(language = "zh-CN", word = "行", reading = "háng", translation = "ряд")
        val token = RToken("行", "háng", TokenKind.HAN, 0, 1, true)
        assertTrue(DelayedPronunciation.sameReading(zh, listOf(token)))
        assertFalse(DelayedPronunciation.sameReading(zh, listOf(token.copy(pinyin = "xíng"))))
        assertFalse(DelayedPronunciation.sameReading(zh, listOf(token.copy(text = "银行"))))
        assertFalse(DelayedPronunciation.sameReading(zh, listOf(token.copy(contextMeaning = "идти"))))
        val ja = card.copy(language = "ja-JP", word = "一日", reading = "ついたち")
        val day = token.copy(text = ja.word, jaReading = "ついたち")
        assertTrue(DelayedPronunciation.sameReading(ja, listOf(day)))
        assertFalse(DelayedPronunciation.sameReading(ja, listOf(day.copy(jaReading = "いちにち"))))
    }
}
