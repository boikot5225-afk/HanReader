package com.hanreader.app.en

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class NarrativeContextTest {
    private fun hint(sentence: String, target: String): String? {
        val engine = EnBookContextAuditTest.engine
        val tokens = engine.chapter(listOf(sentence), TextOptions())(sentence).tokens
        assertEquals(sentence, tokens.joinToString("") { it.text })
        return tokens.first { it.text == target }.contextMeaning
    }

    @Test fun timeMotionsAndFixedExpressions() {
        assertEquals("двадцать", hint("Twenty minutes’ rest.", "Twenty"))
        assertEquals("самолёты", hint("They downed two enemy planes.", "planes"))
        assertEquals("быть уволенным", hint("I might get fired and need a new job.", "fired"))
        assertEquals("резкий толчок", hint("The lift stopped with a jar.", "jar"))
        assertEquals("нащупать", hint("I felt for the light switch.", "felt"))
        assertEquals("вовсю", hint("The party was going full blast.", "blast"))
        assertEquals("рассчитывать на", hint("She was figuring on a promotion.", "figuring"))
        assertEquals("чутьё, догадка", hint("Follow your hunch.", "hunch"))
    }

    @Test fun descriptionsAndMoney() {
        assertEquals("голова", hint("He turned his head.", "head"))
        assertEquals("глубоко вдохнуть", hint("I drew a deep breath.", "drew"))
        assertEquals("этаж", hint("On the fifth floor.", "floor"))
        assertEquals("оттенок", hint("Try a darker shade.", "shade"))
        assertEquals("тип, парень (разг.)", hint("An odd bird in a black suit.", "bird"))
        assertEquals("заведение (разг.)", hint("He spent his cash in a joint.", "joint"))
        assertEquals("плед", hint("She threw the rug over him.", "rug"))
        assertEquals("долларов (разг.)", hint("Five bucks!", "bucks"))
    }

    @Test fun literalUsesAndOtherClausesRemainIntact() {
        assertNotEquals("нащупать", hint("I felt for the grieving family.", "felt"))
        assertNotEquals("быть уволенным", hint("They got fired at.", "fired"))
        assertNotEquals("этаж", hint("They washed the floor.", "floor"))
        assertNotEquals("резкий толчок", hint("He sat down with a jar of honey.", "jar"))
        assertNotEquals("долларов (разг.)", hint("We saw three bucks in the forest.", "bucks"))
        assertNotEquals("заведение (разг.)", hint("He put money in a joint account.", "joint"))
        assertNotEquals("глубоко вдохнуть", hint("Draw a deep\nbreath.", "Draw"))
        assertEquals("промурлыкала", hint("“Please,” she purred.", "purred"))
        assertEquals("сказать мягким голосом", hint("“Hello,” Alex purred.", "purred"))
    }
}
