package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.WordCard
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransferFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val language = "zh-CN"
    private val id = "zh-postpone"
    private val prefs get() = TransferStore.prefs(app)
    private fun progress() = TransferStore.read(prefs, language)

    @Before @After fun reset() { prefs.edit().clear().commit() }
    private fun tap(label: String) {
        compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
    }

    private fun dueForWeek(now: Long = System.currentTimeMillis()): SenseProgress {
        val day = TRANSFER_DAY
        val start = now - day * 8 - 10000
        return SenseProgress().enroll(start).begin(start + day)!!.answer(true, true, 0, true)
    }

    private fun reviewed(at: Long = System.currentTimeMillis() - 2 * TRANSFER_DAY) =
        dueForWeek(at).begin(at)!!.answer(true, true, 0, true)

    private fun openList(state: SenseProgress) {
        TransferStore.change(app, language) { it.update(id, state) }
        compose.setContent { MaterialTheme { TransferEntry(language, only = id) } }
        compose.onNodeWithText("Вторая встреча", substring = true).performClick()
    }

    private fun choose(label: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        tap(label)
    }

    @Test fun postponingLeavesTheFirstAttemptUntouchedAndHidesTheScene() {
        val before = dueForWeek()
        val task = transferScenario(id)
        openList(before)
        choose("Новая ситуация")
        compose.onNodeWithText(task.scene.text).assertDoesNotExist()
        compose.onNodeWithText(task.meaning).assertDoesNotExist()
        compose.onNodeWithText("Позже").performClick()
        compose.runOnIdle { assertEquals(before, progress()[id]) }
        choose("Новая ситуация")
        compose.onNodeWithText("Открыть фразу").performClick()
        compose.onNodeWithText(task.scene.text).assertExists()
        compose.runOnIdle { assertTrue(progress()[id].opened) }
    }

    @Test fun chapterPromptDelaysTheSourceAndGradingUntilSenseConfirmation() {
        val item = TransferBank.byId(id)!!
        val prompt = RecallPrompt("会议推迟了。", 2..3, item.meaning, item.reading, MeaningSource.USER)
        val trial = Trial(SenseProgress(), true, System.currentTimeMillis())
        compose.setContent { MaterialTheme { TransferSession(item, trial, {}, prompt) } }
        compose.onNodeWithText(item.practice.text).assertExists()
        compose.onNodeWithText(prompt.sentence).assertDoesNotExist()
        compose.onNodeWithText(item.meaning).assertDoesNotExist()
        tap("Вспомнил")
        tap(item.practice.correct)
        tap(item.meaning)
        compose.onNodeWithText(prompt.sentence).assertExists()
        compose.runOnIdle { assertTrue(progress().senses.isEmpty()) }
        tap("Да, тот же смысл")
        compose.runOnIdle {
            assertEquals(Round.DELAYED, progress()[id].round)
            assertEquals(trial.now + 7 * TRANSFER_DAY, progress()[id].due)
            assertFalse(TransferStore.export(app).contains(prompt.sentence))
        }
        tap("Результаты практики")
        compose.onNodeWithText("Понимание и перенос").assertExists()
    }

    @Test fun personalRevelationCannotCountAsUnaidedRecallOrAWeekTrial() {
        val pair = BookPair(
            BookExample("a".repeat(64), "推迟", "tuīchí", "отложить", "会议推迟了。", 2..3),
            BookExample("b".repeat(64), "推迟", "tuīchí", "отложить", "考试推迟了。", 2..3)
        )
        compose.setContent { MaterialTheme { BookTransferTask(language, pair, emptyMap(), emptySet()) } }
        compose.onNodeWithText(pair.earlier.sentence).assertExists()
        compose.onNodeWithText(pair.later.sentence).assertDoesNotExist()
        compose.onNodeWithText("отложить", substring = true).assertDoesNotExist()
        tap("Не помню")
        compose.onNodeWithText(pair.later.sentence).assertExists()
        compose.onNodeWithText("Да, вспомнил верно").assertDoesNotExist()
        compose.runOnIdle { assertEquals(BookResult.VIEWED, progress().books.getValue(pair.id).result) }
        tap("Да, нужна подсказка")
        compose.runOnIdle {
            assertEquals(BookResult.HELP, progress().books.getValue(pair.id).result)
            assertTrue(progress().senses.isEmpty())
            assertFalse(TransferStore.export(app).contains("отложить"))
        }
    }

    @Test fun closedReadingAidStillCountsAndResultSurvivesBackup() {
        val item = TransferBank.byId(id)!!
        val task = transferScenario(id)
        openList(dueForWeek())
        compose.onNodeWithText("Выразить мысль").assertDoesNotExist()
        choose("Новая ситуация")
        compose.onNodeWithText("Открыть фразу").performClick()
        compose.onNodeWithText(task.scene.text).assertExists()
        compose.onNodeWithText(task.scene.translation).assertDoesNotExist()
        compose.onNodeWithText(task.scene.question).assertDoesNotExist()
        (task.scene.choices + task.choices).forEach { compose.onNodeWithText(it, useUnmergedTree = true).assertDoesNotExist() }
        tap("Показать чтение")
        compose.onNodeWithText(item.reading, substring = true).assertExists()
        compose.onNodeWithText(task.meaning).assertDoesNotExist()
        tap("Скрыть чтение")
        tap("Вспомнил")
        compose.onNodeWithText(task.meaning).assertDoesNotExist()
        tap(task.scene.correct)
        compose.onNodeWithText(task.scene.translation).assertDoesNotExist()
        tap(task.meaning)
        compose.onNodeWithText("Была помощь · чтение").assertExists()
        compose.runOnIdle {
            assertEquals(3, progress()[id].firstDelayed)
            assertEquals(1, progress()[id].recallTrials)
            assertEquals(2, progress()[id].meanings)
            val backup = TransferStore.export(app)
            prefs.edit().clear().commit()
            TransferStore.restore(app, backup)
            assertEquals(1, progress()[id].readingHelp)
            assertEquals(2, progress()[id].events)
        }
    }

    @Test fun correctChoicesAfterForgettingDoNotCountAsUnaidedRecall() {
        val task = transferScenario(id)
        openList(dueForWeek())
        choose("Новая ситуация")
        compose.onNodeWithText("Открыть фразу").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("private answer")
        tap("Не помню")
        tap(task.scene.correct)
        tap(task.meaning)
        compose.onNodeWithText("Твоя формулировка · private answer").assertExists()
        compose.runOnIdle {
            val result = progress()[id]
            assertEquals(2, result.firstDelayed)
            assertEquals(2, result.recallTrials)
            assertEquals(1, result.recalledAlone)
            assertEquals(2, result.meanings)
            assertFalse(TransferStore.export(app).contains("private answer"))
        }
    }

    @Test fun leavingBeforeRecallPersistsOpeningAndReopensAsPracticeOnly() {
        val old = TransferBank.byId(id)!!.delayed
        openList(dueForWeek())
        choose("Новая ситуация")
        compose.onNodeWithText("Открыть фразу").performClick()
        compose.onNodeWithText("Закрыть").performClick()
        compose.runOnIdle { assertEquals(1, progress()[id].skippedDelayed) }
        compose.onNodeWithText("Вторая встреча", substring = true).performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Первая проверка осталась без ответа", substring = true))
        choose("Потренироваться")
        compose.onNodeWithText(old.text).assertExists()
        tap("Вспомнил")
        tap(old.correct)
        tap(TransferBank.byId(id)!!.meaning)
        compose.runOnIdle {
            assertEquals(0, progress()[id].firstDelayed)
            assertEquals(1, progress()[id].skippedDelayed)
        }
    }

    @Test fun cardProfileDirectsToLaterPracticeInsteadOfTestingTheVisibleAnswer() {
        val item = TransferBank.byId(id)!!
        val card = WordCard(language = language, word = item.word, reading = item.reading,
            translation = item.meaning, example = "", exampleTranslation = "")
        compose.setContent { MaterialTheme { Column { SkillProfile(card, emptyList()) } } }
        compose.onNodeWithText("Что я уже умею").performClick()
        compose.onNodeWithText("Учить → Вторая встреча", substring = true).assertExists()
        compose.onNode(hasText("Вторая встреча", substring = true) and hasClickAction()).assertDoesNotExist()
    }

    @Test fun immediateProductionIsUnavailableAfterReview() {
        openList(reviewed(System.currentTimeMillis()))
        compose.onNodeWithText("Выразить мысль").assertDoesNotExist()
        compose.onNodeWithText("«Выразить мысль» откроется", substring = true).assertExists()
    }

    @Test fun productionHidesTargetAndSavesOnlyTwoIndependentRatings() {
        val task = transferScenario(id)
        val before = reviewed()
        openList(before)
        compose.onNodeWithText(TransferBank.byId(id)!!.word).assertDoesNotExist()
        choose("Выразить мысль")
        compose.onNodeWithText(task.prompt).assertExists()
        compose.onNodeWithText(task.example, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(TransferBank.byId(id)!!.word, substring = true).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("private phrase")
        tap("Сверить с примером")
        compose.onNodeWithText(task.example).assertExists()
        val stamp = compose.runOnIdle { progress()[id].exampleShownAt }
        assertTrue(stamp > before.lastStudy)
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        tap("Передал")
        compose.onNodeWithText("Сохранить самооценку").assertIsNotEnabled()
        tap("Не использовал")
        tap("Сохранить самооценку")
        compose.onNodeWithText("Сохранить самооценку").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(before.copy(exampleShownAt = stamp).phraseAttempt(true, false), progress()[id])
            assertFalse(TransferStore.export(app).contains("private phrase"))
        }
    }

    @Test fun closingAfterSeeingTheExampleLocksItForADayWithoutGrading() {
        val before = reviewed()
        openList(before)
        choose("Выразить мысль")
        tap("Сказал вслух · сверить")
        compose.onNodeWithText(transferScenario(id).example).assertExists()
        compose.onNodeWithText("Закрыть").performClick()
        compose.runOnIdle {
            val stamped = progress()[id]
            assertTrue(stamped.exampleShownAt > before.lastStudy)
            assertEquals(before.copy(exampleShownAt = stamped.exampleShownAt), stamped)
        }
        compose.onNodeWithText("Вторая встреча", substring = true).performClick()
        compose.onNodeWithText("Выразить мысль").assertDoesNotExist()
        compose.onNodeWithText("«Выразить мысль» откроется", substring = true).assertExists()
        compose.runOnIdle {
            TransferStore.change(app, language) {
                it.update(id, before.copy(exampleShownAt = before.lastStudy + 1000))
            }
        }
        choose("Выразить мысль")
        compose.onNodeWithText(transferScenario(id).prompt).assertExists()
        compose.onNodeWithText(transferScenario(id).example).assertDoesNotExist()
    }

    @Test fun stalePromptCannotRevealAnExampleOrRestoreClearedProgress() {
        openList(reviewed())
        choose("Выразить мысль")
        compose.runOnIdle { TransferStore.change(app, language) { TransferProgress() } }
        tap("Сказал вслух · сверить")
        compose.onNodeWithText("Прогресс изменился.", substring = true).assertExists()
        compose.onNodeWithText(transferScenario(id).example).assertDoesNotExist()
        compose.runOnIdle { assertTrue(progress().senses.isEmpty()) }
    }

    @Test fun spokenAnswerCannotOverwriteProgressResetDuringSelfAssessment() {
        val before = reviewed()
        openList(before)
        choose("Выразить мысль")
        tap("Сказал вслух · сверить")
        tap("Не передал")
        tap("Использовал")
        compose.runOnIdle { TransferStore.change(app, language) { TransferProgress() } }
        tap("Сохранить самооценку")
        compose.onNodeWithText("Прогресс изменился.", substring = true).assertExists()
        compose.runOnIdle { assertTrue(progress().senses.isEmpty()) }
    }

    @Test fun switchingTopicsDoesNotGradeOrRequestHelp() {
        var action = ""
        compose.setContent { MaterialTheme {
            ChapterResponse({ action = "continue" }, { action = "help" }, { action = "choose" })
        } }
        compose.onNodeWithText("Как читалось?").performClick()
        tap("Хочу сменить тему · выбрать другую книгу")
        compose.runOnIdle {
            assertEquals("choose", action)
            assertTrue(prefs.all.isEmpty())
        }
    }

    @Test fun optionalRetellingKeepsOnlyRatings() {
        val chapter = ChapterContent(0, "Проверка", listOf(ReaderBlock.Text("The sun is shining.", false, emptyList())), 0, 19)
        compose.setContent { MaterialTheme { ChapterPractice(chapter, language) } }
        compose.onNodeWithText("Проверить понимание и пересказать").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("Сверить пересказ") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("Never store this text")
        tap("Сверить пересказ")
        compose.onAllNodes(isToggleable())[0].performScrollTo().performClick()
        tap("Сохранить самооценку")
        compose.runOnIdle {
            assertEquals(1, progress().totals.fact)
            assertEquals(0, progress().totals.cause)
            assertFalse(TransferStore.export(app).contains("Never"))
        }
    }
}
