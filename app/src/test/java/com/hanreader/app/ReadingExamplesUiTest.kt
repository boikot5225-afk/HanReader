package com.hanreader.app

import android.app.Application
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp-xhdpi")
class ReadingExamplesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db get() = LexiconDatabase.get(app)
    private lateinit var speaker: Speaker
    private lateinit var card: WordCard
    private val sentence = "El perro duerme."
    @Before fun setup(): Unit = runBlocking {
        db.wordHistoryDao().clearAll(); db.cardDao().replaceAll(emptyList(), emptyList())
        val draft = WordCard(language = "es-ES", word = "perro", reading = "", translation = "собака", example = "Tengo un perro.",
            exampleTranslation = "У меня есть собака.", introducedAt = 1, successfulReviews = 1)
        card = draft.copy(id = db.cardDao().insertOne(draft))
        val fragment = ReadingFragment("a".repeat(64), "wiki:es:42", null, "Artículo", "", 0, 0, 0, sentence)
        val word = WordEncounter(WordHistory.wordId(fragment.id, 3, 8, "perro"), fragment.id, "es-ES", "perro", "perro", 3, 8, 1)
        db.wordHistoryDao().record(EncounterBatch(listOf(fragment), listOf(word)))
        speaker = Speaker(app)
    }
    @After fun clean(): Unit = runBlocking {
        speaker.close(); db.wordHistoryDao().clearAll(); db.cardDao().replaceAll(emptyList(), emptyList())
    }
    private fun await(condition: () -> Boolean) { compose.waitUntil(15_000) { shadowOf(Looper.getMainLooper()).idle(); condition() } }
    @Test fun revealingAnExampleWaitsForTheWordAndDoesNotResendIt() {
        val vm = LexiconViewModel(app)
        val prefs = app.getSharedPreferences("kokoro", 0)
        val key = Kokoro.key(Languages.SPANISH)
        val calls = mutableListOf<String>()
        val first = CompletableDeferred<Unit>()
        speaker.close()
        speaker = Speaker(app) { _, text, _ ->
            calls.add(text)
            if (text == card.word) first.await()
        }
        prefs.edit().putString(key, "ef_dora").apply()
        try {
            compose.setContent { LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, listOf(card), emptyList(),
                card.language, speaker, vm, LearningSettings(card.language, autoSpeech = AutoSpeechMode.BOTH),
                System.currentTimeMillis(), {}, {}) } }
            compose.onNodeWithText("Слово").performScrollTo().performClick()
            compose.onNodeWithText("Показать перевод").performClick()
            compose.onNodeWithText(card.example).assertExists()
            compose.runOnIdle {
                assertEquals(listOf(card.word), calls)
                first.complete(Unit)
            }
            await { calls.size == 2 }
            assertEquals(listOf(card.word, card.example), calls)
        } finally { prefs.edit().remove(key).apply() }
    }

    @Test fun lateAndroidInitializationDoesNotSpeakAfterReviewIsPaused() {
        val vm = LexiconViewModel(app)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        ShadowTextToSpeech.addLanguageAvailability(Languages.SPANISH.locale)
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, listOf(card), emptyList(),
                    card.language, speaker, vm, LearningSettings(card.language, autoSpeech = AutoSpeechMode.WORD),
                    System.currentTimeMillis(), {}, {}) }
            }
        }
        compose.runOnIdle {
            assertFalse(speaker.readyFor(card.language))
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        }
        compose.waitForIdle()
        assertTrue(speaker.readyFor(card.language))
        assertTrue(tts.spokenTextList.isEmpty())
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Слово").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(card.word), tts.spokenTextList) }
    }

    @Test fun recognitionShowsReadingContextOnlyAfterRevealAndAddingDoesNotChangeQuestion() {
        val vm = LexiconViewModel(app)
        val examples = mutableStateOf(emptyList<CardExample>())
        val cards = mutableStateOf(listOf(card))
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, cards.value, examples.value,
            card.language, speaker, vm, LearningSettings(card.language), System.currentTimeMillis(), {}, {}) } }
        compose.onNodeWithText(sentence).assertDoesNotExist()
        compose.onNodeWithText("Показать перевод").performClick()
        await { compose.onAllNodesWithText(sentence).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("В примеры карточки").performScrollTo().performClick()
        compose.onNodeWithText("Помню").assertIsDisplayed()
        await { runBlocking { db.cardDao().examplesFor(card.id).size == 2 } }
        compose.runOnIdle { examples.value = runBlocking { db.cardDao().examplesFor(card.id) } }
        compose.waitForIdle()
        compose.onNodeWithText(card.example).assertExists()
        assertEquals(card, runBlocking { db.cardDao().getById(card.id) })
        compose.runOnIdle { cards.value = listOf(card.copy(id = card.id + 1, word = "gato", example = "El gato duerme.", translation = "кот")) }
        compose.waitForIdle()
        compose.onNodeWithText(sentence).assertDoesNotExist()
        compose.onNodeWithText("Показать перевод").assertExists()
    }
    @Test fun skipAndCheckDoesNotPenalizeOrResetTheCard() {
        val vm = LexiconViewModel(app)
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, listOf(card), emptyList(),
            card.language, speaker, vm, LearningSettings(card.language), System.currentTimeMillis(), {}, {}) } }
        compose.onNodeWithText("Показать перевод").performClick()
        compose.onNodeWithText("Пропустить и проверить перевод").performScrollTo().performClick()
        compose.onNodeWithText("Уточнить").performScrollTo().performClick()
        compose.onNodeWithText("Значение в этом примере").performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {
                it(androidx.compose.ui.text.AnnotatedString("пёс"))
            }
        await { compose.onAllNodesWithText("Сохранить").fetchSemanticsNodes().any { isEnabled().matches(it) } }
        compose.onNodeWithText("Сохранить").performScrollTo().performClick()
        await { runBlocking { db.cardDao().getById(card.id)?.translation == "пёс" } }
        assertEquals(card.copy(translation = "пёс"), runBlocking { db.cardDao().getById(card.id) })
    }

    @Test fun hintsAndGradesAreBoundToTheCurrentAttempt() {
        val vm = LexiconViewModel(app)
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, listOf(card), emptyList(),
            card.language, speaker, vm, LearningSettings(card.language), System.currentTimeMillis(), {}, {}) } }
        compose.onNodeWithText(card.example).assertDoesNotExist()
        compose.onNodeWithText("Подсказка 0/4").performClick()
        compose.onNodeWithText("Подсказка 1/4").performClick()
        compose.onNodeWithText(card.example).assertExists()
        compose.onNodeWithText(card.translation).assertDoesNotExist()
        compose.onNodeWithText("Показать перевод").performClick()
        compose.onNodeWithText("Помню").assertDoesNotExist()
        compose.onNodeWithText("Легко").assertDoesNotExist()
        compose.onNodeWithText("С подсказкой").performClick()
        await { runBlocking { db.cardDao().getById(card.id)!!.practiceResults.isNotEmpty() } }
        val result = runBlocking { db.cardDao().getById(card.id)!! }
        assertEquals(2, CardHistory.read(result.practiceResults).single().hints)
        assertEquals(1, result.intervalDays)
    }

    @Test fun forgottenCardReturnsAfterTwoInterveningGrades() {
        val vm = LexiconViewModel(app)
        val pool = listOf(card, card.copy(id = 0, word = "gato"), card.copy(id = 0, word = "casa"))
        runBlocking { pool.drop(1).forEach { db.cardDao().insertOne(it) } }
        val rows = mutableStateOf(runBlocking { db.cardDao().allCards() })
        val now = System.currentTimeMillis()
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, rows.value, emptyList(),
            card.language, speaker, vm, LearningSettings(card.language), now, {}, {}) } }
        compose.onNodeWithText("Показать перевод").performClick()
        compose.onNodeWithText("Легко").assertExists()
        compose.onNodeWithText("Не помню").performClick()
        await { runBlocking { db.cardDao().getById(card.id)!!.recognitionLapses == 1 } }
        compose.runOnIdle { rows.value = runBlocking { db.cardDao().allCards() } }
        compose.onNodeWithText("Продолжить").performClick()
        for ((i, word) in listOf("gato", "casa").withIndex()) {
            compose.onNodeWithText(word).assertExists()
            compose.onNodeWithText("Показать перевод").performClick()
            compose.onNodeWithText("Помню").performClick()
            await { runBlocking { db.cardDao().allCards().count { it.practiceResults.isNotEmpty() } == i + 2 } }
            compose.runOnIdle { rows.value = runBlocking { db.cardDao().allCards() } }
        }
        // The third grade triggers background selection. Wait for the prompt, not a particular answer.
        await { compose.onAllNodesWithText("Показать перевод").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(card.word).assertExists()
        compose.onNodeWithText(card.translation).assertDoesNotExist()
        compose.onNodeWithText("Подсказка 0/4").assertExists()
    }

    @Test fun audioKeepsAllTextHiddenAndCanBeSkippedWithoutAudio() {
        val task = SkillTask(card.copy(reading = "ˈpero"), WordPracticeSkill.Listening)
        var skipped = false
        compose.setContent { LexiconTheme {
            SkillExercise(task, speaker, { skipped = true }) { _, _ -> fail("Unexpected grade") }
        } }
        for (text in listOf(card.word, card.translation, task.card.reading, card.example))
            compose.onNodeWithText(text).assertDoesNotExist()
        compose.onNodeWithText("Подсказка").assertIsNotEnabled()
        compose.onNodeWithText("Показать ответ").assertIsNotEnabled()
        compose.onNodeWithText("Пропустить").performClick()
        compose.runOnIdle { assertTrue(skipped) }
    }

    @Test fun englishCollocationHidesOnlyOnePartAndGradesWithHints() {
        val english = card.copy(language = "en-US", word = "account", translation = "счёт",
            example = "We took into account the cost.")
        val task = com.hanreader.app.en.EnglishPractice.task(english, emptyList(), null)!!
        var result: Pair<RecallGrade, Int>? = null
        compose.setContent { LexiconTheme {
            SkillExercise(task, speaker, { fail() }) { grade, hints -> result = grade to hints }
        } }
        compose.onNodeWithText("We took ____ account the cost.").assertExists()
        compose.onNodeWithText("into").assertDoesNotExist()
        compose.onNodeWithText("Подсказка 0/4").performClick()
        compose.onNodeWithText("принимать во внимание").assertExists()
        compose.onNodeWithText("Подсказка 1/4").performClick()
        compose.onNodeWithText("Мой ответ · необязательно").performTextInput("into")
        compose.onNodeWithText("Показать ответ").performClick()
        compose.onNodeWithText("Ответ совпал").assertExists()
        compose.onNodeWithText("take into account").assertExists()
        compose.onNodeWithText("счёт").assertDoesNotExist()
        compose.onNodeWithText("Помню").assertDoesNotExist()
        compose.onNodeWithText("С подсказкой").performClick()
        compose.runOnIdle { assertEquals(RecallGrade.HELPED to 2, result) }
    }

    @Test fun manualClozeHidesWordAndRestrictsGradesAfterHint() {
        var saved: Pair<RecallGrade, Int>? = null
        compose.setContent { LexiconTheme {
            WordPracticeSession(listOf(card), emptyList(), speaker, {}, { _, _, _ -> fail() },
                { _, grade, hints -> saved = grade to hints })
        } }
        compose.onNodeWithText("Слово в предложении").performScrollTo().performClick()
        await { compose.onAllNodesWithText("Tengo un ____.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(card.word).assertDoesNotExist()
        compose.onNodeWithText(card.translation).assertDoesNotExist()
        compose.onNodeWithText("Подсказка").performClick()
        compose.onNodeWithText(card.translation).assertExists()
        compose.onNodeWithText("Показать ответ").performClick()
        compose.onNodeWithText(card.example).assertExists()
        compose.onNodeWithText("Легко").assertDoesNotExist()
        compose.onNodeWithText("Помню").assertDoesNotExist()
        compose.onNodeWithText("С подсказкой").performClick()
        compose.runOnIdle { assertEquals(RecallGrade.HELPED to 1, saved) }
        compose.onNodeWithText("Тренировка завершена").assertExists()
    }

    @Test fun mixedReviewAddsIndependentReverseTaskAfterThreeGrades() = runMixedReview(true)
    @Test fun disablingMixedReviewLeavesOnlyReadingCards() = runMixedReview(false)

    private fun runMixedReview(enabled: Boolean) {
        val now = System.currentTimeMillis()
        val vm = LexiconViewModel(app)
        val prior = SkillPractice.rate("", WordPracticeSkill.Reverse, RecallGrade.AGAIN, 0, now - 700000, 0)
        val learned = card.copy(id = 0, word = "mesa", translation = "стол", example = "La mesa.",
            successfulReviews = 4, nextReviewAt = now + 86400000L, intervalDays = 14, practiceResults = prior)
        val id = runBlocking {
            listOf("gato", "casa").forEach { db.cardDao().insertOne(card.copy(id = 0, word = it)) }
            db.cardDao().insertOne(learned)
        }
        val rows = mutableStateOf(runBlocking { db.cardDao().allCards() })
        var ratings = 0
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.RECOGNITION, rows.value, emptyList(),
            card.language, speaker, vm, LearningSettings(card.language, mixedPractice = enabled), now, { ratings++ }, {}) } }
        repeat(3) { i ->
            compose.onNodeWithText("Показать перевод").performClick()
            compose.onNodeWithText("Помню").performClick()
            await { runBlocking { db.cardDao().allCards().count { it.practiceResults.isNotEmpty() } == i + 2 } }
            compose.runOnIdle { rows.value = runBlocking { db.cardDao().allCards() } }
        }
        if (enabled) {
            await { compose.onAllNodesWithText("Обратные карточки").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("стол").assertExists()
            compose.onNodeWithText("mesa").assertDoesNotExist()
            compose.onNodeWithText("Мой ответ · необязательно").performTextInput("Mesa")
            compose.onNodeWithText("Показать ответ").performClick()
            compose.onNodeWithText("Ответ совпал").assertExists()
            compose.onNodeWithText("Помню").performClick()
            await { runBlocking { db.cardDao().getById(id)!!.practiceResults != prior } }
            val after = runBlocking { db.cardDao().getById(id)!! }
            assertEquals(learned.copy(id = id), after.copy(practiceResults = prior))
            assertEquals(WordPracticeResult(2, 1), WordPractice.read(after.practiceResults)[WordPracticeSkill.Reverse])
            compose.onNodeWithText("Дополнительные задания · 1").assertExists()
        }
        compose.onNodeWithText("Готово!").assertExists()
        compose.runOnIdle { assertEquals(3, ratings) }
    }

    @Test fun writingDoesNotLeakReadingSentenceBeforeChecking() {
        val vm = LexiconViewModel(app)
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.WRITING, listOf(card), emptyList(),
            card.language, speaker, vm, LearningSettings(card.language), System.currentTimeMillis(), {}, {}) } }
        compose.onNodeWithText(sentence).assertDoesNotExist()
        compose.onNodeWithText("ВСТРЕЧАЛОСЬ В ЧТЕНИИ").assertDoesNotExist()
        compose.onNodeWithText("Твой ответ").performTextInput("perro")
        compose.onNodeWithText("Проверить").performClick()
        await { compose.onAllNodesWithText(sentence).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun skippingWritingRevealsTheAnswerAndSchedulesARetryBeforeContinuing() {
        val attempted = card.copy(reading = "ˈpero", writingSuccessfulReviews = 3, writingIntervalDays = 7)
        runBlocking { db.cardDao().update(attempted) }
        val next = card.copy(id = card.id + 1, word = "gato", translation = "кот", example = "El gato duerme.")
        val cards = mutableStateOf(listOf(attempted, next))
        val vm = LexiconViewModel(app)
        val startedAt = System.currentTimeMillis()
        compose.setContent { LexiconTheme { ReviewSession(ReviewMode.WRITING, cards.value, emptyList(),
            card.language, speaker, vm, LearningSettings(card.language), startedAt, {}, {}) } }

        compose.onNodeWithText("Проверить").assertIsNotEnabled()
        compose.onNodeWithText("Не знаю").performClick()
        compose.onNodeWithText("Правильный ответ").assertIsDisplayed()
        compose.onNodeWithText("perro").assertExists()
        compose.onNodeWithText("ˈpero").assertExists()
        compose.onNodeWithText("Повтор через 10 минут").assertExists()
        compose.onNodeWithText("Мой вариант тоже верный — засчитать").assertDoesNotExist()
        compose.onNodeWithText("Дальше").assertIsNotEnabled()

        await { runBlocking { db.cardDao().getById(card.id)?.writingLapses == 1 } }
        val saved = runBlocking { checkNotNull(db.cardDao().getById(card.id)) }
        assertEquals(1, saved.writingSuccessfulReviews)
        assertEquals(attempted.successfulReviews, saved.successfulReviews)
        assertEquals(attempted.nextReviewAt, saved.nextReviewAt)
        assertTrue(saved.writingNextReviewAt in (startedAt + 600_000L)..(System.currentTimeMillis() + 600_000L))

        compose.runOnIdle { cards.value = listOf(saved, next) }
        compose.onNodeWithText("Правильный ответ").assertIsDisplayed()
        compose.onNodeWithText("Дальше").assertIsEnabled().performClick()
        compose.onNodeWithText("кот").assertIsDisplayed()
        compose.onNodeWithText("Правильный ответ").assertDoesNotExist()
        assertEquals(saved, runBlocking { db.cardDao().getById(card.id) })
    }
}
