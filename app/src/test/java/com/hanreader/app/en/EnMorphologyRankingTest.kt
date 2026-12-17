package com.hanreader.app.en

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnMorphologyRankingTest {
    private val engine = EnEngineTest.engine

    private fun checkReading(text: String, word: String, key: String, gloss: String? = null, other: String? = null) {
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        val i = tokens.indexOfFirst { it.text == word }
        assertTrue(text, i >= 0)
        assertEquals(text, key, tokens[i].pinyin)
        val choices = engine.cardAnalyses(tokens, text, i, i)
        assertEquals(text, key, choices.first().entry.key)
        if (gloss != null) assertEquals(text, gloss, engine.glossShort(tokens[i]))
        if (other != null) assertTrue(text, choices.any { it.entry.key == other })
    }

    @Test fun prepositionsAreNotRareVerbsOrCausalClauses() {
        checkReading("He walked with him.", "with", "with/prep", "с", "withe/verb")
        checkReading("She waited for him.", "for", "for/prep", "для", "for/conj")
        checkReading("He stayed, for he was tired.", "for", "for/conj")
    }

    @Test fun directFunctionWordsOutrankVerbCues() {
        checkReading("I closed the door.", "the", "the/article", "определённый артикль", "the/adv")
        checkReading("The more I read, the better.", "The", "the/adv")
        checkReading("She saw me and him.", "and", "and/conj", "и", "and/verb")
    }

    @Test fun nounAndVerbUsesSurviveDefaultRanking() {
        checkReading("He just left.", "just", "just/adv", other = "just/adj")
        checkReading("A just man spoke.", "just", "just/adj")
        checkReading("Two minutes later he spoke.", "minutes", "minute/noun", other = "minute/verb")
        checkReading("She minutes the meeting.", "minutes", "minute/verb")
        checkReading("A minute later she arrived.", "minute", "minute/noun")
        checkReading("A minute detail mattered.", "minute", "minute/adj")
        checkReading("I can swim.", "can", "can/verb", "мочь", "can/noun")
        checkReading("He opened a can of beans.", "can", "can/noun", "банка", "can/verb")
    }
}
