package com.hanreader.app.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ScrollReadingTest {
    private fun paragraph(value: String) = ReaderBlock.Text(value, false, plainWikiText(value).tokens)

    @Test fun flingOnlyCountsThePreviouslyVisibleWords() {
        val blocks = listOf(paragraph("Old. New?"), paragraph("Two birds."), paragraph("Skipped."), paragraph("Now"))
        val shown = listOf(WikiVisibleSpan(0, 5, 9), WikiVisibleSpan(1, 0, 4))
        assertEquals(6, scrollCharsPassed(blocks, shown, block = 3, char = 0))
        assertEquals(3, scrollCharsPassed(blocks, shown, block = 1, char = 0))
        assertEquals(0, scrollCharsPassed(blocks, emptyList(), block = 3, char = 0))
    }

    @Test fun sameParagraphCountsOnlyTheWordsThatLeftTheScreenAndIgnoresBacktracking() {
        val blocks = listOf(paragraph("Before."), paragraph("One two, three."))
        val shown = listOf(WikiVisibleSpan(1, 4, 15))
        assertEquals(3, scrollCharsPassed(blocks, shown, block = 1, char = 9))
        assertEquals(0, scrollCharsPassed(blocks, shown, block = 1, char = 4))
        assertEquals(0, scrollCharsPassed(blocks, shown, block = 1, char = 0))
        assertEquals(0, scrollCharsPassed(blocks, shown, block = 0, char = 0))
    }

    @Test fun sourceAndDrawnPositionsAreSeparateAtLineBreaks() {
        val text = paragraph("One  two  ")
        assertEquals(3, text.sourceOffset(3))
        assertEquals(5, text.drawnOffset(3))
        assertEquals(7, text.drawnOffset(9))
        assertEquals(9, text.sourceOffset(Int.MAX_VALUE))
        assertEquals(0, text.sourceOffset(-1))
        assertEquals(0, ReaderBlock.Image("image").sourceOffset(25))
        assertEquals(0, paragraph("").sourceOffset(1))
        assertEquals(1, paragraph("A𠀀").sourceOffset(2))
    }
}
