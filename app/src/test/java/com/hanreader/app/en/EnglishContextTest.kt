package com.hanreader.app.en

import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class EnglishContextTest {
    private val engine get() = EnBookContextAuditTest.engine
    private fun prepare(text: String) = engine.chapter(listOf(text), TextOptions())(text).tokens.also {
        assertEquals(text, it.joinToString("") { t -> t.text })
    }
    private fun hint(text: String, target: String) = prepare(text).first { it.text == target }.contextMeaning

    @Test fun dialogueNeedsReactionAndNoLiteralObject() {
        val line = prepare("“Smokes in here, huh? Tie that for me, pal.”")
        val gloss = line.first { it.text == "Smokes" }.contextMeaning.orEmpty()
        assertTrue("возможно" in gloss && "расист" in gloss)
        val phrase = line.filter { it.phraseLemma == "tie that for me" }
        assertEquals(listOf("Tie", "that", "for", "me"), phrase.map { it.text })
        assertEquals("ну как тебе такое?", engine.glossShort(phrase.first()))
        assertTrue(phrase.drop(1).all { it.pinyin == IN_PHRASE })
        assertNull(hint("She smokes in here, huh?", "smokes"))
        assertNull(hint("Tie that for me, pal.", "Tie"))
        assertNull(hint("A loose shoelace, huh? Tie that for me, pal.", "Tie"))
        assertNull(hint("Huh?\nTie that for me, pal.", "Tie"))
    }

    @Test fun expressionCardAndHintAgreeWithoutChangingOrdinaryRequests() {
        val text = "Huh? Tie that for me, pal."
        val tokens = prepare(text)
        val head = tokens.indexOfFirst { it.text == "Tie" }
        val end = tokens.indexOfFirst { it.text == "me" }
        assertEquals(head..end, engine.phraseAt(tokens, text, end))
        for (last in listOf(head, end)) {
            val card = engine.cardAnalyses(tokens, text, head, last).first().entry
            assertEquals("tie that for me", card.lemma)
            assertEquals(engine.glossShort(tokens[head]), engine.senses(card).first())
        }
        assertNull(hint("Smokes in here, huh? Pass me a cigarette.", "Smokes"))
        assertEquals("только что", hint("I just threw him out.", "just"))
        assertEquals("всего", hint("Just an hour.", "Just"))
        assertEquals("протокол", hint("They approved the minutes of the meeting.", "minutes"))
        assertEquals("минуты", hint("Three minutes later.", "minutes"))
    }

    @Test fun compoundActionsStayWithinOneClause() {
        assertEquals("раздавить в лепёшку", hint("He squashed it to a pulp.", "squashed"))
        assertEquals("раздавить в лепёшку", hint("Squash to a pulp.", "Squash"))
        assertNull(hint("He squashed it. To a pulp?", "squashed"))
        assertEquals("болезненно стиснуть мышцы", hint("He began to chew my muscles up.", "chew"))
        assertEquals("промурлыкал", hint("“Come back,” the man purred.", "purred"))
        assertNull(hint("The cat purred.", "purred"))
    }

    @Test fun streetAndBoxingAreDifferentSenses() {
        assertEquals("квартал", hint("Two blocks away.", "blocks"))
        assertEquals("квартал", hint("On Green Avenue, the blocks were quiet.", "blocks"))
        assertEquals("квартал", hint("He walked along the block.", "block"))
        assertEquals("городской квартал", hint("The city blocks were crowded.", "city"))
        assertEquals("отбить удар", hint("He tried to block the punch.", "block"))
        assertNull(hint("A block of ice.", "block"))
    }

    @Test fun moneyCuesDoNotOverrideFoodOrPiano() {
        assertEquals("деньги (разг.)", hint("Get the dough out of the bank.", "dough"))
        assertEquals("тысяч (о деньгах)", hint("Raise ten grand.", "grand"))
        assertNull(hint("She paid for pizza dough.", "dough"))
        assertNull(hint("The bank bought two grand pianos.", "grand"))
        assertNull(hint("I paid him. The dough rose.", "dough"))
    }
}
