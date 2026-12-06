package com.hanreader.app.reader

import com.hanreader.app.WordCard
import com.hanreader.app.ai.AiCheck
import com.hanreader.app.ai.AiContext
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.ZhContextRegressionTest
import org.junit.Assert.*
import org.junit.Test

class ContextSenseHintsTest {
    private val engine = ZhContextRegressionTest.engine
    private val known = setOf("花")
    private val matcher = KnownMatcher(known, engine)

    private fun block(text: String): ReaderBlock.Text {
        val prepared = engine.chapter(listOf(text), TextOptions())(text)
        return ReaderBlock.Text(prepared.text, heading = false, tokens = prepared.tokens, shown = prepared.shown)
    }

    @Test fun onlyTheDifferentOccurrenceShowsAHintForAKnownWord() {
        val block = block("她把花放在桌子上。他花了三天找工作。")
        val (flower, spending) = block.tokens.filter { it.text == "花" }
        val hints = ContextSenseHints.inBlock(block, 0, engine, matcher, emptyMap(), emptyList(), emptyMap()) { false }
        assertEquals(mapOf(spending.start to "потратить"), hints)
        val glosses = ReaderGlosses(null, contextualSenses = mapOf(0 to hints))
        assertTrue(glosses.hideKnown(0, flower, matcher, known, emptyMap()))
        assertFalse(glosses.hideKnown(0, spending, matcher, known, emptyMap()))
        assertTrue(glosses.hideKnown(0, spending, matcher, known, emptyMap(), showContextualSenses = false))
        assertTrue(matcher.isDirectlyKnown(spending))
    }

    @Test fun aLearnedSenseIsUsedForComparisonAndManualGlossesWin() {
        val block = block("他花了三天找工作。")
        val card = WordCard(language = "zh-CN", word = "花", reading = "huā", translation = "Потратить; тратить",
            example = "", exampleTranslation = "", intervalDays = 30)
        assertTrue(ContextSenseHints.inBlock(block, 0, engine, matcher, mapOf("花" to listOf(card)),
            emptyList(), emptyMap()) { false }.isEmpty())
        assertTrue(ContextSenseHints.inBlock(block, 0, engine, matcher, emptyMap(), emptyList(), emptyMap()) {
            it.text == "花"
        }.isEmpty())
        assertTrue(ContextSenseHints.inBlock(block, 0, engine, KnownMatcher(emptySet(), engine), emptyMap(),
            emptyList(), emptyMap()) { false }.isEmpty())
    }

    @Test fun onlyAcceptedExactAiTranslationsAreHighlighted() {
        val block = block("这个设计很花。")
        val token = block.tokens.first { it.text == "花" }
        val row = AiCheck("hash", 1, 0, 0, "context", token.start, token.end, token.start, token.end, "花",
            "цветок", "пёстрый", null, "high", "accepted")
        val values = mutableMapOf<String, String>()
        AiContext.overlay(values, block, 0, listOf(row), indicators = true)
        fun hints(check: AiCheck) = ContextSenseHints.inBlock(block, 0, engine, matcher, emptyMap(), listOf(check), values) { false }
        assertEquals(mapOf(token.start to "пёстрый"), hints(row))
        assertTrue(hints(row.copy(state = "proposed")).isEmpty())
        assertTrue(hints(row.copy(end = token.end + 1)).isEmpty())
    }
}
