package com.hanreader.app.reader

import com.hanreader.app.ai.AiCheck
import com.hanreader.app.ai.AiContext
import com.hanreader.app.en.EnBookContextAuditTest
import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class SelectiveGlossTest {
    private val engine = EnBookContextAuditTest.engine
    private fun block(text: String): ReaderBlock.Text {
        val prepared = engine.chapter(listOf(text), TextOptions())(text)
        return ReaderBlock.Text(text, false, prepared.tokens)
    }

    private fun ReaderGlosses.hidden(t: RToken, known: KnownWords, candidates: Set<String>,
                                     adaptive: Boolean = true, manual: Map<String, String> = emptyMap()): Boolean {
        val page = if (adaptive) AdaptivePage(mapOf(0 to mapOf(t.start to AdaptiveDecision(false, false)))) else null
        return hideTranslation(0, t, KnownMatcher(known, engine), known, emptySet(), emptySet(), manual,
            true, UnknownGlossFilter(candidates, known, emptySet()), page, true)
    }

    @Test fun anAcceptedOverlayOnFamiliarWordsStaysHiddenWithOrWithoutHistory() {
        val b = block("There was a storm.")
        val head = b.tokens.first()
        assertEquals("there be", head.phraseLemma)
        val known = KnownWords(setOf("there", "be", "a"), emptySet())
        assertTrue(KnownMatcher(known, engine).isKnown("There"))
        val unknown = setOf("storm")
        for (original in listOf("There", "There was")) {
            val row = AiCheck("c", 1L, 0, 0, "hash", 0, 5, 0, original.length, original,
                "быть", "разразилась", null, "high", "accepted")
            val values = mutableMapOf<String, String>()
            val units = mutableMapOf<String, String>()
            AiContext.overlay(values, b, 0, listOf(row), true, units)
            assertEquals("разразилась ·", values["@0:0"])
            val glosses = ReaderGlosses(values, units)
            for (adaptive in listOf(false, true)) {
                assertTrue(glosses.hidden(head, known, unknown, adaptive))
                assertTrue(glosses.hidden(head, known, unknown, adaptive, mapOf("0:0" to "началась")))
                assertFalse(glosses.hidden(b.tokens.first { it.text == "storm" }, known, unknown, adaptive))
                assertFalse(glosses.hidden(head, KnownWords(known, setOf("there be")), unknown, adaptive))
            }
        }
    }

    @Test fun knownInflectionAndContextOverrideCannotRestoreAnAutomaticHint() {
        val verb = block("It clattered.").tokens.first { it.text == "clattered" }
        val g = ReaderGlosses(mapOf("@0:${verb.start}" to "гремело ·"),
            contextualSenses = mapOf(0 to mapOf(verb.start to "гремело")))
        val known = KnownWords(setOf("clatter"), emptySet())
        val stale = setOf("clattered")
        assertTrue(g.hidden(verb, known, stale))
        assertFalse(g.hidden(verb, KnownWords(emptySet(), setOf("clatter")), emptySet()))
    }

    @Test fun nicknameBeforeSurnameIsNotAnAnimalButOrdinaryNounsRemainHintable() {
        val b = block("Moose Malloy laughed. A moose ran past.")
        val hidden = VocabularyStats.nameTokens(b, emptySet(), engine)
        assertEquals(listOf("Moose", "Malloy"), b.tokens.filterIndexed { i, _ -> i in hidden }.map { it.text })
        assertFalse(engine.isName("moose"))
        for (s in listOf("Moose live here.", "Cold Water", "Moose, Malloy and I.", "Moose\nMalloy")) {
            assertTrue(s, engine.sureNames(block(s).tokens).isEmpty())
        }
    }
}
