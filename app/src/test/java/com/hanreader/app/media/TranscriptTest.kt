package com.hanreader.app.media

import com.hanreader.app.reader.Page
import com.hanreader.app.reader.PageItem
import com.hanreader.app.reader.Paginator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TranscriptTest {
    private val ja = "。！？!?…\n"
    private val en = ".!?…;\n"

    @Test fun japaneseCharactersAlignAndSplitIntoSentences() {
        // As MAI-Transcribe returns Japanese: one character per word, 。 as a word without duration.
        val text = "今日は雨です。明日は晴れ。"
        var t = 0L
        val words = text.map { c ->
            val w = if (c == '。') TimedWord("。", t, t) else TimedWord(c.toString(), t, t + 200)
            if (c != '。') t += 200
            w
        }
        val paragraphs = Transcript.paragraphs(text, words, ja)
        assertEquals(1, paragraphs.size)
        val p = paragraphs[0]
        assertEquals(text, p.text)
        assertEquals(listOf(0 to 7, 7 to 13), p.sentences.map { it.start to it.end })
        assertEquals(0L, p.sentences[0].t0)
        assertEquals(1200L, p.sentences[0].t1)
        assertEquals(1200L, p.sentences[1].t0)
        // 。 is not highlighted as a word.
        assertEquals(11, p.words.size)
    }

    @Test fun englishWordsWithPunctuationAndLongPauseMakeParagraphs() {
        val text = "She opened the door. It was dark.  Then   she left."
        val words = listOf(
            TimedWord("She", 0, 200), TimedWord("opened", 200, 500), TimedWord("the", 500, 600), TimedWord("door.", 600, 900),
            TimedWord("It", 1000, 1100), TimedWord("was", 1100, 1300), TimedWord("dark.", 1300, 1700),
            TimedWord("Then", 5000, 5200), TimedWord("she", 5200, 5400), TimedWord("left!", 5400, 5800)
        )
        val paragraphs = Transcript.paragraphs(text, words, en)
        assertEquals(listOf("She opened the door. It was dark.", "Then she left."), paragraphs.map { it.text })
        // "left!" in the words, "left." in the text: the letters still find their place.
        val last = paragraphs[1].words.last()
        assertEquals("left", paragraphs[1].text.substring(last.start, last.end))
        assertEquals(5000L, paragraphs[1].sentences[0].t0)
    }

    @Test fun sentenceWithoutWordsTakesTimeBetweenNeighbours() {
        val text = "Uno. ¿Qué? Dos."
        val words = listOf(TimedWord("Uno.", 0, 500), TimedWord("Dos.", 2000, 2400))
        val s = Transcript.paragraphs(text, words, en).flatMap { it.sentences }
        assertEquals(3, s.size)
        assertEquals(500L, s[1].t0)
        assertEquals(2000L, s[1].t1)
    }

    @Test fun cutsFallOnTheQuietestMomentNearTheTarget() {
        val levels = FloatArray(10_000) { 1f }
        for (f in 3100..3110) levels[f] = 0f
        for (f in 6200..6210) levels[f] = 0f
        val cuts = MediaChunks.cuts(levels)
        assertEquals(2, cuts.size)
        assertTrue(cuts[0] in 3100..3110)
        assertTrue(cuts[1] in 6200..6210)
        assertTrue(MediaChunks.cuts(FloatArray(3500)).isEmpty())
    }

    @Test fun bookKeepsTimingsAndTimelineFindsSentences() {
        val paragraphs = Transcript.paragraphs("A b. C d.", listOf(
            TimedWord("A", 0, 100), TimedWord("b.", 100, 300), TimedWord("C", 2000, 2100), TimedWord("d.", 2100, 2500)), en)
        assertEquals(2, paragraphs.size)
        val book = MediaBook("Test", "en", "content://x/1", true, 3000, Transcript.chapters(paragraphs),
            originalTranscript = "0:00\nA bee. C d.")
        val file = File.createTempFile("media", ".epub")
        try {
            book.write(file)
            val read = MediaBook.read(file)
            assertEquals(book, read)
            val tl = MediaTimeline(read)
            assertEquals(1, tl.sentenceAt(2050))
            assertEquals(0, tl.sentenceAt(1500))
            val word = tl.wordAt(1, 2050)!!
            assertEquals("C", read.chapters[0].paragraphs[1].text.substring(word.start, word.end))
            assertNull(tl.wordAt(0, 1500))
            assertEquals(1, tl.sentenceFor(0, 1, 0))
        } finally { file.delete() }
        assertTrue(MediaBook.isMedia(MediaBook.newFileName()))
    }

    @Test fun mediaFollowsAWordOntoTheNextPageBeforeTheSentenceEnds() {
        val text = "2000年11月，一具无头尸体在森林中被发现。"
        val paragraphs = Transcript.paragraphs(text, listOf(
            TimedWord("2000年11", 0, 400), TimedWord("月", 400, 600), TimedWord("森林", 1800, 2000)), "。")
        val timeline = MediaTimeline(MediaBook("Test", "zh-CN", "content://x/1", true, 3000, Transcript.chapters(paragraphs)))
        val pageStart = text.indexOf('月')
        val pages = listOf(Page(listOf(PageItem.Lines(0, 0..0, false)), 0, pageStart),
            Page(listOf(PageItem.Lines(0, 1..1, false)), 0, text.length - pageStart, firstChar = pageStart))

        assertEquals(0, timeline.sentenceAt(1300))
        assertEquals(0, Paginator.pageFor(pages, 0, timeline.followOffset(0, 399)!!))
        assertEquals(1, Paginator.pageFor(pages, 0, timeline.followOffset(0, 400)!!))
        assertNull(timeline.wordAt(0, 1300))
        assertEquals(1, Paginator.pageFor(pages, 0, timeline.followOffset(0, 1300)!!))
        assertEquals(0, Paginator.pageFor(pages, 0, timeline.followOffset(0, 100)!!))
    }

    @Test fun parsesVerboseJson() {
        val r = OpenRouterTranscriber.parse("""{"text":"何も","segments":[{"words":[{"word":"何","start":0.5,"end":0.7},{"word":"も","start":0.7,"end":0.9}]}],"usage":{"seconds":3,"cost":0.0002}}""")
        assertEquals("何も", r.text)
        assertEquals(listOf(TimedWord("何", 500, 700), TimedWord("も", 700, 900)), r.words)
        assertEquals(0.0002, r.cost!!, 1e-9)
    }

    @Test fun errorReasonTakesMessageAndProviderText() {
        assertEquals("Provider returned error — region not supported",
            OpenRouterTranscriber.reasonOf("""{"error":{"code":403,"message":"Provider returned error","metadata":{"raw":"region not supported"}}}"""))
        assertEquals("Forbidden", OpenRouterTranscriber.reasonOf("Forbidden"))
    }

    @Test fun adtsHeaderDescribesMonoSixteenKilohertzLc() {
        val h = MediaAudio.adts(100)
        assertEquals(0xFF, h[0].toInt() and 0xFF)
        assertEquals(0xF1, h[1].toInt() and 0xFF)
        val len = ((h[3].toInt() and 3) shl 11) or ((h[4].toInt() and 0xFF) shl 3) or ((h[5].toInt() and 0xFF) shr 5)
        assertEquals(107, len)
        assertEquals(8, (h[2].toInt() shr 2) and 0xF)
    }
}
