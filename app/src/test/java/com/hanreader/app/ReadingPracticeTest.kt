package com.hanreader.app

import com.hanreader.app.ai.*
import com.hanreader.app.reader.WordFamiliarity
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ReadingPracticeTest {
    private val word = WordCard(1, "zh-CN", "出示", "chūshì", "предъявлять", "秘密", "секрет", introducedAt = 1)
    private val reading = ReviewMode.RECOGNITION.name
    private fun answer(hour: Int, ok: Boolean = true) = CardAnswer(1L + hour * 3600000L, reading, ok)

    @Test fun onlyOneLatestIndependentCheckPerCardInEachWindow() {
        val history = listOf(answer(936), answer(216, false), answer(48), answer(24, false), answer(0))
        val rows = ReadingPractice.retention(listOf(history, listOf(answer(24), answer(0)),
            listOf(answer(48, false), answer(24), answer(0)), listOf(answer(24).copy(hints = 1), answer(0))))
        assertEquals(Retention(1, 1, 4), rows[0])
        assertEquals(Retention(7, 0, 1), rows[1])
        assertEquals(Retention(30, 0, 0), rows[2])
        assertEquals("Нет проверок", rows[2].label)
    }

    @Test fun noDataIsNotFailureAndKnownIsNotATest() {
        val rows = ReadingPractice.retention(listOf(listOf(answer(24).copy(known = true), answer(0)),
            listOf(answer(24), answer(0).copy(known = true)), listOf(answer(15), answer(0)),
            listOf(answer(720), answer(0)), listOf(answer(169), answer(0))))
        assertEquals(listOf(0, 1, 1), rows.map { it.total })
        assertEquals("100% · 1 из 1", rows.last().label)
    }

    @Test fun listeningDoesNotChangeDelayedReadingResultAndReadingDoesNotCountAsRecall() {
        val data = listOf(answer(0), answer(12, false).copy(skill = "Listening"), answer(24))
            .fold("") { json, result -> CardHistory.add(json, result) }
        val counts = WordFamiliarity(word.word, 20, 1, 15, 2)
        val plan = ReadingPractice.plan(listOf(word.copy(practiceResults = data)), listOf(counts), emptyList())
        assertEquals(listOf(counts), plan.counts(word))
        assertEquals(Retention(1, 1, 1), plan.retention.first())
    }

    @Test fun weakAndRareWordsComeFirstAndOnlySelectedDataIsSent() {
        val learned = word.copy(id = 2, word = "证件", successfulReviews = 4)
        val weak = word.copy(id = 3, word = "所", translation = "грамматическая частица",
            practiceResults = CardHistory.add("", answer(3, false)))
        val rare = word.copy(id = 4, word = "走")
        val plan = ReadingPractice.plan(listOf(word, learned, weak, rare),
            listOf(WordFamiliarity(word.word, 8, 2, 5, 2)), emptyList())
        assertEquals(listOf(weak, rare, word, learned), plan.cards)
        val spec = TextSpec(word.language, "HSK 3", TextGenre.STORY, TextLength.SHORT, "",
            plan.story(listOf(weak, word)))
        val payload = GeneratedText.payload(spec)
        assertEquals(weak.translation, payload.getJSONArray("targets").getJSONObject(0).getString("meaning"))
        assertEquals("证件", payload.getJSONArray("familiar").getString(0))
        for (secret in listOf("秘密", "секрет", "answers", "走")) assertFalse(payload.toString().contains(secret))
        val chapter = GeneratedChapter("所", listOf("请出示证件。"), "标题")
        assertFalse(GeneratedText.payload(spec, chapter, 2).has("targets"))
        assertFalse(GeneratedText.payload(spec.copy(practice = null)).has("familiar"))
        fun parse(c: GeneratedChapter) = GeneratedText.parse(AiReply(GeneratedText.writeChapter(c).toString(), 45, true), spec)
        assertThrows(AiFailure::class.java) { parse(chapter) }
        val ok = chapter.copy(paragraphs = listOf("请出示你所说的证件。"))
        assertEquals(ok, parse(ok))
    }

    @Test fun latinSubstringsCannotSatisfyATarget() {
        val spec = TextSpec("es-ES", "A1", TextGenre.STORY, TextLength.SHORT, "",
            StoryWords(listOf("sol" to "солнце"), emptyList()))
        val chapter = GeneratedChapter("Sol", listOf("Estoy solo."), "sol")
        assertThrows(AiFailure::class.java) {
            GeneratedText.parse(AiReply(GeneratedText.writeChapter(chapter).toString(), 20, true), spec)
        }
    }
}
