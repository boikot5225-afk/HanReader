package com.hanreader.app.writing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IndependentWritingStoreTest {
    @Test fun restorePreservesTheLastSuccessfulAnswerAndHistoryOfHints() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = HanziProgressStore(context, WritingScript.CHINESE)
        val original = store.export()
        try {
            val day = 86_400_000L
            val mode = HanziPracticeMode.Adaptive
            val practice = HanziPracticeHistory().check(day, mode, true, 750, false, false)
                .hint(2 * day, mode).check(3 * day, mode, true, 700, false, false)
            store.save("过", HanziProfile(goal = HanziGoal.Write, practice = practice))
            val backup = store.export()
            store.save("过", HanziProfile())
            store.restore(backup)
            val restored = HanziProgressStore(context, WritingScript.CHINESE).all().getValue("过")
            assertEquals(practice, restored.practice)
            assertTrue(restored.practice.independent)
            val next = restored.practice.check(10 * day, mode, true, 650, false, false)
            assertEquals(WritingCheckpoint(RecallCount(1, 0), 1), next.afterWriting[1])
            assertEquals(WritingCheckpoint(RecallCount(1, 1)), next.afterWriting[7])
        } finally {
            store.restore(original)
        }
    }
}
