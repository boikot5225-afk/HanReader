package com.hanreader.app.en

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class EnglishFrameTest {
    private fun hint(s: String, word: String): String? {
        val engine = EnBookContextAuditTest.engine
        val tokens = engine.chapter(listOf(s), TextOptions())(s).tokens
        return engine.glossShort(tokens.first { it.text == word })
    }

    @Test fun visualAndStatisticalFiguresStayDistinct() {
        assertEquals("тёмный силуэт", hint("A tall dark figure appeared.", "dark"))
        assertNotEquals("тёмный силуэт", hint("The dark figure of crime is unknown.", "dark"))
    }

    @Test fun namesAreLocalAndDoNotHideOrdinaryUses() {
        val engine = EnBookContextAuditTest.engine
        fun names(text: String): List<String> {
            val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
            return engine.sureNames(tokens).map { tokens[it.first].text }
        }
        assertEquals(listOf("Randy", "Starr"), names("Randy Starr smiled."))
        assertEquals(listOf("Wilde"), names("I called Mr. Wilde."))
        assertEquals(listOf("Carmen’s"), names("Carmen’s gun was here."))
        assertTrue(names("I will open the door in May.").isEmpty())
    }

    @Test fun onlySupportedExpressionsGetNewHints() {
        assertEquals("макушка", hint("Touch the top of your head.", "top"))
        assertNotEquals("макушка", hint("Off the top of my head, no.", "top"))
        assertEquals("вернуться", hint("She went back into the house.", "went"))
        assertEquals("если бы не…", hint("If it weren't for you!", "for"))
        assertEquals("соединить со стойкой регистрации", hint("Hold on. I'll give you the desk.", "give"))
        assertNotEquals("соединить со стойкой регистрации", hint("I'll give you the desk.", "give"))
    }
}
