package com.hanreader.app.en

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameAndContextRegressionTest {
    private val engine get() = EnBookContextAuditTest.engine

    private fun checkReading(text: String, word: String, key: String) {
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        val i = tokens.indexOfFirst { it.text == word }
        assertTrue(text, i >= 0)
        assertEquals(text, key, tokens[i].pinyin)
        assertEquals(text, key, engine.cardAnalyses(tokens, text, i, i).first().entry.key)
    }

    @Test fun prepositionsBeforePeopleAndPlaces() {
        checkReading("He nodded his head at Carmen.", "at", "at/prep")
        checkReading("He took a shot at Brody.", "at", "at/prep")
        checkReading("We saw its front on Randall Place.", "on", "on/prep")
    }

    @Test fun verbsNextToNames() {
        checkReading("The number is Wentworth 1234.", "is", "be/verb")
        checkReading("The something was Terry Lennox.", "was", "be/verb")
        checkReading("It was Carmen sitting beside a lamp.", "sitting", "sit/verb")
    }

    @Test fun adjectiveBeforeBrandName() {
        checkReading("A big Packard passed.", "big", "big/adj")
    }
}
