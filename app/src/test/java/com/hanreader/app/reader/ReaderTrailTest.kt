package com.hanreader.app.reader

import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Test

class ReaderTrailTest {
    private val saved = ReaderReturnPoint(1, 5, 150)

    @Test fun visibleAnchorPrefersPreciseMatchAndRejectsOutdatedPosition() {
        val lines = listOf(WikiVisibleSpan(4, 300, 320), WikiVisibleSpan(5, 0, 151))
        assertEquals(saved, visibleAnchor(saved, 1, lines))
        assertEquals(ReaderReturnPoint(1, 4, 300), visibleAnchor(saved.copy(charOffset = 151), 1, lines))
        assertEquals(ReaderReturnPoint(2, 4, 300), visibleAnchor(saved, 2, lines))
        assertEquals(saved, visibleAnchor(saved, 1, emptyList()))
        assertEquals(ReaderReturnPoint(2, 0, 0), visibleAnchor(saved, 2, emptyList()))
    }

    @Test fun trailKeepsLastEightDistinctStepsAndIgnoresNoOp() {
        val path = (1..12).fold(emptyList<ReaderReturnPoint>()) { result, index ->
            result.beforeJump(saved.copy(block = index))
        }
        assertEquals((5..12).toList(), path.map { it.block })
        assertEquals(path, path.beforeJump(path.last()))
        assertEquals(path, path.beforeJump(saved, saved))
        assertEquals(11, path.dropLast(1).last().block)
    }

    @Test fun sceneIncludesOnlyVisibleNamesAndSpatialPhrases() {
        val text = "Abe sat next to Kim. Ella left."
        val tokens = listOf("Abe", "Kim", "Ella").map {
            val pos = text.indexOf(it)
            RToken(it, "", TokenKind.HAN, pos, pos + it.length, false)
        }
        val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
        val scene = readingScene(chapter, listOf(WikiVisibleSpan(0, 0, 20)), setOf("Kim", "Abe", "Ella"))
        assertEquals("Abe sat next to Kim.", scene.fragment)
        assertEquals(listOf("Abe", "Kim"), scene.names)
        assertEquals(listOf("next to"), scene.cues)
        assertEquals("", readingScene(chapter, emptyList(), setOf("Kim")).fragment)
        val rest = readingScene(chapter, listOf(WikiVisibleSpan(0, 17, 35)), setOf("Kim"))
        assertTrue(rest.names.isEmpty())
        assertTrue(rest.cues.isEmpty())
    }

    @Test fun sceneHandlesCjkAndStopsBeforeSurrogateBoundary() {
        val part = "左邊の前 detrás de ".padEnd(599, ' ') + "🏠"
        val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(part, false, emptyList())), 0, part.length)
        val scene = readingScene(chapter, listOf(WikiVisibleSpan(0, 0, part.length)), emptySet())
        assertEquals(listOf("左邊", "の前", "detrás de"), scene.cues)
        assertEquals("左邊の前 detrás de", scene.fragment)
    }

    @Test fun uniqueBookmarkExcerptSurvivesReflowButAmbiguousTextFallsBackToParagraph() {
        val text = "Intro. ".repeat(70) + "Heading\nUnique. 🏠"
        val block = ReaderBlock.Text(text, false, emptyList())
        val pos = text.indexOf("Heading")
        assertEquals(pos, block.bookmarkOffset(bookmarkExcerpt(text, pos)))
        assertEquals(0, block.bookmarkOffset(bookmarkExcerpt(text, 0)))
        assertEquals(0, block.bookmarkOffset("Intro."))
        assertEquals(0, block.bookmarkOffset("Revised chapter"))
        assertEquals(59, bookmarkExcerpt("x".repeat(59) + "🏠", 0).length)
    }
}
