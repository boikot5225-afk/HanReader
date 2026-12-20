package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.ReviewMode
import com.hanreader.app.ReviewQueue
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** AM-053. Use the same ink for a previewed response and a first blind response after a day. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class HanziAssessmentUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val script = WritingScript.CHINESE
    private val store = HanziProgressStore(context, script)
    private val memory = HanziSkill.Memory
    private val grades = mutableListOf<Boolean>()
    private val card = WordCard(id = 5, language = script.languageTag, word = "妈妈", reading = "māma",
        translation = "мама", example = "妈妈回来了。", exampleTranslation = "Мама вернулась.", introducedAt = 10_000L)
    private val single = card.copy(word = "妈", reading = "mā", example = "", exampleTranslation = "",
        writingSuccessfulReviews = 1)
    private val padLabel = "Поле для самостоятельного письма"

    private fun awaitText(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun yesterday(): HanziProfile {
        val prior = System.currentTimeMillis() - 86_400_000L
        val profile = HanziProfile(goal = HanziGoal.Write,
            practice = HanziPracticeHistory(lastExposure = prior, independent = true))
            .record(memory, null, null, null, prior)
        store.save("妈", profile)
        return profile
    }

    private fun openProfile(label: String) {
        compose.setContent {
            HanziStudyScreen(initialSign = "妈", cards = listOf(card), script = script, onClose = {})
        }
        awaitText(label)
        compose.onAllNodesWithText("妈")[0].assertIsDisplayed()
        compose.onNodeWithText(label).performScrollTo().performClick()
    }

    private fun scheduled(word: WordCard, cards: List<WordCard> = listOf(word), check: () -> Unit) {
        val due = ReviewQueue.build(cards, ReviewMode.WRITING, System.currentTimeMillis(), dailyLimit = 1).due
        assertEquals(listOf(word), due)
        val speaker = Speaker(context)
        try {
            compose.setContent {
                HanziStudyScreen(cards = cards, script = script, wordReview =
                    HanziWordReview(due, speaker, AutoSpeechMode.OFF, dailyNewLimit = 1) { _, passed -> grades += passed },
                    onClose = {})
            }
            startWriting()
            check()
        } finally {
            speaker.close()
        }
    }

    private fun startWriting() {
        awaitText("Без лимита")
        compose.onNodeWithText("Без лимита").performClick()
        compose.onNodeWithText("Начать письмо").performClick()
    }

    private fun awaitBlankPad() {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(padLabel).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("妈", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private fun writeMother(): HanziProfile {
        awaitBlankPad()
        val model = runBlocking { checkNotNull(HanziStrokeDataRepository.get(context, script).load("妈")) }
        val pad = compose.onNodeWithContentDescription(padLabel).performScrollTo().assertIsDisplayed()
        for (stroke in model.medians) pad.performTouchInput {
            fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
            down(point(stroke.first()))
            for (p in stroke.drop(1)) moveTo(point(p))
            up()
        }
        compose.onNodeWithText("Проверить").performScrollTo().assertIsDisplayed().performClick()
        awaitText("Следующее задание")
        return compose.runOnIdle { store.all().getValue("妈") }
    }

    @Test fun writingFromVisibleProfileDoesNotAdvanceMemoryOrRetention() {
        val before = yesterday()
        openProfile("По памяти")
        val after = writeMother()
        assertEquals(before.skill(memory).successes, after.skill(memory).successes)
        assertEquals(before.practice.afterWriting, after.practice.afterWriting)
        assertEquals(before.learning.memory, after.learning.memory)
        assertFalse(after.practice.independent)
        assertEquals(1, after.practice.evidence.afterPreview)
        assertEquals(RecallCount(1, 1), after.practice.evidence.form)
        assertEquals(RecallCount(1, 1), after.technique)
    }

    @Test fun firstBlindAnswerCreditsTheOvernightCheckAndTheWordOnce() {
        yesterday()
        scheduled(single) {
            val after = writeMother()
            assertEquals(WritingCheckpoint(RecallCount(1, 1)), after.practice.afterWriting[1])
            assertEquals(2, after.skill(memory).successes)
            assertTrue(after.practice.independent)
            assertEquals(0, after.practice.evidence.afterPreview)
            assertTrue(after.practice.evidence.transfer.isEmpty())
            assertEquals(listOf(true), grades)
        }
    }

    @Test fun reopeningWritingAfterViewingTheProfileDoesNotGiveAnImmediateGrade() =
        restartAfterPreview(openHint = false)

    @Test fun reopeningWritingAfterAFullHintPreservesTheOriginalHintedAttempt() =
        restartAfterPreview(openHint = true)

    private fun restartAfterPreview(openHint: Boolean) {
        val before = yesterday()
        val screen = mutableIntStateOf(0)
        val speaker = Speaker(context)
        val review = HanziWordReview(listOf(single), speaker, AutoSpeechMode.OFF) { _, passed -> grades += passed }
        try {
            compose.setContent {
                // Dispose the entire screen so its remembered preview map cannot guard the second visit.
                key(screen.intValue) {
                    val profile = !openHint && screen.intValue == 0
                    HanziStudyScreen(initialSign = "妈".takeIf { profile }, cards = listOf(single), script = script,
                        wordReview = review.takeUnless { profile }, onClose = { screen.intValue++ })
                }
            }
            if (openHint) {
                startWriting()
                awaitBlankPad()
                for (index in HanziHintLevel.entries.indices) {
                    val label = if (index == 0) "Подсказка" else "Следующая подсказка"
                    compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
                    compose.waitUntil(15_000) { store.all().getValue("妈").hintsUsed > index }
                    if (compose.onAllNodesWithText("Полный образец", substring = true).fetchSemanticsNodes().isNotEmpty()) break
                }
                compose.onNodeWithText("Полный образец", substring = true).assertIsDisplayed()
            } else {
                awaitText("По памяти")
                compose.onAllNodesWithText("妈")[0].assertIsDisplayed()
            }
            compose.onNodeWithText("Закрыть").performClick()
            startWriting()
            val persisted = HanziProgressStore(context, script).all().getValue("妈")
            assertTrue(persisted.practice.evidence.recentPreview(System.currentTimeMillis()))
            val after = writeMother()
            assertTrue(grades.isEmpty())
            assertEquals(before.skill(memory).successes, after.skill(memory).successes)
            assertEquals(persisted.learning.memory, after.learning.memory)
            assertFalse(after.practice.independent)
            assertEquals(1, after.practice.evidence.afterPreview)
            val expected = if (openHint) WritingCheckpoint(RecallCount(1, 0), withHint = 1) else null
            assertEquals(expected, after.practice.afterWriting[1])
        } finally {
            speaker.close()
        }
    }

    @Test fun afterFiveMinutesAHiddenTaskCanAdvanceButTheOldRetentionOpportunityIsGone() {
        val before = yesterday()
        store.save("妈", before.copy(practice = before.practice.preview(System.currentTimeMillis() - 300_000L)))
        scheduled(single) {
            val after = writeMother()
            assertEquals(2, after.skill(memory).successes)
            assertTrue(after.practice.independent)
            assertTrue(after.practice.afterWriting.isEmpty())
            assertEquals(listOf(true), grades)
        }
    }

    @Test fun firstCheckAfterAWeekUsesANewSentenceWithoutGradingTheWholeCard() {
        val earlier = "我妈今天很忙。"
        val fresh = "你妈在家吗？"
        val previous = System.currentTimeMillis() - 7 * 86_400_000L
        val history = HanziPracticeHistory(lastExposure = previous, independent = true,
            recentContexts = listOf(earlier.writingContextId()))
        store.save("妈", HanziProfile(goal = HanziGoal.Write, practice = history)
            .record(memory, null, null, null, previous))
        scheduled(card.copy(word = "妈", reading = "mā", example = earlier + fresh, exampleTranslation = "",
            writingSuccessfulReviews = 1)) {
            awaitBlankPad()
            compose.onNodeWithText("你□在家吗？").assertIsDisplayed()
            compose.onNodeWithText("我□今天很忙。").assertDoesNotExist()
            val after = writeMother().practice
            assertEquals(WritingCheckpoint(RecallCount(1, 1)), after.afterWriting[7])
            assertEquals(mapOf(7 to RecallCount(1, 1)), after.evidence.transfer)
            assertEquals(listOf(fresh.writingContextId(), earlier.writingContextId()), after.recentContexts)
            assertTrue(grades.isEmpty())
        }
    }

    @Test fun everyOccurrenceOfTheRepeatedTargetStaysHidden() {
        openProfile("妈妈 · мама")
        awaitBlankPad()
        compose.onNodeWithText("□□ · мама", substring = true).assertIsDisplayed()
    }

    @Test fun recognitionOnlyCardOffersNoKeyboardAndNoWritingGrade() {
        val before = HanziProfile(goal = HanziGoal.Recognize)
        store.save("妈", before)
        scheduled(card) {
            awaitText("Для этих слов выбрано только узнавание")
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithContentDescription(padLabel).assertDoesNotExist()
            assertTrue(grades.isEmpty())
            assertEquals(before, store.all().getValue("妈"))
        }
    }

    @Test fun mixedGoalCardShowsOnlyTheGivenSignAndGradesTheOther() {
        store.save("姑", HanziProfile(goal = HanziGoal.Recognize))
        yesterday()
        scheduled(card.copy(word = "姑妈", reading = "gūmā", translation = "тётя", example = "",
            exampleTranslation = "", writingSuccessfulReviews = 1)) {
            awaitBlankPad()
            compose.onNodeWithText("姑").assertIsDisplayed()
            assertEquals(2, writeMother().skill(memory).successes)
            assertEquals(0, store.all().getValue("姑").skill(memory).attempts)
            assertEquals(listOf(true), grades)
        }
    }

    @Test fun aRecognitionOnlyFirstWordDoesNotBlockTheNextNewCard() {
        store.save("妈", HanziProfile(goal = HanziGoal.Recognize))
        val first = card.copy(introducedAt = 0, createdAt = 1)
        val next = first.copy(id = 6, createdAt = 2, word = "请", reading = "qǐng",
            translation = "просить", example = "", exampleTranslation = "")
        scheduled(first, listOf(first, next)) {
            awaitText("Разбор знака")
            compose.onNodeWithText("请 · просить").assertExists()
            compose.onNodeWithText("Для этих слов выбрано только узнавание").assertDoesNotExist()
            assertTrue(grades.isEmpty())
        }
    }

    @Test fun previouslyUngradableWordsDoNotBlockNewHandwritingAndStayAvailableAsFallback() {
        val graph = runBlocking { HanziComponents.load(context, script) }
        val first = card.copy(word = "第3课", introducedAt = 0, createdAt = 1)
        val missing = first.copy(id = 6, createdAt = 2, word = "瘆")
        val word = first.copy(id = 7, createdAt = 3, word = "请")
        val list = listOf(first, missing, word)
        val speaker = Speaker(context)
        try {
            val now = System.currentTimeMillis()
            val review = HanziWordReview(listOf(first, missing), speaker, AutoSpeechMode.OFF, dailyNewLimit = 2) { _, _ -> }
            assertEquals(listOf(word, first), review.writingDue(list, script, emptyMap(), now, graph))
            val book = review.copy(bookTitle = "Книга", dailyNewLimit = null)
            assertEquals(listOf(first, missing), book.writingDue(list, script, emptyMap(), now, graph))
            assertEquals(listOf(first, missing), review.writingDue(list, WritingScript.JAPANESE, emptyMap(), now, graph))
        } finally {
            speaker.close()
        }
    }

    @Test fun theSharedComponentDoesNotMakeCaiSoundLikeQing() {
        scheduled(card.copy(word = "请", reading = "qǐng", translation = "просить", example = "",
            exampleTranslation = "")) {
            awaitText("Разбор знака")
            val label = "Изучить семейство 青"
            awaitText(label)
            compose.onNodeWithText("Звучат похоже", substring = true).assertDoesNotExist()
            compose.onNodeWithText(label).performScrollTo().performClick()
            awaitText("Другой слог")
            compose.onNodeWithText("猜 cāi", substring = true).assertExists()
            assertTrue(grades.isEmpty())
        }
    }
}
