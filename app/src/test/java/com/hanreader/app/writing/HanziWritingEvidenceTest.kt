package com.hanreader.app.writing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HanziWritingEvidenceTest {
    private val day = 86_400_000L
    private val baseline = HanziPracticeHistory().check(day, HanziPracticeMode.Adaptive, true, 1000, false, false)

    @Test fun viewingBeforeClosingTheProfileSurvivesRestoreWithoutArchivingBookText() {
        val store = HanziProgressStore(ApplicationProvider.getApplicationContext<Context>())
        val original = store.export()
        try {
            val sentence = "她的心情不错。"
            val task = HanziDrill(HanziDrillType.SentenceUse, "情",
                sentence = HanziSentenceExercise(sentence, 3..3, "настроение", null))
            val practice = baseline.preview(2 * day).rememberContext(task)
            val profile = HanziProfile(practice = practice).observeDrawing(HanziSkill.Memory, true,
                false, preview = true, assisted = false, uncertain = false, transferDay = 1, previouslyHinted = false)
            store.save("情", profile)
            val backup = store.export()
            assertFalse(backup.profiles.getValue("情").contains(sentence))
            store.save("情", HanziProfile())
            store.restore(backup)
            val recovered = store.all().getValue("情")
            assertEquals(profile, recovered)
            assertTrue(recovered.practice.evidence.recentPreview(2 * day + 60_000))
            assertFalse(recovered.practice.evidence.recentPreview(2 * day + 5 * 60_000))
            assertFalse(recovered.practice.independent)
            assertEquals(RecallCount(1, 1), recovered.practice.evidence.form)
            assertEquals(RecallCount(1, 0), recovered.technique)
            assertTrue(recovered.practice.evidence.transfer.isEmpty())
            assertEquals(1, recovered.practice.evidence.afterPreview)
            assertTrue(recovered.practice.afterWriting.isEmpty())
        } finally {
            store.restore(original)
        }
    }

    @Test fun oldHistorySurvivesAndMalformedExtraKeysCannotAddChecks() {
        val old = baseline.check(2 * day, HanziPracticeMode.Plain, true, 900, false, false)
        val encoded = old.encode()
        assertEquals(old, HanziPracticeHistory.decode(encoded))
        encoded.put("contexts", JSONArray().put("明天").put("f".repeat(16)).put("f".repeat(16)))
        encoded.put("evidence", JSONObject().put("form", JSONArray().put(-10).put(20))
            .put("new7", JSONArray().put(3).put(8)).put("unclear", -2))
        val decoded = HanziPracticeHistory.decode(encoded)
        assertEquals(listOf("f".repeat(16)), decoded.recentContexts)
        assertEquals(RecallCount(), decoded.evidence.form)
        assertEquals(RecallCount(3, 3), decoded.evidence.transfer[7])
        assertEquals(0, decoded.evidence.uncertain)
        assertEquals(old.afterWriting, decoded.afterWriting)
    }

    @Test fun missedRecallAndUncertainInkDoNotImplyBadTechnique() {
        val result = HanziProfile(practice = baseline).observeDrawing(HanziSkill.Memory, null, null, false,
            false, false, 1, false).observeDrawing(HanziSkill.Memory, false, false, false, false, true, 7, false)
        assertEquals(RecallCount(), result.technique)
        assertEquals(RecallCount(), result.practice.evidence.form)
        assertEquals(mapOf(1 to RecallCount(1, 0)), result.practice.evidence.transfer)
        assertEquals(1, result.practice.evidence.uncertain)
    }
}
