package com.hanreader.app

import android.app.Application
import android.Manifest
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAudioRecord
import kotlin.math.sin
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class PronunciationDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val spoken = mutableListOf<String>()
    private var fail = false
    private val speaker = Speaker(app) { _, text, _ ->
        if (fail) throw Kokoro.httpError(503)
        spoken.add(text)
    }
    private val grades = mutableListOf<RecallGrade>()
    private fun show() {
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.ENGLISH), "af_alloy").apply()
        compose.setContent {
            MaterialTheme {
                PronunciationDialog("book", "bʊk", "Read a book.", "en-US", speaker,
                    onClose = {}, onSkip = {}, grade = { grades.add(it) })
            }
        }
    }
    private fun playModel() {
        val model = hasText("Образец · Kokoro · Alloy")
        compose.onNode(model).performScrollTo().performClick()
        // The reference is read on Dispatchers.IO after playback ends.
        compose.waitUntil(5000) {
            compose.onAllNodes(model and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After fun close() = speaker.close()

    @Test fun phraseAndWordHaveIndependentModelAndNoAutomaticGrade() {
        show()
        compose.onNodeWithText("Записать").assertExists()
        compose.onNodeWithText("Удалось").assertDoesNotExist()
        assertTrue(spoken.isEmpty())
        playModel()
        compose.onNodeWithText("Удалось").assertDoesNotExist()
        compose.onNodeWithText("Повторил вслух без записи").performScrollTo().performClick()
        compose.onNodeWithText("С подсказкой").assertExists()
        compose.onNodeWithText("Фраза").performScrollTo().performClick()
        compose.onNodeWithText("Удалось").assertDoesNotExist()
        compose.onNodeWithText("Read a book.").assertExists()
        playModel()
        compose.onNodeWithText("Повторить позже").assertDoesNotExist()
        compose.onNodeWithText("Слово").performScrollTo().performClick()
        compose.onNodeWithText("Повторил вслух без записи").performScrollTo().performClick()
        playModel()
        compose.onNodeWithText("С подсказкой").performClick()
        compose.runOnIdle {
            assertEquals(listOf("book", "Read a book.", "book"), spoken)
            assertEquals(listOf(RecallGrade.HELPED), grades)
        }
    }

    @Test fun failedStrictVoiceLeavesRecordingAndSkipAvailableWithoutCredit() {
        fail = true
        show()
        playModel()
        compose.onNodeWithText("503", substring = true).assertExists()
        compose.onNodeWithText("Записать").assertIsEnabled()
        compose.onNodeWithText("Пропустить").assertIsEnabled()
        compose.onNodeWithText("Удалось").assertDoesNotExist()
        assertTrue(spoken.isEmpty())
        assertTrue(grades.isEmpty())
    }

    @Test fun syntheticMicrophoneStopsAtLimitAndDeletesWithoutUploadingOrGrading() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                for (i in offset until offset + size) data[i] = (8500 * sin(i * Math.PI / 40)).toInt().toShort()
                return size
            }
        })
        try {
            show()
            compose.onNodeWithText("Записать").performScrollTo().performClick()
            compose.waitUntil(12000) {
                compose.onAllNodesWithText("Удалить запись").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Высота голоса и ритм").assertExists()
            compose.onNodeWithText("Достигнут предел", substring = true).assertExists()
            assertTrue(spoken.isEmpty())
            playModel()
            compose.onNodeWithText("Удалось").assertDoesNotExist()
            compose.onNodeWithText("С подсказкой").assertDoesNotExist()
            compose.onNodeWithText("Удалить запись").performScrollTo().performClick()
            compose.onNodeWithText("Высота голоса и ритм").assertDoesNotExist()
            assertEquals(listOf("book"), spoken)
            assertTrue(grades.isEmpty())
        } finally { ShadowAudioRecord.clearSource() }
    }

    @Test fun localToneHintWaitsForRevealAndIsDeletedWithTheTake() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                val n = minOf(16000 - offset, size)
                for (i in 0 until n) {
                    val j = offset + i
                    data[offset + i] = if (j in 1600 until 11200)
                        (7300 * sin(j * Math.PI / 40)).toInt().toShort() else 0
                }
                return n
            }
        })
        try {
            app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.CHINESE), "zf_xiaobei").apply()
            compose.setContent {
                MaterialTheme {
                    PronunciationDialog("妈", "mā", null, "zh-CN", speaker, onClose = {},
                        onSkip = {}, grade = { grades.add(it) })
                }
            }
            compose.onNodeWithText("Записать").performScrollTo().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Стоп · 1 / 12 с").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Стоп ·", substring = true).performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Удалить запись").fetchSemanticsNodes().isNotEmpty()
            }
            val hint = hasText("Голос держится ровно", substring = true)
            compose.onNode(hint).assertDoesNotExist()
            compose.onNodeWithText("mā").assertDoesNotExist()
            assertTrue(spoken.isEmpty())
            compose.onNodeWithText("Образец ·", substring = true).performScrollTo().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hint).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(hasText("Удалить запись") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Удалось").assertExists()
            compose.onNodeWithText("Удалить запись").performScrollTo().performClick()
            compose.onNode(hint).assertDoesNotExist()
            compose.onNodeWithText("Удалось").assertDoesNotExist()
            assertEquals(listOf("妈"), spoken)
            assertTrue(grades.isEmpty())
        } finally { ShadowAudioRecord.clearSource() }
    }

    @Test fun switchingContrastWordsAndPairsNeverGradesACard() {
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.ENGLISH), "af_alloy").apply()
        val card = WordCard(1, "en-US", "test", "", "проверка", "", "")
        compose.setContent {
            MaterialTheme {
                WordPracticeSession(listOf(card), emptyList(), speaker, onClose = {},
                    onGrade = { _, _, success -> error("No grading: $success") }, onSkillGrade = { _, _, _ -> error("Unexpected grading") })
            }
        }
        compose.onNodeWithText("Произношение · похожие звуки").performScrollTo().performClick()
        compose.onNodeWithText("sheep").performScrollTo().performClick()
        playModel()
        compose.onNodeWithText("Следующая пара").performClick()
        compose.onNodeWithText("sin").assertExists()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Навыки слов").assertExists()
        assertEquals(listOf("sheep"), spoken)
        assertTrue(grades.isEmpty())
    }

    @Test fun aPreviouslyCachedClipCanBeComparedButAMissingClipIsNotSynthesized() {
        val file = java.io.File(app.cacheDir, "kokoro-v1").apply { mkdirs() }
        val key = java.security.MessageDigest.getInstance("SHA-256").digest("af_alloy|bird".toByteArray())
        val wav = java.io.File(file, key.joinToString("") { "%02x".format(it) })
        val bytes = SpeechAnalysis.wav(ShortArray(8000) { (7000 * sin(it * Math.PI / 40)).toInt().toShort() })
        wav.writeBytes(bytes)
        try {
            kotlinx.coroutines.runBlocking {
                assertNull(Kokoro.cachedClip(app, "af_bella", "bird"))
                assertNull(Kokoro.cachedClip(app, "af_alloy", "book"))
                assertNotNull(SpeechAnalysis.reference(Kokoro.cachedClip(app, "af_alloy", " bird ")!!))
            }
        } finally { wav.delete() }
    }

    @Test fun unaidedSelfReportMustPrecedeModelAndReading() {
        show()
        compose.onNodeWithText("bʊk").assertDoesNotExist()
        compose.onNodeWithText("Произнёс вслух без записи").performScrollTo().performClick()
        compose.onNodeWithText("Удалось").assertDoesNotExist()
        playModel()
        compose.onNodeWithText("bʊk").assertExists()
        compose.onNodeWithText("Удалось").performClick()
        assertEquals(listOf(RecallGrade.GOOD), grades)
    }

    @Test fun blindPairDoesNotRevealTheAnswerOrChangeCards() {
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.ENGLISH), "af_alloy").apply()
        val example = WordCard(1, "en-US", "book", "", "книга", "", "")
        compose.setContent {
            MaterialTheme {
                WordPracticeSession(listOf(example), emptyList(), speaker, onClose = {},
                    onGrade = { _, _, _ -> error("card") }, onSkillGrade = { _, _, _ -> error("skill") })
            }
        }
        compose.onNodeWithText("Произношение · похожие звуки").performScrollTo().performClick()
        compose.onNodeWithText("Проверить на слух").performScrollTo().performClick()
        compose.onNodeWithText("ship").assertIsNotEnabled()
        compose.onNodeWithText("Прослушать").performClick()
        compose.onNodeWithText("Ещё раз").performClick()
        compose.onNodeWithText("качеств", substring = true).assertDoesNotExist()
        compose.onNodeWithText("ship").assertIsEnabled()
        assertEquals(2, spoken.size)
        assertEquals(spoken.first(), spoken.last())
        compose.onNodeWithText(spoken.first()).performClick()
        compose.onNodeWithText("На слух · 1 из 1", substring = true).assertExists()
        compose.onNodeWithText("sheep").assertDoesNotExist()
        compose.onNodeWithText("Слушать · sheep").performScrollTo().performClick()
        compose.onNodeWithText("На слух · 1 из 1", substring = true).assertExists()
        compose.onNodeWithText("Ещё задание").performClick()
        compose.onNodeWithText("ship").assertIsNotEnabled()
    }

    @Test fun deadlineWinsOverLateStopButAnEarlierTapIsPreserved() {
        var now = 11999L
        val early = PracticeMic { now }
        early.finish()
        now = 12000L
        early.finish()
        assertFalse(early.hitLimit(12000L, false))
        assertTrue(early.hitLimit(12000L, true))
        val expired = PracticeMic { now }
        expired.finish()
        assertTrue(expired.hitLimit(12000L, false))
        now += 10
        val late = PracticeMic { now }
        late.finish()
        assertTrue(late.hitLimit(12000L, false))
    }

    @Test fun japaneseTimingRunsAfterManualStopWithKokoroSelected() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val pair = SoundPair.drills("ja").first()
        app.getSharedPreferences("kokoro", 0).edit()
            .putString(Kokoro.key(Languages.JAPANESE), "jf_alpha").apply()
        val pcm = ShortArray(16000) { i ->
            val hz = when (i / 160) {
                in 10..16 -> 5100
                in 17..26, in 44..59 -> 200
                else -> 0
            }
            (4200 * sin(2 * Math.PI * hz * i / 16000)).toInt().toShort()
        }
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                val n = minOf(size, pcm.size - offset)
                if (n <= 0) return 0
                pcm.copyInto(data, offset, offset, offset + n)
                return n
            }
        })
        try {
            compose.setContent {
                MaterialTheme {
                    PronunciationDialog(pair.a, pair.first, pair.b, Languages.JAPANESE.tag, speaker,
                        onClose = {}, pair = pair)
                }
            }
            compose.onNodeWithText("Образец · Kokoro · Alpha").assertExists()
            compose.onNodeWithText("Записать").performScrollTo().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Стоп · 1 / 12 с").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Стоп ·", substring = true).performClick()
            val cue = hasText("ближе к «きって»", substring = true)
            compose.waitUntil(5000) { compose.onAllNodes(cue).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Сравнить звуки пары").assertDoesNotExist()
            assertTrue(spoken.isEmpty())
            compose.onNodeWithText("Удалить запись").performScrollTo().performClick()
            compose.onNode(cue).assertDoesNotExist()
            assertTrue(grades.isEmpty())
        } finally { ShadowAudioRecord.clearSource() }
    }

    @Test fun manuallyStoppedTakeCanBeDeletedWithoutLeavingCredit() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                if (offset >= 16000) return 0
                for (i in offset until offset + size) data[i] = (5000 * sin(i * Math.PI / 43)).toInt().toShort()
                return size
            }
        })
        try {
            show()
            compose.onNodeWithText("Записать").performScrollTo().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Стоп · 1 / 12 с").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Стоп ·", substring = true).performClick()
            compose.waitUntil(5000) {
                compose.onAllNodesWithText("Высота голоса и ритм").fetchSemanticsNodes().isNotEmpty()
            }
            playModel()
            compose.onNodeWithText("Удалось").assertExists()
            compose.onNodeWithText("Удалить запись").performScrollTo().performClick()
            compose.onNodeWithText("Удалось").assertDoesNotExist()
            compose.onNodeWithText("Слушать себя", substring = true).assertDoesNotExist()
            assertTrue(grades.isEmpty())
        } finally { ShadowAudioRecord.clearSource() }
    }

    @Test fun blindPlaybackFailureLeavesChoicesLocked() {
        fail = true
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.ENGLISH), "af_alloy").apply()
        compose.setContent {
            MaterialTheme {
                ContrastRound(SoundPair.drills("en-US").first(), "en-US", speaker, {}, {})
            }
        }
        compose.onNodeWithText("Прослушать").performClick()
        compose.onNodeWithText("503", substring = true).assertExists()
        compose.onNodeWithText("ship").assertIsNotEnabled()
        compose.onNodeWithText("sheep").assertIsNotEnabled()
        compose.onNodeWithText("На слух ·", substring = true).assertDoesNotExist()
    }

    @Test fun emptyLibraryChinese() = checkFirstContrast(Languages.CHINESE)
    @Test fun emptyLibraryEnglish() = checkFirstContrast(Languages.ENGLISH)
    @Test fun emptyLibrarySpanish() = checkFirstContrast(Languages.SPANISH)
    @Test fun emptyLibraryJapanese() = checkFirstContrast(Languages.JAPANESE)

    private fun checkFirstContrast(language: com.hanreader.app.lang.LanguageInfo) {
        val previous = Languages.current
        Languages.current = language
        try {
            val pair = SoundPair.drills(language.tag).first()
            val voice = Kokoro.voicesFor(language).first()
            app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(language), voice).apply()
            var closed = false
            compose.setContent {
                MaterialTheme {
                    WordPracticeSession(emptyList(), emptyList(), speaker, onClose = { closed = true },
                        onGrade = { _, _, _ -> error("card") }, onSkillGrade = { _, _, _ -> error("skill") })
                }
            }
            compose.onNodeWithText("Проверить на слух").performScrollTo().performClick()
            compose.onNodeWithText("Прослушать").performClick()
            compose.onNodeWithText(pair.a).assertIsEnabled()
            val heard = spoken.single()
            assertTrue(heard == pair.a || heard == pair.b)
            compose.onNodeWithText(if (heard == pair.a) pair.b else pair.a).performClick()
            compose.onNodeWithText("На слух · 0 из 1", substring = true).assertExists()
            compose.onNodeWithText("Повторить голосом").performScrollTo().performClick()
            compose.onNodeWithText("Образец ·", substring = true).performScrollTo().performClick()
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText("Назад") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf(heard, heard), spoken)
            compose.onNodeWithText("Назад").performClick()
            compose.runOnIdle { assertTrue(closed) }
        } finally {
            Languages.current = previous
        }
    }

    @Test fun ambiguousWordRequiresTheIntendedReadingBeforeCredit() {
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.CHINESE), "zf_xiaobei").apply()
        val card = WordCard(1, "zh-CN", "行", "háng", "ряд", "", "")
        compose.setContent {
            MaterialTheme {
                WordPracticeSession(listOf(card, card.copy(id = 2, reading = "xíng", translation = "идти",
                    practiceResults = WordPractice.grade("", WordPracticeSkill.Pronunciation, true))),
                    emptyList(), speaker, onClose = {}, onGrade = { _, _, _ -> error("card") },
                    onSkillGrade = { _, grade, _ -> grades.add(grade) })
            }
        }
        compose.onNodeWithText("Произношение").performScrollTo().performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Значение · ряд").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("háng").assertDoesNotExist()
        compose.onNodeWithText("Произнёс вслух без записи").performScrollTo().performClick()
        compose.onNodeWithText("Образец ·", substring = true).performScrollTo().performClick()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("В образце нужное чтение") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Удалось").assertDoesNotExist()
        compose.onNodeWithText("В образце нужное чтение").performScrollTo().performClick()
        compose.onNodeWithText("Удалось").performClick()
        compose.onNodeWithText("Значение · идти").assertExists()
        assertEquals(listOf("行"), spoken)
        assertEquals(listOf(RecallGrade.GOOD), grades)
    }

    @Test fun japaneseModelUsesKanaForSingleWordOnly() {
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.JAPANESE), "jf_alpha").apply()
        compose.setContent {
            MaterialTheme {
                PronunciationDialog("一日", "ついたち", "今日は一日です。", "ja-JP", speaker, onClose = {})
            }
        }
        compose.onNodeWithText("Образец ·", substring = true).performScrollTo().performClick()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("Фраза") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Фраза").performScrollTo().performClick()
        compose.onNodeWithText("Образец ·", substring = true).performScrollTo().performClick()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("Слово") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("ついたち", "今日は一日です。"), spoken)
    }
}
