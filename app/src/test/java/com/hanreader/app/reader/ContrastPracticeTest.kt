package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class ContrastPracticeTest {
    private val tags = listOf("zh-CN", "en-US", "es-ES", "ja-JP")
    private val scenes = tags.flatMap(::contrastScenes)

    @Test fun allEightQuestionsHaveThreeDistinctKeysInOneFrame() {
        val expected = mapOf(
            "提前一小时" to "В 14 часов", "推迟一小时" to "В 16 часов", "按原计划" to "В 15 часов",
            "买下了" to "Купил", "租了" to "Взял напрокат", "退掉了" to "Вернул в магазин",
            "look after" to "Присмотреть за собакой", "look for" to "Поискать собаку", "give away" to "Отдать собаку",
            "approved" to "Предложение приняли", "rejected" to "Предложение отклонили",
            "deferred a decision on" to "Решение отложили",
            "pidió prestado" to "Попросила книгу на время", "devolvió" to "Вернула книгу", "reservó" to "Забронировала книгу",
            "entreguemos" to "Сдать", "corrijamos" to "Исправить", "imprimamos" to "Распечатать",
            "買った" to "Танака купил билет", "なくした" to "Танака потерял билет", "拾った" to "Танака поднял билет",
            "明日から上がります" to "Станет выше", "明日から下がります" to "Станет ниже", "明日も変わりません" to "Останется прежней"
        )
        assertTrue(contrastScenes("unknown").isEmpty())
        for (tag in tags) assertEquals(2, contrastScenes(tag).size)
        assertEquals(8, scenes.map { it.question }.distinct().size)
        val sentences = mutableSetOf<String>()
        for (scene in scenes) {
            assertEquals(3, scene.variants.size)
            for (variant in scene.variants) {
                assertEquals(expected.getValue(variant.expression), variant.outcome)
                assertTrue(variant.explanation.isNotBlank())
                val sentence = scene.sentence(variant)
                assertFalse("［］" in sentence)
                assertTrue(sentences.add(sentence))
                assertEquals(scene.before + scene.after, sentence.replace(variant.expression, ""))
            }
        }
        assertEquals(24, sentences.size)
    }

    @Test fun hiddenAnswersCannotBeSelectedAndOnlyTheFirstChoiceCounts() {
        val random = Random(19)
        for (scene in scenes) {
            var round = ContrastRound(scene, random)
            val visited = mutableSetOf<ContrastVariant>()
            repeat(3) { index ->
                assertTrue(visited.add(round.target))
                assertEquals(index, round.index)
                assertFalse(round.comparing)
                assertTrue(round.answers.isEmpty())
                assertNull(round.correct)
                assertSame(round, round.choose(round.target.outcome))
                assertSame(round, round.advance())
                round = round.reveal(random)
                assertEquals(scene.variants.map { it.outcome }.toSet(), round.answers.toSet())
                assertSame(round, round.reveal(random))
                assertSame(round, round.choose("нет такого варианта"))
                assertSame(round, round.advance())
                for (answer in round.answers) {
                    val picked = round.choose(answer)
                    assertEquals(answer == round.target.outcome, picked.correct)
                    assertSame(picked, picked.choose(round.target.outcome))
                }
                round = round.choose(round.answers.first { it != round.target.outcome }).advance()
            }
            assertTrue(round.comparing)
            assertSame(round, round.advance())
        }
    }

    @Test fun everyExpressionCanAppearFirstWithItsAnswerAtAnyPosition() {
        val scene = scenes.first()
        val positions = (0..120).map { seed ->
            val random = Random(seed)
            val round = ContrastRound(scene, random).reveal(random)
            round.target to round.answers.indexOf(round.target.outcome)
        }
        for (target in scene.variants) {
            assertEquals(setOf(0, 1, 2), positions.filter { it.first == target }.map { it.second }.toSet())
        }
    }

    @Test fun missingSlotsAndAmbiguousAnswersAreRejected() {
        val variants = scenes.first().variants
        for (invalid in listOf("No gap", "［］ and ［］")) {
            assertThrows(IllegalArgumentException::class.java) { ContrastScene("en-US", invalid, "?", variants) }
        }
        val ambiguous = variants.map { it.copy(outcome = "Одинаковый ответ") }
        assertThrows(IllegalArgumentException::class.java) { ContrastScene("zh-CN", "［］。", "?", ambiguous) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContrastPracticeFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun tap(text: String) {
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
    }

    @Test fun compareOnlyAfterThreeAttemptsWithoutChangingWeeklyProgress() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val before = TransferStore.export(app)
        val (first, second) = contrastScenes("en-US")
        compose.setContent { MaterialTheme { ContrastPractice("en-US") } }
        compose.onNodeWithText("Контрастные ситуации").performClick()
        compose.onNodeWithText("Закрыть").assertHasClickAction()
        val seen = mutableSetOf<ContrastVariant>()
        repeat(3) { index ->
            compose.onNodeWithText(first.question).assertExists()
            compose.onNodeWithText("Сравнить все три").assertDoesNotExist()
            val target = first.variants.single {
                compose.onAllNodesWithText(first.sentence(it)).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(seen.add(target))
            first.variants.forEach {
                compose.onNodeWithText(it.outcome).assertDoesNotExist()
                compose.onNodeWithText(it.explanation).assertDoesNotExist()
            }
            if (index == 0) compose.onNode(hasSetTextAction()).performTextInput("Моя версия")
            tap("Показать варианты")
            first.variants.forEach {
                compose.onNodeWithText(it.outcome).assertHasClickAction()
                compose.onNodeWithText(it.explanation).assertDoesNotExist()
            }
            tap(if (index == 0) first.variants.first { it != target }.outcome else target.outcome)
            compose.onNodeWithText(if (index == 0) "Смысл другой" else "Верно")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            compose.onNodeWithText(target.outcome).assertExists()
            compose.onNodeWithText(target.explanation).assertExists()
            if (index == 0) compose.onNodeWithText("Твоя догадка · Моя версия").assertExists()
            else compose.onNodeWithText("Моя версия", substring = true).assertDoesNotExist()
            tap(if (index == 2) "Сравнить все три" else "Заменить выражение")
        }
        for (variant in first.variants) {
            compose.onNodeWithText(first.sentence(variant)).assertExists()
            compose.onNodeWithText(variant.explanation).assertExists()
        }
        tap("Другая ситуация")
        compose.onNodeWithText(second.question).assertExists()
        second.variants.forEach { compose.onNodeWithText(it.outcome).assertDoesNotExist() }
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText(second.question).assertDoesNotExist()
        compose.runOnIdle { assertEquals(before, TransferStore.export(app)) }
    }
}
