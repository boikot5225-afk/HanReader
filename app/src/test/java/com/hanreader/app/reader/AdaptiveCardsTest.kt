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
    private val spoken = CardAnswer(first, WordPracticeSkill.Pronunciation.name, true)
    private val recognition = CardAnswer(first, ReviewMode.RECOGNITION.name, true)

    private fun card(vararg answers: CardAnswer) =
        base.copy(practiceResults = answers.fold("", CardHistory::add))

    private fun signals(vararg answers: CardAnswer) = adaptiveCardSignals(listOf(card(*answers)))

    @Test fun explicitKnowledgeWinsOverFailedPronunciationAndStalePage() {
        val token = RToken("行", "xíng", com.hanreader.app.zh.TokenKind.HAN, 0, 1, true)
        val cards = listOf(card(spoken.copy(correct = false)))
        val marked = KnownWords(setOf(token.text), emptySet())
        val decision = decideAdaptive(token, null, cards, adaptiveCardSignals(cards), null,
            pinned = false, needsHelp = true, known = true, marked = true, knownReading = true)
        assertEquals(false, decision.hideReading)
        assertEquals(false, decision.needsPronunciation)

        // The chapter can still contain the word in its unknown set while the mark propagates.
        val stale = setOf(token.text)
        fun hidden(vocabulary: KnownWords): Boolean {
            val matcher = KnownMatcher(vocabulary, null)
            val filter = UnknownGlossFilter(stale, vocabulary, emptySet())
            return filter.hidePinyin(token.text, matcher.isDirectlyKnown(token), decision.hideReading,
                needsPronunciation = decision.needsPronunciation)
        }
        assertEquals(true, hidden(marked))
        assertEquals(false, hidden(KnownWords(emptySet(), stale)))
    }

    @Test fun savedWordsRestoreOnlyTheFailedChannel() {
        val filter = UnknownGlossFilter(emptySet(), emptySet(), emptySet())
        val token = RToken("行", "xíng", com.hanreader.app.zh.TokenKind.HAN, 0, 1, true)
        fun visible(vararg candidates: WordCard): Pair<Boolean, Boolean> {
            val cards = candidates.toList()
            val d = decideAdaptive(token, null, cards, adaptiveCardSignals(cards), null,
                pinned = false, needsHelp = false, known = false, marked = false, knownReading = false)
            val meaningVisible = !filter.excludes("行", null, false, needsMeaning = d.needsMeaning)
            val readingVisible = !filter.hidePinyin("行", false, d.hideReading,
                needsPronunciation = d.needsPronunciation)
            return meaningVisible to readingVisible
        }
        val failed = card(meaning.copy(correct = false), spoken.copy(time = second, correct = false))
        assertEquals(false to false, visible(base))
        assertEquals(false to true, visible(card(spoken.copy(correct = false))))
        assertEquals(true to false, visible(card(meaning.copy(correct = false))))
        assertEquals(true to true, visible(failed))
        assertEquals(false to false, visible(failed.copy(reading = "háng")))
        assertEquals(false to false, visible(failed, base))
    }

    @Test fun failedPracticeCannotRestoreHintsForNamesOrKnownWords() {
        val filter = UnknownGlossFilter(emptySet(), setOf("的"), setOf("侯贵平"))
        for (word in listOf("的", "侯贵平")) {
            assertEquals(true, filter.excludes(word, null, false, needsMeaning = true))
            assertEquals(true, filter.hidePinyin(word, false, false, needsPronunciation = true))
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
}
