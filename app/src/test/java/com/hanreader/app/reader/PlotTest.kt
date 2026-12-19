package com.hanreader.app.reader

import org.junit.Assert.*
import org.junit.Test

class PlotTest {
    private fun chapter(vararg blocks: ReaderBlock) = ChapterContent(0, "Title", blocks.toList(), 0L, 0)
    private fun text(raw: String, shown: String = raw) = ReaderBlock.Text(raw, false, emptyList(), shown)

    @Test fun usesDisplayedChapterAndRespectsBreaksEvenInShortBooks() {
        val title = ReaderBlock.Text("Title", true, emptyList())
        val picture = ReaderBlock.Image("picture")
        assertTrue(plotPassages(chapter(title, picture, text("  "))).isEmpty())
        val passages = plotPassages(chapter(title, text("车。", "車。"), text("第二句。"),
            picture, text("fin"), title, text("fin")))
        assertEquals(listOf("車。\n第二句。", "fin", "fin"), passages)
    }

    @Test fun longParagraphKeepsAllCharactersAndNeverSplitsSurrogatePair() {
        val original = "甲".repeat(419) + "𠀋" + "乙".repeat(2200) + "。"
        val pieces = plotPassages(chapter(text(original)))
        assertEquals(original, pieces.joinToString(""))
        assertTrue(pieces.all { it.length in 1..420 && !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })
    }

    @Test fun originalStoriesHaveDistinctReviewedReasonsAndKeys() {
        val keys = mapOf("zh-CN" to "IGFFIG", "en-US" to "GFIIFG", "es-ES" to "FGIGIF", "ja-JP" to "IFGGFI")
        val seen = mutableSetOf<String>()
        keys.forEach { (language, expected) ->
            val stories = PlotBank.forLanguage(language)
            assertEquals(2, stories.size)
            assertEquals(expected, stories.flatMap { it.claims }.joinToString("") { it.basis.name.take(1) })
            for (story in stories) {
                assertTrue(seen.add(story.text))
                assertEquals(PlotBasis.entries.toSet(), story.claims.map { it.basis }.toSet())
                story.claims.forEach {
                    assertTrue(seen.add(it.text))
                    assertTrue(it.explanation.isNotBlank() && it.explanation != it.text)
                }
            }
        }
        assertTrue(PlotBank.forLanguage("ru-RU").isEmpty())
    }
}
