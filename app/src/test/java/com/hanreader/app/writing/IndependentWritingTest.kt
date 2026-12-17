package com.hanreader.app.writing

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IndependentWritingTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val mode = HanziPracticeMode.Adaptive
    private val first = HanziPracticeHistory().check(day, mode, true, 900, false, false)

    @Test fun independentWindowsMatchThoseForComponents() {
        for ((dayNumber, window) in listOf(1 to 20 * hour..36 * hour, 7 to 6 * day..8 * day, 30 to 27 * day..33 * day)) {
            for (gap in listOf(window.first, window.last)) {
                val next = first.check(day + gap, mode, true, 1500, false, true)
                assertEquals(mapOf(dayNumber to WritingCheckpoint(RecallCount(1, 1))), next.afterWriting)
                val part = HanziPartProgress(lastIndependent = day).record(true, "过", day + gap)
                assertEquals(next.afterWriting.getValue(dayNumber).answers, part.delayed[dayNumber])
            }
            for (gap in listOf(window.first - 1, window.last + 1)) assertNull(writingCheckpoint(day, day + gap))
        }
        assertNull(writingCheckpoint(0, day))
        assertNull(writingCheckpoint(day, 1))
    }

    @Test fun firstHintConsumesTheTestAndCorrectionsCannotCreateACleanBaseline() {
        val hint = first.hint(day * 2, mode).hint(day * 2 + 20, mode, memoryCheck = false)
        assertEquals(mapOf(1 to WritingCheckpoint(RecallCount(1, 0), 1)), hint.afterWriting)
        assertEquals(2, hint.modes.getValue(mode).hints)
        val retry = hint.check(day * 2 + 60, mode, true, 800, false, false, retry = true)
        assertFalse(retry.independent)
        assertEquals(hint.afterWriting, retry.check(day * 9, mode, true, 800, false, false).afterWriting)
    }

    @Test fun interruptedOrUncertainAttemptsDoNotCreateEvidence() {
        for (interrupted in listOf(first.hint(day * 2, mode, memoryCheck = false), first.expose(day * 2, mode),
            first.check(day * 2, mode, true, 900, false, false, retry = true))) {
            assertFalse(interrupted.independent)
            assertTrue(interrupted.modes.getValue(mode).retention.isEmpty())
            assertTrue(interrupted.check(day * 3, mode, true, 1500, false, false).afterWriting.isEmpty())
        }
    }

    @Test fun manualPracticeHasItsOwnChecksWithoutChangingScheduledModes() {
        val manual = first.check(day * 8, null, true, 900, false, false).hint(day * 38, null)
        assertEquals(first.modes, manual.modes)
        assertEquals(WritingCheckpoint(RecallCount(1, 1)), manual.afterWriting[7])
        assertEquals(WritingCheckpoint(RecallCount(1, 0), 1), manual.afterWriting[30])
        assertEquals(manual, HanziPracticeHistory.decode(JSONObject(manual.encode().toString())))
    }

    @Test fun priorAssistanceOrMissCannotBeSilentlyCountedAsSuccess() {
        val failed = first.check(day * 2, mode, false, 800, true, false)
        assertEquals(WritingCheckpoint(RecallCount(1, 0)), failed.afterWriting[1])
        val correct = failed.check(day * 3, mode, true, 600, false, false)
        assertEquals(failed.afterWriting, correct.afterWriting)
        val mixed = correct.check(day * 4, HanziPracticeMode.Plain, true, 800, false, false)
        assertEquals(WritingCheckpoint(RecallCount(2, 1)), mixed.afterWriting[1])
        assertTrue(mixed.modes.getValue(HanziPracticeMode.Plain).retention.isEmpty())
    }

    @Test fun legacyHistoryIsNotReinterpretedAndDamagedCountsAreBounded() {
        val legacy = HanziPracticeHistory.decode(first.encode().apply { remove("independent") })
        assertTrue(legacy.check(day * 2, mode, true, 800, false, true).afterWriting.isEmpty())
        assertEquals(first.modes, legacy.modes)
        val malformed = JSONObject("""{"afterWriting":{"7":[2,1,42],"30":[2,10,-1],"2":[3,1,1]}}""")
        val restored = HanziPracticeHistory.decode(malformed)
        assertEquals(mapOf(7 to WritingCheckpoint(RecallCount(2, 1), 1), 30 to WritingCheckpoint(RecallCount(2, 2))),
            restored.afterWriting)
    }
}
