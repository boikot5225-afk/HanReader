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

    @Test fun articlesAfterPronounsAndCopulas() {
        for (text in listOf("She asked me a question.", "It was a clock.", "This is a map."))
            assertEquals("a/article", prepare(text).first { it.text == "a" }.pinyin)
    }

    @Test fun haveVariesBetweenPerfectActivityAndPossession() {
        assertEquals("вспомогательный глагол перфекта", hint("The gate had been repaired.", "had"))
        assertEquals("вздремнуть (have a nap)", hint("He had a short nap.", "had"))
        assertNull(hint("He had a short pencil.", "had"))
        assertNull(hint("She has her reasons.", "has"))
        assertNull(hint("They had. Been there before?", "had"))
    }

    @Test fun shortContractionsKeepTheirExpansionAndUseTheFollowingVerb() {
        fun first(text: String) = engine.glossShort(prepare(text).first())
        assertEquals("я бы (I would)", first("I’d expect rain."))
        assertEquals("я (I will)", first("I'll wait."))
        assertEquals("не (will not)", engine.glossShort(prepare("We won’t wait.").first { it.text == "won’t" }))
        assertEquals("вспомогательный глагол перфекта", first("I’ve already investigated the scene."))
        assertNull(hint("I've a ticket.", "I've"))
    }

    @Test fun articleAndContractionFallbacksKeepContrasts() {
        fun first(text: String) = engine.glossShort(prepare(text).first())
        for (text in listOf("A clock ticked.", "An apple fell."))
            assertEquals("неопределённый артикль", first(text))
        assertEquals("лучше бы (had better)", first("I’d better eat."))
        assertEquals("лучше бы (had better)", first("You'd better not leave."))
        assertEquals("я (I had)", first("I'd written a note."))
        assertEquals("он (he had)", first("He’d already been there."))
        assertEquals("я (I had)", first("I’d just assumed that."))
        assertEquals("она (she had)", first("She’d never forgotten it."))
        assertEquals("я бы (I would)", first("I’d just leave."))
        assertNull(hint("I'd read.", "I'd"))
        assertNull(hint("I'd better my score.", "I'd"))
        val text = "How’d you find it?"
        val tokens = prepare(text)
        val card = engine.cardAnalyses(tokens, text, 0, 0).first().entry
        assertTrue(card.en.containsAll(listOf("how did", "how would")))
        assertTrue(first(text)!!.contains("how did"))
        assertNull(hint("I've got a bike.", "I've"))
        assertNull(hint("We've got to the station.", "We've"))
        assertEquals("нужно (have got to)", first("You've got to leave."))
    }

    @Test fun slangNeedsAWeaponAndNoEvidenceOfHeating() {
        assertEquals("убрать пистолет", hint("He lowered the pistol and put his heater away.", "put"))
        assertEquals("убрать пистолет", hint("I saw the gun. Put the heater up!", "Put"))
        for (text in listOf("Put the heater up.", "Put the heater up before we leave.",
            "She drew her pistol.\nPut the heater up.", "He had a gun. Put the heater up two degrees.",
            "Put the heater up against the wall by the gun.", "Put the heater away with the heat gun."))
            assertNull(text, hint(text, "Put"))
    }

    @Test fun spreadPaperKeepsTheObjectIndependent() {
        val text = "She took the map and spread it out flat."
        val tokens = prepare(text)
        val head = tokens.indexOfFirst { it.text == "spread" }
        val end = tokens.indexOfFirst { it.text == "out" }
        assertEquals("разложить, расправить", engine.glossShort(tokens[head]))
        assertEquals(head..end, engine.phraseAt(tokens, text, end))
        assertNull(engine.phraseAt(tokens, text, head + 2))
        assertNull(engine.glossShort(tokens[end]))
        for ((a, b) in listOf(head to head, end to end, head to end)) {
            val entry = engine.cardAnalyses(tokens, text, a, b).first().entry
            assertTrue(entry.isVerb)
            assertEquals("spread out", entry.lemma)
            assertEquals(engine.glossShort(tokens[head]), engine.senses(entry).first())
        }
        assertNull(hint("They spread it out over three years.", "spread"))
        assertNull(hint("We took the map. Spread it out.", "Spread"))
        assertNull(hint("She saw the map and spread it\nout.", "spread"))
    }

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
