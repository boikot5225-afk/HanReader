package com.hanreader.app.reader

import com.hanreader.app.WordCard
import com.hanreader.app.en.EnEngineTest
import com.hanreader.app.es.EsEngineTest
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveUnitsTest {
    private fun token(text: String, key: String) = RToken(text, key, TokenKind.HAN, 0, text.length, true)
    private fun learned(meaning: String) = WordCard(language = "en-US", word = "charge", reading = "",
        translation = meaning, example = "", exampleTranslation = "", intervalDays = 30)

    @Test fun contextualLemmaAndPhrasalVerbKeepSeparateHistory() {
        val engine = EnEngineTest.engine
        val text = "She looked it up."
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        fun unit(word: String) = adaptiveUnit(tokens.first { it.text == word }, engine)
        assertEquals("look up", unit("looked"))
        assertEquals("look up", unit("up"))
        assertEquals("it", unit("it"))
        assertEquals("see", adaptiveUnit(token("saw", "see/verb"), engine))
        assertEquals("saw", adaptiveUnit(token("saw", "saw/noun"), engine))
    }

    @Test fun blockNounAndVerbShareStatisticsButNotAdaptiveRequests() {
        val engine = EnEngineTest.engine
        val noun = token("block", "block/noun")
        val verb = token("blocked", "block/verb")
        assertEquals("block", adaptiveUnit(noun, engine))
        assertEquals("block", adaptiveUnit(verb, engine))
        assertEquals("block/noun", adaptiveKey(noun, engine))
        assertEquals("block/verb", adaptiveKey(verb, engine))
        assertEquals(adaptiveKey(verb, engine), adaptiveKey(token("blocks", "block/verb"), engine))
        assertEquals("motionless", adaptiveKey(token("motionless", "motionless/adj"), engine))
    }

    @Test fun onePartOfSpeechCanHaveDifferentContextualSenses() {
        val engine = EnEngineTest.engine
        val noun = token("charge", "charge/noun")
        val fee = noun.copy(contextMeaning = "Плата")
        val accusation = noun.copy(contextMeaning = "обвинение")
        assertEquals(adaptiveKey(fee, engine), adaptiveKey(token("charge", "charge/noun#плата"), engine))
        assertFalse(adaptiveKey(fee, engine) == adaptiveKey(accusation, engine))
        assertFalse(adaptiveKey(fee, engine) == adaptiveKey(noun, engine))
    }

    @Test fun spanishPhraseUsesItsLemmaAndRuleMeaningStaysLocal() {
        val engine = EsEngineTest.load()
        val head = token("trajeron", "traer cola#иметь последствия")
        assertEquals("traer cola", adaptiveUnit(head, engine))
        assertTrue(protectAdaptiveSense(head, emptyList(), "иметь последствия"))
        assertTrue(protectAdaptiveSense(token("cola", IN_PHRASE), emptyList(), "хвост"))
    }

    @Test fun preserveHelpForNewOrConflictingSenses() {
        val base = token("charge", "charge/noun")
        val fee = learned("плата")
        val accusation = base.copy(contextMeaning = "обвинение")
        assertFalse(protectAdaptiveSense(base, emptyList(), "плата"))
        assertTrue(protectAdaptiveSense(accusation, emptyList(), "обвинение"))
        assertTrue(protectAdaptiveSense(accusation, listOf(fee), "обвинение"))
        assertTrue(protectAdaptiveSense(accusation, listOf(fee), "плата"))
        assertTrue(protectAdaptiveSense(base, listOf(fee, learned("заряд")), "плата"))
        assertFalse(protectAdaptiveSense(base, listOf(fee.copy(intervalDays = 1)), "плата"))
        assertTrue(protectAdaptiveSense(base, listOf(learned("плата; обвинение")), "плата"))
        assertFalse(protectAdaptiveSense(accusation, listOf(learned("Обвинение")), "обвинение"))
    }

    @Test fun aParticleTapRequestsTheExpressionButTheObjectRemainsIndependent() {
        val engine = EnEngineTest.engine
        val text = "She looked it up."
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        fun key(word: String) = adaptiveRequestKey(tokens, tokens.indexOfFirst { it.text == word }, engine)
        assertTrue(key("looked")!!.startsWith("look up"))
        assertEquals(key("looked"), key("up"))
        assertFalse(key("up") == key("it"))
        assertEquals(null, key(" "))
        assertEquals(null, adaptiveRequestKey(tokens, -1, engine))
    }

    @Test fun japaneseEndingsDoNotSplitALemmaButAlternateReadingsDo() {
        val engine = object : com.hanreader.app.lang.LanguageModule by EnEngineTest.engine {
            override fun reading(word: String) = if (word == "生") "なま" else "たべる"
        }
        val ate = token("食べた", "食べる").copy(jaReading = "たべた")
        val raw = token("生", "生").copy(jaReading = "なま")
        assertEquals("食べる", adaptiveKey(ate, engine, "食べる"))
        assertEquals("生", adaptiveKey(raw, engine, "生"))
        assertEquals("生~せい", adaptiveKey(raw.copy(jaReading = "せい"), engine, "生"))
        assertEquals("食べる~たべた", adaptiveKey(ate.copy(authorRuby = true), engine, "食べる"))
    }

    @Test fun alternateReadingsDoNotShareHelpRequests() {
        val engine = ZhEngine(com.hanreader.app.zh.ZhSegmenterTest.dict, 0L,
            russianChars = mapOf("行" to listOf("xíng" to "идти", "háng" to "ряд")))
        val a = token("行", "xíng")
        val b = token("行", "háng")
        assertEquals("行", adaptiveUnit(a, engine))
        assertEquals("行", adaptiveUnit(b, engine))
        assertFalse(adaptiveKey(a, engine) == adaptiveKey(b, engine))
        assertFalse(adaptiveKey(a, engine) == "行")
        assertFalse(adaptiveKey(b, engine) == "行")
    }
}
