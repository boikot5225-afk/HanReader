package com.hanreader.app.reader

import com.hanreader.app.CardAnswer
import com.hanreader.app.CardHistory
import com.hanreader.app.WordCard
import com.hanreader.app.WordPracticeSkill
import com.hanreader.app.ai.AiCheck
import com.hanreader.app.ai.AiContext
import com.hanreader.app.ai.AiFragment
import com.hanreader.app.ai.AiTerm
import com.hanreader.app.ai.IndependentTranslation
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Test

class AdaptiveCorrectionTest {
    private val token = RToken("charge", "charge/noun", TokenKind.HAN, 0, 6, true)
    private val term = AiTerm("id", "charge", "charge", "заряд", 0, 6, "charge")
    private val fragment = AiFragment(7, 0, 0, "chapter", "charge", "", "", "ANY", "",
        listOf(term), setOf(0, 6), language = "en-US", strategy = IndependentTranslation.FLASH)
    private val row = AiCheck("key", 7, 0, 0, "hash", 0, 6, 0, 6, "charge", "заряд", "плата",
        null, "high", "accepted")
    private val answer = CardAnswer(1L, WordPracticeSkill.Meaning.name, true)
    private val practiced = WordCard(language = "en-US", word = "charge", reading = "", translation = "плата",
        example = "", exampleTranslation = "", practiceResults = CardHistory.add(
            CardHistory.add("", answer), answer.copy(time = 172_800_001L)))

    private fun decide(t: RToken = token, gloss: String = "плата", automatic: String? = gloss,
        cards: List<WordCard> = listOf(practiced), help: Boolean = false) =
        decideAdaptive(t, gloss, cards, adaptiveCardSignals(cards),
            Exposure(WordFamiliarity("charge", 103, 0, 50, 20), 1), pinned = true, needsHelp = help,
            known = true, marked = true, knownReading = false, automatic = automatic)

    @Test fun onlyMatchingMasteredMeaningCanFadeWithOrWithoutIndicator() {
        for (mode in listOf(IndependentTranslation.FLASH, IndependentTranslation.PRO)) {
            val automatic = AiContext.adaptiveCorrection(fragment.copy(strategy = mode), row)
            assertEquals("плата", automatic)
            for (shown in listOf("плата", "плата ·")) {
                assertTrue(decide(gloss = shown, automatic = automatic).hide)
                assertFalse(decide(gloss = shown, automatic = automatic, help = true).hide)
                assertFalse(decide(gloss = shown, automatic = null).hide)
            }
        }
    }

    @Test fun exposureAndFormKnowledgeCannotOverrideUncertainOrNewMeaning() {
        assertFalse(decide(cards = emptyList()).hide)
        assertFalse(decide(cards = listOf(practiced.copy(practiceResults = ""))).hide)
        assertFalse(decide(cards = listOf(practiced.copy(
            practiceResults = CardHistory.add(practiced.practiceResults, answer.copy(time = 260_000_000L, correct = false))))).hide)
        assertFalse(decide(gloss = "обвинение").hide)
        assertFalse(decide(gloss = "плата", automatic = "обвинение").hide)
        assertFalse(decide(t = token.copy(contextMeaning = "обвинение")).hide)
        assertFalse(decide(cards = listOf(practiced, practiced.copy(translation = "обвинение"))).hide)
        val multiple = "плата; обвинение"
        assertFalse(decide(gloss = multiple, cards = listOf(practiced.copy(translation = multiple))).hide)
        assertFalse(decide(t = token.copy(phraseLemma = "take charge")).hide)
    }

    @Test fun protectedAndManuallyAppliedMeaningsStayVisible() {
        assertNull(AiContext.adaptiveCorrection(fragment.copy(strategy = null), row))
        assertNull(AiContext.adaptiveCorrection(fragment.copy(protected = listOf(0 until 6)), row))
        assertNull(AiContext.adaptiveCorrection(fragment, row.copy(confidence = "low")))
        assertNull(AiContext.adaptiveCorrection(fragment, row.copy(state = "rejected")))
        assertNull(AiContext.adaptiveCorrection(fragment, row.copy(state = "proposed")))
        assertNull(AiContext.adaptiveCorrection(fragment, row.copy(end = 8)))
        // Accepting a suggestion that previously failed the negation guard still pins it.
        val word = term.copy(start = 4, end = 10, sentence = "not charge")
        val negative = fragment.copy(terms = listOf(word), text = word.sentence, boundaries = setOf(0, 3, 4, 10))
        assertNull(AiContext.adaptiveCorrection(negative,
            row.copy(start = 4, end = 10, termStart = 4, termEnd = 10, translation = "не платить")))
    }

    @Test fun chineseReadingIsIndependentAndDifferentReadingsStayVisible() {
        val xing = token.copy(text = "行", pinyin = "xíng", end = 1)
        val card = practiced.copy(language = "zh-CN", word = "行", reading = "xíng", translation = "идти")
        val hidden = decide(t = xing, gloss = "идти", cards = listOf(card))
        assertTrue(hidden.hide)
        assertFalse(hidden.hideReading)
        assertFalse(decide(t = xing.copy(pinyin = "háng"), gloss = "идти", cards = listOf(card)).hide)
    }
}
