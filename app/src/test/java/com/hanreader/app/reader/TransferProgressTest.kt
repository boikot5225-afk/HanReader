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
        assertEquals(0, initial.begin(2 * day)!!.state.skippedDelayed)
        assertEquals(0, done.skippedDelayed)
        val opened = done.begin(9 * day)!!.state
        val progress = TransferProgress().update("zh-postpone", opened)
        val again = TransferProgress.decode(progress.encode(), "zh-CN")["zh-postpone"]
        assertEquals(done.attempts, again.attempts)
        assertEquals(1, again.skippedDelayed)
        val retry = again.begin(10 * day)!!
        assertFalse(retry.fresh)
        val answered = retry.answer(true, true, 0, true)
        assertEquals(0, answered.firstDelayed)
        assertEquals(1, answered.skippedDelayed)
        assertEquals(1, answered.begin(answered.due)!!.answer(false, false, 0, false).skippedDelayed)
        assertEquals(0, done.begin(9 * day)!!.answer(false, false, 0, false).skippedDelayed)
        assertEquals(0, done.begin(9 * day)!!.answer(true, true, Aid.READING.bit, true).skippedDelayed)
    }

    @Test fun recallBeforeOptionsIsIndependentOfTheSelectedAnswersAndExcludesHelp() {
        val wrong = initial.begin(2 * day)!!.answer(false, true, 0, true)
        assertEquals(1, wrong.recalledAlone)
        assertEquals(1, wrong.recallTrials)
        assertEquals(0, wrong.independent)
        val guessed = wrong.begin(wrong.due)!!.answer(true, true, 0, false)
        val helped = guessed.begin(guessed.due)!!.answer(true, true, Aid.MEANING.bit, true)
        assertEquals(1, helped.recalledAlone)
        assertEquals(2, helped.recallTrials)
        assertEquals(3, helped.attempts)
        assertEquals(0, helped.independent)
    }

    @Test fun phraseBeforeTheExampleTracksMeaningAndTargetSeparately() {
        val targetOnly = done.phraseAttempt(communicated = false, target = true)
        assertEquals(0, targetOnly.expressed)
        assertEquals(1, targetOnly.usedTarget)
        val paraphrase = targetOnly.phraseAttempt(communicated = true, target = false)
        assertEquals(2, paraphrase.independentPhrases)
        assertEquals(1, paraphrase.expressed)
        assertEquals(1, paraphrase.usedTarget)
        assertEquals(0, paraphrase.produced)
        assertEquals(0, paraphrase.used)
        assertEquals(paraphrase.copy(produced = 1, used = 1), paraphrase.production(true))
        assertEquals(done.round, paraphrase.round)
        assertEquals(done.due, paraphrase.due)
    }

    @Test fun oldProgressRemainsCompactAndDoesNotInventRecallOrPhraseAttempts() {
        val legacy = "[2,777600000,0,1,1,1,1,1,1,0,0,0,0,172800000,1,1,0,0,0]"
        val json = """{"v":1,"items":{"zh-postpone":$legacy},"totals":[0,0,0,0,0,0,0,0,0]}"""
        val old = TransferProgress.decode(json, "zh-CN")["zh-postpone"]
        assertEquals(legacy, old.array().toString())
        assertEquals(0, old.recallTrials)
        assertEquals(0, old.independentPhrases)
        val now = old.begin(old.due)!!.answer(false, true, 0, false)
        assertEquals(1, now.independent)
        assertEquals(0, now.recalledAlone)
        assertEquals(1, now.recallTrials)
        assertEquals(2, now.unassisted)
        assertEquals(25, now.array().length())
        val saved = TransferProgress().update("zh-postpone", now)
        assertEquals(saved, TransferProgress.decode(saved.encode(), "zh-CN"))
    }

    @Test fun productionWaitsForTheWeekAndForAFullDayAfterEitherExposure() {
        assertFalse(done.canExpress(20 * day))
        val reviewed = done.begin(9 * day)!!.answer(true, true, 0, true)
        assertFalse(reviewed.canExpress(10 * day - 1))
        assertTrue(reviewed.canExpress(10 * day))
        val seen = reviewed.copy(exampleShownAt = 11 * day)
        val saved = TransferProgress().update("zh-postpone", seen)
        val restored = TransferProgress.decode(saved.encode(), "zh-CN")["zh-postpone"]
        assertFalse(restored.canExpress(12 * day - 1))
        assertTrue(restored.canExpress(12 * day))
        assertEquals(0, restored.independentPhrases)
        assertEquals(reviewed.due, restored.due)
    }

    @Test fun invalidExtendedMetricsCannotReplaceStoredProgress() {
        val valid = TransferProgress().update("zh-postpone", done.phraseAttempt(true, true))
        fun reject(change: (org.json.JSONArray) -> Unit) {
            val doc = JSONObject(valid.encode())
            change(doc.getJSONObject("items").getJSONArray("zh-postpone"))
            val raw = JSONObject().put("zh-CN", doc.toString()).toString()
            assertThrows(BackupFormatException::class.java) { TransferStore.validate(raw) }
        }
        reject { it.remove(23) }
        reject { it.put(0) }
        reject { it.put(19, 0) }
        reject { it.put(19, 2) }
        reject { it.put(20, 2) }
        reject { it.put(21, -1) }
        reject { it.put(22, 2) }
        reject { it.put(23, 2) }
        reject { it.put(23, "1") }
        reject { it.put(24, -1) }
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
            .update("zh-postpone", done.production(true).phraseAttempt(true, false))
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
