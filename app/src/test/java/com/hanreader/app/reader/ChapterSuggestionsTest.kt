package com.hanreader.app.reader

import com.hanreader.app.BookWord
import com.hanreader.app.en.EnEngineTest
import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class ChapterSuggestionsTest {
    private val engine = EnEngineTest.engine

    private fun prepare(
        text: String, known: Set<String> = emptySet(), saved: Set<String> = emptySet(),
        ignored: Set<String> = emptySet(), lookups: Map<String, Int> = emptyMap()
    ): List<StudySuggestion> {
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        val ch = ChapterContent(0, "One", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
        val meanings = ChapterMeanings(1, ch, engine, emptyMap(), emptyList())
        val index = mapOf("teacher" to BookWord(1, "teacher", 9, 0))
        return Recommendations.prepare(ch, known, saved, ignored, index, engine,
            LevelMark(HskSystem.HSK3, 1), lookups, meanings)
    }

    @Test fun separatedVerbHasOneRecommendationAndKeepsItsWholeExample() {
        val text = "She looked it up."
        val suggestions = prepare(text, lookups = mapOf("look up" to 3))
        val phrase = SuggestionFocus.EXPRESSIONS.select(suggestions).single()
        assertEquals("look up", phrase.candidate.word)
        val place = phrase.candidate.meanings.first()
        assertEquals("looked it up", text.substring(place.start, place.end))
        assertTrue(phrase.difficult)
        assertFalse(suggestions.any { it.candidate.word in setOf("look", "up") })
        assertTrue(prepare(text, saved = setOf("look up")).none { it.expression })
        assertTrue(prepare(text, ignored = setOf("look up")).none { it.expression })
    }

    @Test fun repeatedLookupsAndExplicitUnknownAreDistinctFromMereFrequency() {
        val text = "A teacher and teachers. A teacher is here."
        val frequent = prepare(text, lookups = mapOf("teacher" to 1))
        val teacher = frequent.first { it.candidate.word == "teacher" }
        assertEquals(3, teacher.candidate.count)
        assertFalse(teacher.difficult)
        assertTrue("9" in teacher.reason)
        val assisted = prepare(text, lookups = mapOf("teacher" to 2))
        assertEquals("teacher", SuggestionFocus.DIFFICULT.select(assisted).single().candidate.word)
        val marked = prepare(text, KnownWords(emptySet(), setOf("teacher")))
        assertTrue(marked.any { it.difficult && it.candidate.word == "teacher" })
        assertTrue(prepare(text, setOf("teacher"), lookups = mapOf("teacher" to 5))
            .none { it.candidate.word == "teacher" })
    }

    @Test fun oneLocationIsNotRepeatedAndBonusIsBounded() {
        fun score(n: Int) = Recommendations.priorityScore(2, 1, 3, 2, false, n, false)
        assertEquals(score(0), score(1), 0.00001)
        assertTrue(score(2) > score(1))
        assertEquals(score(12), score(1000), 0.00001)
    }
}
