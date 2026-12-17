package com.hanreader.app.en

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnFunctionWordsTest {
    private val engine get() = EnBookContextAuditTest.engine

    private fun reading(text: String, word: String): String {
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        val i = tokens.indexOfFirst { it.text == word }
        assertTrue(text, i >= 0)
        val picked = engine.cardAnalyses(tokens, text, i, i).first().entry.key
        assertEquals(text, picked, tokens[i].pinyin)
        return picked
    }

    @Test fun pronounAndPrepositionsAreNotDictionaryAbbreviations() {
        val line = "A friend of mine spoke to me."
        assertEquals("of/prep", reading(line, "of"))
        assertEquals("to/prep", reading(line, "to"))
        assertEquals("me/pron", reading(line, "me"))
        assertEquals("to/particle", reading("We wanted to swim.", "to"))
    }

    @Test fun containerOrAbility() {
        assertEquals("can/noun", reading("I held the coffee can.", "can"))
        assertEquals("can/verb", reading("Coffee can help.", "can"))
    }

    @Test fun comparativeClauseAndOrdinaryArticle() {
        assertEquals("the/adv", reading("The more we talked, the more certain I became.", "the"))
        assertEquals("the/article", reading("She took the better seat.", "the"))
    }

    @Test fun properNounsRetainTheirGrammaticalRole() {
        assertEquals("Randy/noun", reading("Randy Starr smiled.", "Randy"))
        assertEquals("Starr/noun", reading("Randy Starr smiled.", "Starr"))
        assertEquals("Carmen/noun", reading("I took Carmen’s gun.", "Carmen’s"))
        assertTrue(engine.isName("Velma"))
        assertFalse(engine.studyable("Velma"))
        assertFalse(engine.isName("Abby"))
    }
}
