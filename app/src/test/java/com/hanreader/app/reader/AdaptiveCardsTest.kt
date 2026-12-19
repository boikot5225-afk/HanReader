package com.hanreader.app.reader

import com.hanreader.app.CardAnswer
import com.hanreader.app.CardHistory
import com.hanreader.app.RecallGrade
import com.hanreader.app.ReviewMode
import com.hanreader.app.WordCard
import com.hanreader.app.WordPracticeSkill
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveCardsTest {
    private val base = WordCard(language = "zh-CN", word = "行", reading = "xíng", translation = "идти",
        example = "", exampleTranslation = "")
    private val first = LocalDate.of(2025, 1, 2).atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val second = first + 120_000
    private val meaning = CardAnswer(first, WordPracticeSkill.Meaning.name, true)
    private val spoken = CardAnswer(first, WordPracticeSkill.Pronunciation.name, true, grade = RecallGrade.GOOD)
    private val recognition = CardAnswer(first, ReviewMode.RECOGNITION.name, true)

    private fun card(vararg answers: CardAnswer) =
        base.copy(practiceResults = answers.fold("", CardHistory::add))

    private fun signals(vararg answers: CardAnswer) = adaptiveCardSignals(listOf(card(*answers)))

    private val go = RToken("行", "xíng", com.hanreader.app.zh.TokenKind.HAN, 0, 1, true)

    private fun decision(card: WordCard, token: RToken = go, need: Boolean = false) =
        decideAdaptive(token, card.translation, listOf(card), adaptiveCardSignals(listOf(card)),
            Exposure(WordFamiliarity(card.word, 3, 0, 0, 0), 1),
            pinned = false, needsHelp = need, known = true, marked = false, knownReading = false)

    @Test fun explicitKnowledgeWinsOverFailedPronunciationAndStalePage() {
        val failed = decision(card(spoken.copy(correct = false)))
        assertEquals(true, failed.failedReading)
        assertEquals(true, hideAdaptiveReading(failed, marked = true, unknown = false, restoreFailedReading = false))
        assertEquals(false, hideAdaptiveReading(failed, marked = true, unknown = false, restoreFailedReading = true))
        assertEquals(true, hideAdaptiveReading(null, marked = true, unknown = false, restoreFailedReading = true))
        val stale = decision(card(spoken, spoken.copy(time = second)))
        assertEquals(true, stale.hideReading)
        assertEquals(false, hideAdaptiveReading(stale, marked = true, unknown = true, restoreFailedReading = false))
    }

    @Test fun savedAndScheduledCardsNeedPositiveEvidenceForEachChannel() {
        fun hidden(vararg answers: CardAnswer): Pair<Boolean, Boolean> {
            val result = decision(card(*answers).copy(intervalDays = 60))
            return result.hide to result.hideReading
        }
        val m2 = meaning.copy(time = second)
        val p2 = spoken.copy(time = second)
        assertEquals(false to false, hidden())
        assertEquals(false to false, hidden(meaning, spoken))
        assertEquals(true to false, hidden(meaning, m2))
        assertEquals(false to true, hidden(spoken, p2))
        assertEquals(true to true, hidden(meaning, spoken, m2, p2))
        assertEquals(false to true, hidden(meaning, spoken, m2, p2, m2.copy(correct = false)))
        assertEquals(true to false, hidden(meaning, spoken, m2, p2, p2.copy(correct = false)))
        val unknown = decision(card(meaning, spoken, m2, p2), need = true)
        assertEquals(false, unknown.hide)
        assertEquals(false, unknown.hideReading)
    }

    @Test fun optionalHelpNeedsAnActualFailureOnTheSameReading() {
        val wrong = card(spoken.copy(correct = false))
        val unrelated = card(meaning.copy(correct = false))
        val listening = card(spoken.copy(skill = WordPracticeSkill.Listening.name, correct = false))
        for (c in listOf(unrelated, listening, base, wrong.copy(reading = "háng"), wrong.copy(reading = ""))) {
            assertEquals(true, hideAdaptiveReading(decision(c), marked = true, unknown = false,
                restoreFailedReading = true))
        }
        val fresh = wrong.copy(language = "ja-JP", word = "生", reading = "なま", translation = "сырой")
        val token = go.copy(text = "生", pinyin = "生", jaReading = "なま")
        assertEquals(true, decision(fresh, token).failedReading)
        assertEquals(false, decision(fresh, token.copy(jaReading = "せい")).failedReading)
        assertEquals(false, decision(fresh, token.copy(jaReading = null)).failedReading)
    }

    @Test fun readingSelectionDoesNotDependOnTheTranslationChannel() {
        val first = card(spoken, spoken.copy(time = second))
        val row = base.copy(reading = "háng", translation = "ряд")
        val cards = listOf(first, row)
        assertEquals(first, pronunciationCardFor(go, cards, "zh-CN"))
        assertEquals(row, pronunciationCardFor(go.copy(pinyin = "háng"), cards, "zh-CN"))
        assertEquals(null, pronunciationCardFor(go, cards, "ja-JP"))
        assertEquals(null, pronunciationCardFor(go, cards + base, "zh-CN"))
        assertEquals(null, pronunciationCardFor(go.copy(pinyin = ""), cards, "zh-CN"))
    }

    @Test fun classicFilterRetainsNamesAndManualMarks() {
        val filter = UnknownGlossFilter(setOf("的", "侯贵平"), setOf("的"), setOf("侯贵平"))
        for (word in listOf("的", "侯贵平")) {
            assertEquals(true, filter.excludes(word, null, false))
            assertEquals(true, filter.hidePinyin(word, false, false))
        }
    }

    @Test fun successfulPronunciationOnlySuppressesTheMatchingReading() {
        val cards = listOf(card(spoken, spoken.copy(time = second)))
        val filter = UnknownGlossFilter(setOf("行"), emptySet(), emptySet())
        fun hidden(reading: String): Boolean {
            val token = RToken("行", reading, com.hanreader.app.zh.TokenKind.HAN, 0, 1, true)
            val decision = decideAdaptive(token, null, cards, adaptiveCardSignals(cards), null,
                pinned = false, needsHelp = false, known = false, marked = false, knownReading = false)
            return filter.hidePinyin(token.text, false, decision.hideReading)
        }
        assertEquals(true, hidden("xíng"))
        assertEquals(false, hidden("háng"))
        assertEquals(false, filter.excludes("行", null, false))
    }

    @Test fun unrelatedSkillsAndLifetimeCountersGiveNoEvidence() {
        assertEquals(AdaptiveCardSignals(), adaptiveCardSignals(emptyList()))
        assertEquals(AdaptiveCardSignals(), adaptiveCardSignals(listOf(base.copy(
            intervalDays = 90, writingIntervalDays = 90, recognitionLapses = 5, practiceResults = "bad answers"))))
        val other = WordPracticeSkill.entries.filterNot { it.name in setOf(meaning.skill, spoken.skill) }
            .map { CardAnswer(first, it.name, false) } + CardAnswer(second, ReviewMode.WRITING.name, false)
        assertEquals(AdaptiveCardSignals(), signals(*other.toTypedArray()))
    }

    @Test fun directRatingsDoNotCrossChannels() {
        assertEquals(AdaptiveCardSignals(true, false), signals(meaning, spoken.copy(correct = false),
            meaning.copy(time = second)))
        assertEquals(AdaptiveCardSignals(false, true), signals(spoken, spoken.copy(time = second),
            recognition.copy(time = second, correct = false, grade = RecallGrade.AGAIN)))
        assertEquals(AdaptiveCardSignals(meaning = true), signals(recognition.copy(known = true)))
    }

    @Test fun masteryNeedsTwoIndependentAnswersOnDifferentLocalDates() {
        assertEquals(AdaptiveCardSignals(), signals(spoken, spoken.copy(time = first + 1000)))
        assertEquals(AdaptiveCardSignals(), signals(recognition, recognition.copy(time = second)))
        val good = recognition.copy(grade = RecallGrade.GOOD)
        val easy = recognition.copy(time = second, grade = RecallGrade.EASY)
        assertEquals(AdaptiveCardSignals(meaning = true), signals(good, easy))
        assertEquals(AdaptiveCardSignals(meaning = false), signals(good, easy, easy.copy(hints = 1)))
        assertEquals(AdaptiveCardSignals(meaning = false), signals(good, easy,
            easy.copy(grade = RecallGrade.HELPED, correct = false)))
    }

    @Test fun multipleCandidatesCannotShareMastery() {
        val learned = card(meaning, spoken, meaning.copy(time = second), spoken.copy(time = second))
        val unknown = base.copy(reading = "háng", translation = "ряд")
        assertEquals(AdaptiveCardSignals(false, false), adaptiveCardSignals(listOf(learned, unknown)))
    }

    @Test fun sameDaySuccessDoesNotUndoEarlierEvidenceOrOverrideARecentFailure() {
        val today = meaning.copy(time = second)
        val repeat = today.copy(time = second + 30_000)
        assertEquals(AdaptiveCardSignals(meaning = true), signals(meaning, today, repeat))
        assertEquals(AdaptiveCardSignals(meaning = false), signals(meaning.copy(correct = false), today, repeat))
        assertEquals(AdaptiveCardSignals(meaning = true), signals(meaning.copy(correct = false), today,
            repeat.copy(time = second + 86_400_000L)))
    }

    @Test fun switchingSenseDoesNotCarryMasteryOrErrorsAcrossCards() {
        val fee = card(meaning, meaning.copy(time = second)).copy(
            language = "en-US", word = "charge", reading = "", translation = "плата")
        val count = card(meaning.copy(correct = false)).copy(
            language = "en-US", word = "charge", reading = "", translation = "обвинение")
        val word = RToken("charge", "charge/noun", com.hanreader.app.zh.TokenKind.HAN, 0, 6, true)
        fun select(sense: String?, gloss: String, candidates: List<WordCard> = listOf(fee, count)) =
            adaptiveCardsForSense(word.copy(contextMeaning = sense), candidates, gloss, "en-US")
        assertEquals(listOf(fee), select("Плата", "плата"))
        assertEquals(AdaptiveCardSignals(meaning = true), adaptiveCardSignals(select("плата", "плата")))
        assertEquals(AdaptiveCardSignals(meaning = false), adaptiveCardSignals(select("обвинение", "обвинение")))
        assertEquals(2, select(null, "плата").size)
        assertEquals(2, select("плата", "обвинение").size)
        assertEquals(2, select("плата; обвинение", "плата; обвинение").size)
        assertEquals(3, select("плата", "плата", listOf(count, fee, fee.copy(id = 4L))).size)
        assertEquals(listOf(fee), select("плата", "плата", listOf(fee, count.copy(language = "es-ES"))))
    }

    @Test fun homographsWithDifferentReadingsNeedAnExactMatch() {
        val go = card(spoken, spoken.copy(time = second))
        val row = base.copy(reading = "háng", translation = "ряд")
        val token = RToken("行", "xíng", com.hanreader.app.zh.TokenKind.HAN, 0, 1, true)
        val cards = listOf(go, row)
        assertEquals(listOf(go), adaptiveCardsForSense(token, cards, "идти", "zh-CN"))
        assertEquals(cards, adaptiveCardsForSense(token, cards, "ряд", "zh-CN"))
        assertEquals(2, adaptiveCardsForSense(token, listOf(go, row.copy(reading = "")), "идти", "zh-CN").size)
        assertEquals(2, adaptiveCardsForSense(token, listOf(go, row.copy(reading = "xíng")), "идти", "zh-CN").size)
        val ja = token.copy(text = "生", pinyin = "生", jaReading = "なま")
        val fresh = base.copy(language = "ja-JP", word = "生", reading = "なま", translation = "сырой")
        val life = fresh.copy(reading = "せい", translation = "жизнь")
        assertEquals(listOf(fresh), adaptiveCardsForSense(ja, listOf(fresh, life), "сырой", "ja-JP"))
        assertEquals(true, protectAdaptiveSense(ja, listOf(life), "жизнь"))
    }

    @Test fun modelOrLegacyRatingsCannotSuppressReadingAfterTwoDates() {
        for (grade in listOf(null, RecallGrade.HELPED)) {
            val answer = spoken.copy(grade = grade, hints = if (grade == null) 0 else 1)
            assertEquals(false, decision(card(answer, answer.copy(time = second))).hideReading)
        }
        assertEquals(true, decision(card(spoken, spoken.copy(time = second))).hideReading)
    }
}
