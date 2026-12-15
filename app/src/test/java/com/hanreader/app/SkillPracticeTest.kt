package com.hanreader.app

import com.hanreader.app.WordPracticeSkill.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SkillPracticeTest {
    private val now = 123_000_000L
    private val day = 86_400_000L
    private val card = WordCard(7, "zh-CN", "出示", "chūshì", "предъявлять", "请出示证件。", "Предъявите документы.",
        introducedAt = 1, successfulReviews = 3, nextReviewAt = now + day)
    private fun choose(c: WordCard = card, audio: Boolean = true, turn: Int = 0) =
        SkillPractice.choose(listOf(c), emptyList(), emptySet(), now, audio, turn)?.skill

    @Test fun masksEveryOccurrenceAndRotatesOnlyWithinTheSameSense() {
        val rows = listOf(CardExample(id = 3, cardId = 9, example = "出示护照。", exampleTranslation = ""),
            CardExample(id = 4, cardId = 7, example = "出示证件，再出示护照。", exampleTranslation = ""),
            CardExample(id = 5, cardId = 7, example = "请出示车票。", exampleTranslation = ""))
        val first = SkillPractice.task(card, Cloze, rows)!!
        assertEquals("____证件，再____护照。", first.gap)
        assertEquals("出示", first.answer)
        assertEquals(4L, first.exampleId)
        val second = SkillPractice.task(card, Cloze, rows, first.exampleId)!!
        assertEquals("请____车票。", second.gap)
        assertEquals(first, SkillPractice.task(card, Cloze, rows, second.exampleId))
    }

    @Test fun noTrivialOrAmbiguousPrompts() {
        for (s in listOf("", "出示！", "出示，出示", "没有。"))
            assertNull(SkillPractice.task(card.copy(example = s), Cloze, emptyList()))
        assertNull(SkillPractice.task(card.copy(translation = "出示 — предъявлять"), Reverse, emptyList()))
        val es = card.copy(language = "es-ES", word = "casa", example = "Ella se casa.")
        assertEquals("Ella se ____.", SkillPractice.task(es, Cloze, emptyList())?.gap)
        assertNull(SkillPractice.task(es.copy(example = "Ella está casada."), Cloze, emptyList()))
    }

    @Test fun automaticTasksRespectScheduleMaturityAndSpeechAvailability() {
        assertNull(choose(card.copy(introducedAt = 0)))
        assertNull(choose(card.copy(successfulReviews = 1)))
        assertNull(choose(card.copy(nextReviewAt = now)))
        assertNull(choose(card.copy(successfulReviews = 2), audio = false))
        assertEquals(Listening, choose(card.copy(successfulReviews = 2)))
        assertEquals(Reverse, choose(audio = false))
        assertEquals(Cloze, choose(turn = 2))
        assertNull(SkillPractice.choose(listOf(card), emptyList(), setOf(card.word), now, true, 0))
        val forgotten = CardHistory.add("", CardAnswer(1, ReviewMode.RECOGNITION.name, false))
        assertNull(choose(card.copy(practiceResults = forgotten)))
    }

    @Test fun weakDirectionBecomesPriorityAfterCooldownAndDoesNotAffectReading() {
        val prior = WordPractice.recognize("", true)
        val missed = SkillPractice.rate(prior, Reverse, RecallGrade.AGAIN, 0, now - 600000L, 0)
        assertEquals(Reverse, choose(card.copy(practiceResults = missed)))
        val helped = SkillPractice.rate(missed, Reverse, RecallGrade.EASY, 1, now - 100, 0)
        assertNull(choose(card.copy(practiceResults = helped)))
        assertEquals(WordPracticeResult(1, 1), WordPractice.recognition(helped))
        assertEquals(WordPracticeResult(2, 0), WordPractice.read(helped)[Reverse])
        assertEquals(RecallGrade.HELPED, CardHistory.read(helped).first().grade)
        assertTrue(CardHistory.difficulties(helped).isEmpty())
    }

    @Test fun successfulSkillsWaitIndependentlyAndLegacyListeningResultsStillCount() {
        val old = CardHistory.add(WordPractice.grade("", Listening, true), CardAnswer(now - 1000000, Listening.name, true))
        assertEquals(Reverse, choose(card.copy(practiceResults = old)))
        val both = SkillPractice.rate(old, Reverse, RecallGrade.EASY, 0, now - 900000, 0)
        assertEquals(Cloze, choose(card.copy(practiceResults = both)))
        val all = SkillPractice.rate(both, Cloze, RecallGrade.GOOD, 0, now - 800000, 3)
        assertNull(choose(card.copy(practiceResults = all)))
        assertEquals(3L, CardHistory.read(all).first().exampleId)
        assertEquals(3 * day, SkillPractice.interval(CardHistory.read(old), RecallGrade.GOOD))
        assertEquals(7 * day, SkillPractice.interval(CardHistory.read(old), RecallGrade.EASY))
    }

    @Test fun manualQueueFiltersBeforeLimitingAndDeduplicates() {
        val cards = (10L..20L).map { card.copy(id = it, example = "") } + listOf(card, card.copy(id = 8))
        assertTrue(SkillPractice.manualQueue(cards, emptyList(), Cloze).single() in 7L..8L)
        assertEquals(5, SkillPractice.manualQueue(cards.map { it.copy(word = "字" + it.id) }, emptyList(), Listening).size)
    }

    @Test fun backupPreservesPreferenceAndIndependentResultsWithDefaultForOlderCopies() {
        val graded = card.copy(practiceResults = SkillPractice.rate("", Reverse, RecallGrade.GOOD, 0, now, 0))
        val settings = LearningSettings("zh-CN", mixedPractice = false)
        val json = BackupFormat.encode(Backup(1, listOf(graded), emptyList(), listOf(settings)))
        val decoded = BackupFormat.decode(json)
        assertEquals(graded.practiceResults, decoded.cards.single().practiceResults)
        assertFalse(decoded.settings.single().mixedPractice)
        val legacy = JSONObject(json)
        legacy.getJSONArray("settings").getJSONObject(0).remove("mixedPractice")
        assertTrue(BackupFormat.decode(legacy.toString()).settings.single().mixedPractice)
    }
}
