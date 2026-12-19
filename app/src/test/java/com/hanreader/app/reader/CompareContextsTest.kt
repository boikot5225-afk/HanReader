package com.hanreader.app.reader

import com.hanreader.app.StudyEncounter
import org.junit.Assert.*
import org.junit.Test

class CompareContextsTest {
    private fun row(text: String, source: String, lang: String = "en-US", key: String = "bank", meaning: String? = null) =
        StudyEncounter(WordEncounter(source, "f", lang, "bank", "bank", text.indexOf("bank"), text.indexOf("bank") + 4,
            1, lookups = 1, lookupWord = key, lookupMeaning = meaning), source, "", source, 0, text)

    @Test fun aSecondSourceIsPreferredAndWrongLanguageAndUnrelatedLookupsAreExcluded() {
        val one = row("The bank opened at noon.", "A", meaning = "банк")
        val two = row("The bank was closed.", "A")
        val three = row("They walked along the bank.", "B", key = "bank account", meaning = "счёт")
        val other = row("The bank was busy.", "C", lang = "es-ES")
        val pair = contextPairs("en-US", listOf("bank"), listOf(one, two, other, three)).single()
        assertEquals(three.text, pair.left.text)
        assertNull(pair.left.meaning)
        assertEquals("банк", pair.right.meaning)
        assertEquals(one.text, pair.right.text)
    }

    @Test fun whitespaceCopiesCannotCreateANewContext() {
        val same = listOf(row("A bank opens.", "A"), row("A  bank opens.", "B"))
        assertTrue(contextPairs("en-US", listOf("bank"), same).isEmpty())
    }
}
