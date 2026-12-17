package com.hanreader.app.es

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EsDativePhraseTest {
    private val engine = EsEngineTest.load()

    @Test fun dativeAndInflectedFormsUseTheSameEntryOnThePageAndCard() {
        val key = "bajarle los humos"
        for (verb in listOf("bajar", "bajarle", "bajarles", "Bájale", "bajándoles", "bajaron", "bajó", "bajará")) {
            val text = (if (verb == "bajó") "Le " else "") + "$verb los humos."
            val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
            val start = tokens.indexOfFirst { it.text == verb }
            val end = tokens.indexOfFirst { it.text == "humos" }
            assertEquals(text, start..end, engine.phraseAt(tokens, text, end))
            assertEquals(text, key, tokens[start].pinyin)
            assertEquals(text, "сбить спесь", engine.glossShort(verb, tokens[start].pinyin))
            assertEquals(text, EsEngine.IN_PHRASE, tokens[end].pinyin)
            assertNull(text, engine.glossShort("humos", tokens[end].pinyin))
            assertEquals(text, key, engine.cardAnalyses(tokens, text, start, end).first().entry.lemma)
        }
    }

    @Test fun unrelatedSmokeAndClauseBoundariesStaySeparate() {
        for (text in listOf("Bajó el humo.", "Bajó, los humos seguían allí.", "Bajó\nlos humos.", "Vio los humos.")) {
            val tokens = engine.inContext(engine.tokenize(text), text)
            assertNotEquals(text, "bajarle los humos", tokens.first().pinyin)
        }
    }

    @Test fun familiarConnectorsKeepTheirOwnGlosses() {
        val text = "Sin embargo, de vez en cuando le bajaban los humos."
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        fun gloss(head: String) = tokens.first { it.text == head }.let { engine.glossShort(it.text, it.pinyin) }
        assertEquals("однако", gloss("Sin"))
        assertEquals("иногда", gloss("de"))
        assertEquals("сбить спесь", gloss("bajaban"))
    }
}
