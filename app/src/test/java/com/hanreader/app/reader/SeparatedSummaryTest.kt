package com.hanreader.app.reader

import com.hanreader.app.en.EnBookContextAuditTest
import com.hanreader.app.epub.TxtBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeparatedSummaryTest {
    private val engine = EnBookContextAuditTest.engine

    private fun chapter(text: String) = ChapterBuilder.build(TxtBook(text.toByteArray(), "test"), 0, engine)

    @Test fun separatedVerbIncludesItsParticleAndLeavesTheObjectIndependent() {
        val text = "She took the map and spread it out flat."
        val chapter = chapter(text)
        val items = ChapterSummary.items(chapter, engine, glossFor = null, repeats = 3,
            isKnown = { _, _ -> false }, skip = { _, _ -> false }, tapped = emptySet())
        val phrase = items.single { it.key == "spread out" }
        assertTrue(phrase.phrase)
        assertEquals("spread it out", phrase.shown)
        val place = phrase.places.single()
        assertEquals(text.indexOf(" flat"), place.end)
        assertFalse(items.any { it.key == "out" })

        val pronoun = items.single { it.key == "it" }
        assertFalse(pronoun.phrase)
        assertEquals("it", pronoun.shown)
        assertEquals(text.indexOf(" out"), pronoun.places.single().end)

        val meanings = ChapterMeanings(1L, chapter, engine, emptyMap(), emptyList())
        val group = meanings.groups(phrase.places).single()
        assertEquals(text.indexOf("spread"), group.start)
        assertEquals(place.end, group.end)
        assertEquals(MeaningSource.CONTEXT, group.source)
        assertEquals("разложить, расправить", group.meaning)
    }

    @Test fun bookMeaningReplacesAnExistingContextualHint() {
        val chapter = chapter("I’d expect rain.")
        val block = chapter.blocks.filterIsInstance<ReaderBlock.Text>().single()
        val word = block.tokens.first()
        assertEquals("я бы (I would)", word.contextMeaning)
        val hints = mutableMapOf(word.glossKey to requireNotNull(word.contextMeaning))
        val book = mapOf(ContextMeanings.keyOf(word, engine) to "я бы")
        ContextMeanings.addTo(hints, chapter, emptyMap(), book, engine, setOf(word.text))
        assertEquals("я бы", hints[word.glossKey])
        assertEquals("я бы", glossOf(hints, word))
    }
}
