package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Replay bundled Chinese medians through the pad and check the persisted grade. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class ChineseWritingUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val script = WritingScript.CHINESE
    private val wei = WordCard(id = 1, language = script.languageTag, word = "未", reading = "wèi",
        translation = "ещё не", example = "", exampleTranslation = "")
    private val heaven = wei.copy(word = "天", reading = "tiān", translation = "небо")
    private var speaker: Speaker? = null
    private val played = mutableListOf<String>()

    @After fun releaseSpeaker() { speaker?.close() }

    @Test fun memoryDistinguishesTheTopHorizontals() = checkConfusion(wei, "末", HanziSkill.Memory)

    @Test fun dictationDistinguishesTheTopHorizontals() = checkConfusion(wei, "末", HanziSkill.Dictation)

    @Test fun memoryDetectsTheExtraCrossing() = checkConfusion(heaven, "夫", HanziSkill.Memory)

    @Test fun correctDictationCreditsOnlyDictation() {
        val profile = submit(wei, "未", HanziSkill.Dictation)
        assertEquals(listOf("未"), played)
        assertEquals(1, profile.skill(HanziSkill.Dictation).attempts)
        assertEquals(1, profile.skill(HanziSkill.Dictation).successes)
        assertEquals(RecallCount(1, 1), profile.practice.evidence.dictation)
        assertEquals(preparedMemory, profile.skill(HanziSkill.Memory))
        assertNull(profile.correction)
    }

    @Test fun contextualDictationPlaysTheWholePhraseAndCollectsOneMissingSign() {
        val weather = wei.copy(word = "晴", reading = "qíng", translation = "ясный",
            example = "雨停了，天晴了。", exampleTranslation = "Дождь закончился, прояснилось.")
        val profile = submit(weather, "晴", HanziSkill.Dictation)
        assertEquals(listOf(weather.example), played)
        assertEquals(RecallCount(1, 1), profile.practice.evidence.dictation)
        assertEquals(preparedMemory, profile.skill(HanziSkill.Memory))
        compose.onNodeWithText(weather.example).assertExists()
    }

    @Test fun writingFromTheMeaningWithoutPlaybackIsOnlyFormPractice() {
        val profile = submit(wei, "未", HanziSkill.Dictation, listen = false)
        assertEquals(emptyList<String>(), played)
        assertEquals(RecallCount(1, 1), profile.practice.evidence.form)
        assertEquals(RecallCount(), profile.practice.evidence.dictation)
        assertEquals(0, profile.skill(HanziSkill.Dictation).attempts)
        assertEquals(preparedMemory, profile.skill(HanziSkill.Memory))
    }

    @Test fun requestingAudioThatFailsDoesNotCountAsHearingIt() {
        val profile = submit(wei, "未", HanziSkill.Dictation, failAudio = true)
        assertEquals(listOf("未"), played)
        assertEquals(RecallCount(), profile.practice.evidence.dictation)
        assertEquals(0, profile.skill(HanziSkill.Dictation).attempts)
        assertEquals(preparedMemory, profile.skill(HanziSkill.Memory))
    }

    @Test fun correctMemoryCreditsOnlyMemory() {
        val profile = submit(heaven, "天", HanziSkill.Memory)
        assertEquals(1, profile.skill(HanziSkill.Memory).attempts)
        assertEquals(1, profile.skill(HanziSkill.Memory).successes)
        assertEquals(0, profile.skill(HanziSkill.Dictation).attempts)
        assertNull(profile.correction)
    }

    @Test fun hintKeepsTheInkWithoutCreditingIndependentRecall() {
        val profile = submit(wei, "未", HanziSkill.Memory, hint = true)
        compose.onNodeWithText("Написано с подсказкой").assertExists()
        assertEquals(1, profile.hintsUsed)
        assertEquals(0, profile.skill(HanziSkill.Memory).successes)
        assertNull(profile.correction)
    }

    private fun checkConfusion(target: WordCard, written: String, skill: HanziSkill) {
        val profile = submit(target, written, skill)
        assertEquals(1, profile.skill(skill).attempts)
        assertEquals(0, profile.skill(skill).successes)
        assertEquals(HandwritingIssue.Confusion, profile.correction?.issue)
        assertEquals(skill, profile.correction?.skill)
        assertEquals(written, profile.correction?.confusedWith)
    }

    private fun awaitText(label: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private val preparedMemory = HanziSkillProgress(1, 1, System.currentTimeMillis() + 86_400_000L)

    /** Starting in the sign profile would reveal the answer before the first stroke. */
    private fun openBlindExercise(context: Context, target: WordCard, skill: HanziSkill, failAudio: Boolean) {
        val word = target.copy(writingSuccessfulReviews = 1)
        val key = Kokoro.key(Languages.CHINESE)
        context.getSharedPreferences("kokoro", Context.MODE_PRIVATE).edit()
            .putString(key, Kokoro.voicesFor(Languages.CHINESE).first())
            .putString("mode.$key", Kokoro.Mode.STRICT.name).apply()
        val voice = Speaker(context) { _, text, _ ->
            played += text
            if (failAudio) throw Kokoro.httpError(503)
        }
        speaker = voice
        val due = if (skill == HanziSkill.Dictation) {
            // Keep the sign, its structure and radical fresh. Only its dictation is due.
            val store = HanziProgressStore(context, script)
            store.save(target.word, HanziProfile(goal = HanziGoal.Write, skills = mapOf(
                HanziSkill.Memory to preparedMemory, HanziSkill.Structure to preparedMemory)))
            val graph = runBlocking { HanziComponents.load(context, script) }
            store.savePart(requireNotNull(graph[target.word]?.radical), HanziPartProgress(progress = preparedMemory))
            emptyList()
        } else listOf(word)
        compose.setContent {
            HanziStudyScreen(cards = listOf(word), script = script, onClose = {},
                wordReview = HanziWordReview(due, voice, AutoSpeechMode.OFF) { _, _ -> })
        }
        awaitText("Начать письмо")
        compose.onNodeWithText("Без лимита").performClick()
        compose.onNodeWithText("Начать письмо").performClick()
        if (skill == HanziSkill.Dictation) {
            if (target.example.isEmpty()) awaitText("Диктант слов") else {
                awaitText("Диктант по смыслу")
                awaitText(target.example.replace(target.word, "□"))
            }
        }
    }

    private fun submit(target: WordCard, written: String, skill: HanziSkill, hint: Boolean = false,
        listen: Boolean = true, failAudio: Boolean = false): HanziProfile {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val strokes = runBlocking { checkNotNull(HanziStrokeDataRepository.get(context, script).load(written)).medians }
        openBlindExercise(context, target, skill, failAudio)
        val description = "Поле для самостоятельного письма"
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(target.word, substring = true).assertDoesNotExist()
        if (skill == HanziSkill.Dictation && listen) {
            compose.onNodeWithText("Прослушать").performClick()
            if (failAudio) {
                compose.waitUntil(15_000) { speaker?.message?.contains("503") == true }
                compose.onNodeWithText("Диктант · фраза прослушана").assertDoesNotExist()
            } else awaitText("Диктант · фраза прослушана")
        }
        val pad = compose.onNodeWithContentDescription(description)
        strokes.forEach { stroke ->
            pad.performTouchInput {
                fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
                down(point(stroke.first()))
                for (p in stroke.drop(1)) moveTo(point(p))
                up()
            }
        }
        if (hint) {
            compose.onNodeWithText("Подсказка").performClick()
            awaitText("Следующая подсказка")
            awaitText("Проверить")
        }
        compose.onNodeWithText("Проверить").performClick()
        // The check button disappears while grading is still in progress.
        awaitText("Следующее задание")
        return compose.runOnIdle { HanziProgressStore(context, script).all().getValue(target.word) }
    }
}
