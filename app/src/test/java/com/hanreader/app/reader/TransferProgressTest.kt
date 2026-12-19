package com.hanreader.app.reader

import com.hanreader.app.Backup
import com.hanreader.app.BackupFormat
import com.hanreader.app.BackupFormatException
import com.hanreader.app.WordCard
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TransferProgressTest {
    private val day = TRANSFER_DAY
    private val initial = SenseProgress().enroll(day)
    private val done = initial.begin(2 * day)!!.answer(true, true, 0, true)

    @Test fun onlyIndependentSuccessUnlocksTheDelayedScene() {
        assertNull(initial.begin(2 * day - 1))
        assertEquals(9 * day, done.due)
        assertEquals(Round.DELAYED, done.round)
        val t = initial.begin(2 * day)!!
        for (wrong in listOf(t.answer(false, true, 0, true), t.answer(true, false, 0, true),
            t.answer(true, true, 0, false), t.answer(true, true, Aid.READING.bit, true))) {
            assertEquals(Round.PRACTICE, wrong.round)
            assertEquals(3 * day, wrong.due)
            assertEquals(0, wrong.independent)
        }
    }

    @Test fun openingWithoutAnswerCannotBeGradedAsANewSceneAfterRestart() {
        val opened = done.begin(9 * day)!!.state
        val progress = TransferProgress().update("zh-postpone", opened)
        val again = TransferProgress.decode(progress.encode(), "zh-CN")["zh-postpone"]
        assertEquals(done.attempts, again.attempts)
        assertFalse(again.begin(10 * day)!!.fresh)
        assertEquals(0, again.begin(10 * day)!!.answer(true, true, 0, true).firstDelayed)
    }

    @Test fun feedbackIsSplitByMeaningEventAndTypeOfHelp() {
        val t = done.begin(9 * day)!!
        val s = t.answer(false, true, Aid.TRANSLATION.bit or Aid.READING.bit, false)
        assertEquals(1, s.meanings)
        assertEquals(2, s.events)
        assertEquals(1, s.aided)
        assertEquals(1, s.readingHelp)
        assertEquals(1, s.phraseHelp)
        assertEquals(0, s.meaningHelp)
        assertEquals(3, s.firstDelayed)
        assertEquals(7 * day, s.firstGap)
        val independent = t.answer(true, true, 0, true)
        assertEquals(1, independent.firstDelayed)
        assertEquals(23 * day, independent.due)
        assertEquals(1, independent.begin(23 * day)!!.answer(false, false, 3, false).firstDelayed)
        assertEquals(2, t.answer(true, false, 0, true).firstDelayed)
    }

    @Test fun exactSavedSenseAndLanguageAreRequired() {
        val item = TransferBank.byId("zh-postpone")!!
        val c = WordCard(language = item.language, word = item.word, translation = item.meaning,
            reading = "", example = "", exampleTranslation = "")
        assertTrue(item.matches(c))
        assertTrue(item.matches(c.copy(translation = item.synonyms.first())))
        assertFalse(item.matches(c.copy(translation = "изменить")))
        assertFalse(item.matches(c.copy(language = "ja-JP")))
    }

    @Test fun archivePreservesAllSignalsAndRejectsForeignIdsOrInvalidCounts() {
        val data = TransferProgress(totals = PracticeTotals().listening(true, 3).retell(true, false, true).sequence(false))
            .update("zh-postpone", done.production(true))
        val serialized = JSONObject().put("zh-CN", data.encode()).toString()
        val b = Backup(1L, emptyList(), emptyList(), emptyList(), transferJson = serialized)
        val decoded = BackupFormat.decode(BackupFormat.encode(b))
        assertEquals(data, TransferProgress.decode(TransferStore.validate(decoded.transferJson!!).getValue("zh-CN"), "zh-CN"))
        assertFalse(serialized.contains("推迟"))
        assertNull(BackupFormat.decode(BackupFormat.encode(b.copy(transferJson = null))).transferJson)
        for (invalid in listOf(serialized.replace("zh-CN", "en-US"), serialized.replace("zh-postpone","unknown"),
            serialized.replace("[1,1,3", "[1,9,3"), "[]", "not-json")) {
            assertThrows(BackupFormatException::class.java) { TransferStore.validate(invalid) }
        }
    }

    @Test fun excerptsOmitRepetitionsAndRespectOrderInTheBook() {
        val text = listOf("He left his house.", "Once again!", "He turned around.", "Once again!", "He came back.")
        val ch = ChapterContent(1, "home", text.map { ReaderBlock.Text(it, false, emptyList()) }, 0, 0)
        val parts = orderedExcerpts(ch)
        assertEquals(listOf(text[0], text[2], text[4]), parts)
        for (i in 0..20) assertNotEquals(parts, shuffledExcerpts(parts,kotlin.random.Random(i)))
        assertTrue(orderedExcerpts(ch.copy(blocks = emptyList())).isEmpty())
    }
}
