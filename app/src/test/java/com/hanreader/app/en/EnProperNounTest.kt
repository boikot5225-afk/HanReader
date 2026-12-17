package com.hanreader.app.en

import org.junit.Assert.*
import org.junit.Test

class EnProperNounTest {
    @Test fun duplicatedNounEntriesDoNotTurnNamesIntoStudyWords() {
        val engine = EnEngineTest.engine
        for (name in listOf("Velma", "Malloy", "Marlowe")) {
            assertTrue(name, engine.isName(name))
            assertFalse(name, engine.studyable(name))
        }
        for (word in listOf("I", "Abby", "rose", "may", "will")) {
            assertFalse(word, engine.isName(word))
        }
    }
}
