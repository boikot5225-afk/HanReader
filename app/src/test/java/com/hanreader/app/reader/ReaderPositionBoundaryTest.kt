package com.hanreader.app.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** A long paragraph immediately followed by a full-page plate and another paragraph. */
class ReaderPositionBoundaryTest {
    private fun text(block: Int, start: Int, lines: IntRange) =
        Page(listOf(PageItem.Lines(block, lines, false)), block, chars = 40, firstChar = start)

    private val pages = listOf(
        Page(listOf(PageItem.Banner), firstBlock = 0, chars = 0),
        text(0, 0, 0..2),
        text(0, 40, 3..5),
        Page(listOf(PageItem.Image(1, 320f, false)), firstBlock = 1, chars = 0),
        text(2, 0, 0..2)
    )

    @Test fun exactBoundaryBelongsToTheContinuationAndImagesAreValidAnchors() {
        assertEquals(1, Paginator.pageFor(pages, 0, 0))
        assertEquals(1, Paginator.pageFor(pages, 0, 39))
        assertEquals(2, Paginator.pageFor(pages, 0, 40))
        assertEquals(2, Paginator.pageFor(pages, 0, 79))
        assertEquals(3, Paginator.pageFor(pages, 1, 0))
        assertEquals(4, Paginator.pageFor(pages, 2, 0))
    }

    @Test fun speechOnlyFollowsTheSameSentenceAcrossTheBreak() {
        val sentence = Spoken(0, 0, 30, 49, "A sentence in prose")
        assertEquals(40, Paginator.nextSpeechPageStart(pages, sentence))
        assertEquals(null, Paginator.nextSpeechPageStart(pages, sentence.copy(end = 40)))
        assertEquals(null, Paginator.nextSpeechPageStart(pages, sentence.copy(start = 40)))
    }
}
