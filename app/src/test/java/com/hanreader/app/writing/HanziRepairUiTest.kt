package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class HanziRepairUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val script = WritingScript.CHINESE
    private val repository = HanziStrokeDataRepository.get(context, script)

    @Test fun anExtraStrokeAndItsCorrectionDoNotChargeTheSignOrTheWord() {
        val card = WordCard(id = 12, language = script.languageTag, word = "一", reading = "yī", translation = "один",
            example = "", exampleTranslation = "", writingSuccessfulReviews = 1)
        val previous = HanziSkillProgress(successes = 3, attempts = 4, due = System.currentTimeMillis() + 86_400_000L)
        val store = HanziProgressStore(context, script)
        store.save("一", HanziProfile(skills = mapOf(HanziSkill.Memory to previous)))
        val stroke = runBlocking { checkNotNull(repository.load("一")).medians.single() }
        val grades = mutableListOf<Boolean>()
        val speaker = Speaker(context)
        fun tap(label: String) {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(label).performClick()
        }
        fun draw() {
            val label = "Поле для самостоятельного письма"
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(label).performTouchInput {
                fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
                down(point(stroke.first()))
                for (p in stroke.drop(1)) moveTo(point(p))
                up()
            }
        }
        try {
            compose.setContent {
                HanziStudyScreen(cards = listOf(card), script = script, wordReview =
                    HanziWordReview(listOf(card), speaker, AutoSpeechMode.OFF) { _, passed -> grades += passed }, onClose = {})
            }
            tap("Без лимита")
            tap("Начать письмо")
            repeat(2) { draw() }
            tap("Проверить")
            tap("Исправить сейчас")
            draw()
            tap("Проверить")
            tap("Следующее задание")
            val after = compose.runOnIdle { store.all().getValue("一") }
            assertEquals(previous, after.skill(HanziSkill.Memory))
            assertTrue(after.mistakes.isEmpty())
            assertTrue(grades.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun qingAlternativesAreAvailableBeforeLearningAndOnlyInkSelectsAConfusion() {
        val graph = runBlocking { HanziComponents.load(context, script) }
        for ((expected, other) in listOf("晴" to "情", "情" to "晴", "请" to "睛", "睛" to "请")) {
            val task = HanziDrill(HanziDrillType.ContextAudio, expected)
            val candidates = writingAlternatives(task, expected, script, graph, emptySet())
            assertTrue(other in candidates && candidates.size <= 14)
            val models = runBlocking { repository.loadAll(candidates + expected) }
            val goal = models.getValue(expected)
            fun recognize(ink: List<List<StrokePoint>>): String? {
                val check = WholeHanziMatcher.check(ink, goal.medians, components = graph[expected]!!.strokeComponents)
                return writingConfusion(goal, ink, check, candidates.mapNotNull(models::get), script)
            }
            assertEquals(other, recognize(models.getValue(other).medians))
            val shifted = goal.medians.map { line -> line.map { p -> StrokePoint(.88f * p.x + .07f, .88f * p.y + .04f) } }
            assertNull(recognize(shifted))
        }
    }

    @Test fun choosingTheWrongHomophoneExplainsItOnlyOnceAndDoesNotChangeProgress() {
        val model = runBlocking { checkNotNull(repository.load("晴")) }
        val store = HanziProgressStore(context, script)
        val before = store.all()
        compose.setContent {
            HanziRepairAction(model, null, HandwritingCheck(HandwritingIssue.Confusion),
                "情", model.medians.indices.toList())
        }
        compose.onNodeWithText("Выбрать по смыслу").performClick()
        compose.onNodeWithText("明天是□天。").assertIsDisplayed()
        compose.onNodeWithText("情").performClick()
        compose.onNodeWithText("日 · солнце", substring = true).assertExists()
        compose.onNodeWithText("忄 · чувства", substring = true).assertExists()
        compose.onNodeWithText("晴").assertIsNotEnabled()
        compose.onNodeWithText("К заданию").performClick()
        compose.onNodeWithText("Выбрать по смыслу").performClick()
        compose.onNodeWithText("情").assertIsNotEnabled()
        assertEquals(before, store.all())
    }

    @Test fun writingOneReversedStrokeCorrectlyCompletesLocalPractice() {
        val model = runBlocking { checkNotNull(repository.load("一")) }
        val result = WholeHanziMatcher.check(listOf(model.medians.single().reversed()), model.medians)
        compose.setContent { HanziRepairAction(model, null, result, null, listOf(0)) }
        compose.onNodeWithText("Направление").performClick()
        compose.onNodeWithText("Проведи черту №1 от точки.").assertExists()
        compose.onNodeWithContentDescription("Поле для отработки черт").performTouchInput {
            fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
            val stroke = model.medians.single()
            down(point(stroke.first()))
            for (p in stroke.drop(1)) moveTo(point(p))
            up()
        }
        compose.onNodeWithText("Сверить").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Получилось.", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Сверить").assertDoesNotExist()
    }
}
