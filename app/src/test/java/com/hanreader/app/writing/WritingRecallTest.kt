package com.hanreader.app.writing

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class WritingRecallTest {
    @Test fun unsupportedWordsAndMissingStrokeDataFallBackBeforeTheAttempt() = runBlocking {
        val requested = mutableListOf<String>()
        assertEquals(RecallData.Unavailable, loadRecallData("手-staff") { error("Not a Han word") })
        assertEquals(RecallData.Unavailable, loadRecallData("手杖") { char ->
            requested += char
            if (char == "手") HanziCharacterData(char, emptyList(), emptyList()) else null
        })
        assertEquals(listOf("手", "杖"), requested)
    }

    @Test fun japaneseWordsAreRecalledWithTheirKana() = runBlocking {
        val loaded = loadRecallData("食べる", { HanziCharacterData(it, emptyList(), emptyList()) }, WritingScript.JAPANESE)
        assertEquals(listOf("食", "べ", "る"), (loaded as RecallData.Ready).characters.map { it.character })
        assertEquals(RecallData.Unavailable, loadRecallData("食べる", { HanziCharacterData(it, emptyList(), emptyList()) }))
    }
}
