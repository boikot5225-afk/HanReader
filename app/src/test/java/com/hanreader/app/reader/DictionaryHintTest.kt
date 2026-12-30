package com.hanreader.app.reader

import com.hanreader.app.reader.DictionaryHint.Source
import org.junit.Assert.*
import org.junit.Test

class DictionaryHintTest {
    @Test fun theNearestChoiceWinsOverAiAndDictionary() {
        val hint = dictionaryHint("у реки", "берег", null, listOf("банк"), true) { error("unused") }
        assertEquals("у реки", hint.text)
        assertEquals(Source.OWN, hint.source)
        assertEquals("у реки", hint.studyMeaning)
    }

    @Test fun blankOverridesCannotHideAnAcceptedMeaning() {
        val hint = dictionaryHint("  ", "берег", "Бэнк", listOf("банк"), false) { error("unused") }
        assertEquals("берег", hint.studyMeaning)
        assertTrue(hint.contextual)
        assertEquals(Source.AI, hint.source)
    }

    @Test fun aRecognizedNameIsNotGraded() {
        val hint = dictionaryHint(null, null, "Линь", emptyList(), false) { error("unused") }
        assertEquals("Линь", hint.text)
        assertEquals(Source.NAME, hint.source)
        assertEquals("", hint.studyMeaning)
    }

    @Test fun aListOfSensesIsNotEvidenceForGradingTheFirstOne() {
        val meanings = listOf("банк", "берег")
        val ambiguous = dictionaryHint(null, null, null, meanings, false) { error("unused") }
        assertEquals("банк", ambiguous.text)
        assertEquals(Source.ALTERNATIVES, ambiguous.source)
        assertEquals("", ambiguous.studyMeaning)
        val specific = dictionaryHint(null, null, null, meanings.reversed(), true) { error("unused") }
        assertEquals("берег", specific.studyMeaning)
        assertEquals(Source.CONTEXT, specific.source)
    }

    @Test fun oneActualMeaningIsEnoughEvenIfRepeated() {
        val hint = dictionaryHint(null, null, null, listOf("", "книга", "книга"), false) { error("unused") }
        assertEquals(Source.DICTIONARY, hint.source)
        assertEquals("книга", hint.studyMeaning)
    }

    @Test fun missingTranslationsDoNotCreatePlaceholderCards() {
        val fallback = dictionaryHint(null, null, null, emptyList(), false) { "slowly" }
        assertFalse(fallback.russian)
        assertEquals("slowly", fallback.text)
        assertEquals("", fallback.studyMeaning)
        val missing = dictionaryHint(null, null, null, emptyList(), false) { " " }
        assertNull(missing.text)
        assertEquals(Source.MISSING, missing.source)
        assertEquals("", missing.studyMeaning)
    }

    @Test fun oneSenseListedLineByLineIsNotAnAlternative() {
        val article = listOf("садиться; ехать", "садиться (на лошадь)", "принимать участие")
        val hint = dictionaryHint(null, null, null, article, false, oneSense = true) { error("unused") }
        assertEquals(DictionaryHint.Source.DICTIONARY, hint.source)
        assertEquals("садиться; ехать", hint.studyMeaning)
    }
}
