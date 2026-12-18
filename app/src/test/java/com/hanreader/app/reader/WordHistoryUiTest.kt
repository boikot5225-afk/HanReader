package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.epub.TxtBook
import com.hanreader.app.es.EsEngineTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp-xhdpi")
class WordHistoryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val engine by lazy { EsEngineTest.load() }
    private lateinit var db: LexiconDatabase
    private val source = EncounterSource("book:1", "Книга", 1)
    private val text = "Hablo y hablamos."
    private val chapter by lazy { ChapterBuilder.build(TxtBook(text.toByteArray(), "Test"), 0, engine) }
    private fun stats() = runBlocking { db.wordHistoryDao().stats(engine.info.tag, "hablar").first() }
    private fun await(condition: () -> Boolean) {
        compose.waitUntil(10_000) {
            if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }
    @Before fun setup(): Unit = runBlocking {
        app.getSharedPreferences("word-history", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, LexiconDatabase::class.java).build()
        db.bookDao().insert(BookEntity(1, "Книга", "", "test.epub", 1))
        Unit
    }
    @After fun close() { db.close(); app.getSharedPreferences("word-history", 0).edit().clear().commit() }

    @Test fun automaticTrackingWaitsForReadingAndRevisitingDoesNotIncreaseCounts() {
        val active = mutableStateOf(false)
        val visible = mutableStateOf(listOf(WikiVisibleSpan(0, 0, text.length)))
        val current = mutableStateOf(chapter)
        compose.mainClock.autoAdvance = false
        compose.setContent { TrackWordEncounters(source, current.value, engine, visible.value, active.value, db.wordHistoryDao()) }
        compose.waitForIdle()
        compose.runOnIdle { active.value = true }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle { active.value = false }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(0, stats().encounters); active.value = true }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(0, stats().encounters) }
        compose.mainClock.advanceTimeBy(WORD_ENCOUNTER_DWELL_MS)
        await { stats().encounters == 2 }
        compose.runOnIdle { visible.value = emptyList() }
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle {
            visible.value = listOf(WikiVisibleSpan(0, 0, text.length))
            current.value = chapter.copy(parseMs = 123) // rebuild without changing source text
        }
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        assertEquals(WordHistoryStats(2, 0, 1), stats())
    }

    @Test fun lookupCountsOpeningsNotRecompositionsAndCanBeDisabled() {
        val selected = mutableStateOf(true)
        val unrelated = mutableStateOf(0)
        compose.setContent {
            Text("Recomposition ${unrelated.value}")
            if (selected.value) RecordWordLookup(source, chapter, engine, WikiVisibleSpan(0, 0, 5), db.wordHistoryDao())
        }
        await { stats().lookups == 1 }
        compose.runOnIdle { unrelated.value++ }
        compose.waitForIdle()
        assertEquals(1, stats().lookups)
        compose.runOnIdle { selected.value = false }
        compose.waitForIdle()
        compose.runOnIdle { selected.value = true }
        compose.waitForIdle()
        await { stats().lookups == 2 }
        compose.runOnIdle {
            selected.value = false
            app.getSharedPreferences("word-history", 0).edit().putBoolean("enabled", false).commit()
        }
        compose.waitForIdle()
        compose.runOnIdle { selected.value = true }
        compose.waitForIdle()
        assertEquals(WordHistoryStats(1, 2, 1), stats())
    }

    @Test fun correctedMeaningUpdatesOneLookupAndFeedsTheDailyCard() {
        val card = mutableStateOf(LookupCard("hablar", "гл.", "говорить"))
        val dao = db.wordHistoryDao()
        fun example() = runBlocking { dao.recentExample(engine.info.tag, "hablar", 0L, Long.MAX_VALUE) }
        compose.setContent {
            RecordWordLookup(source, chapter, engine, WikiVisibleSpan(0, 0, 5), dao, card = card.value)
        }
        await { example()?.encounter?.lookupMeaning == "говорить" }
        compose.runOnIdle { card.value = card.value.copy(meaning = "разговаривать") }
        await { example()?.encounter?.lookupMeaning == "разговаривать" }
        val draft = draftCard(checkNotNull(example()), engine, "общее значение")
        assertEquals("разговаривать", draft.translation)
        assertEquals("гл.", draft.reading)
        assertEquals(1, stats().lookups)
    }

    @Test fun expandingAnAdaptiveIdiomFromItsLastWordIsOneOpening() {
        val sentence = "Las elecciones trajeron cola, y el cártel había adoptado otra forma."
        val article = ChapterBuilder.build(TxtBook(sentence.toByteArray(), "Test"), 0, engine)
        val selected = mutableStateOf(WikiVisibleSpan(0, sentence.indexOf("cola"), sentence.indexOf(',')))
        fun idiom() = runBlocking { db.wordHistoryDao().stats(engine.info.tag, "traer cola").first() }
        compose.setContent { RecordWordLookup(source, article, engine, selected.value, db.wordHistoryDao(), adaptive = true) }
        await { idiom().lookups == 1 }
        compose.runOnIdle { selected.value = selected.value.copy(start = sentence.indexOf("trajeron")) }
        compose.waitForIdle()
        assertEquals(WordHistoryStats(1, 1, 1), idiom())
    }

    @Test fun historyPanelDisplaysSourceAndClearsOnlyAfterConfirmation() {
        runBlocking { db.wordHistoryDao().record(WordHistory.batch(source, chapter,
            listOf(WikiVisibleSpan(0, 0, text.length)), engine)) }
        compose.setContent { MaterialTheme { Column { WordHistoryPanel(engine.info.tag, "hablar", db.wordHistoryDao()) } } }
        compose.onNodeWithText("История слова").performClick()
        await { compose.onAllNodesWithText("Мест в тексте — 2 · источников — 1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Без перевода и словаря — 0 · разных дней — 0").assertExists()
        compose.onNodeWithText("Со словарём — 0 · открытий — 0").assertExists()
        await { compose.onAllNodesWithText("Книга", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Удалить историю этого слова").performClick()
        assertEquals(2, stats().encounters)
        compose.onNodeWithText("Отмена").performClick()
        assertEquals(2, stats().encounters)
        compose.onNodeWithText("Удалить историю этого слова").performClick()
        compose.onNodeWithText("Удалить").performClick()
        await { stats().encounters == 0 }
        assertEquals(1, runBlocking { db.wordHistoryDao().stats(engine.info.tag, "y").first() }.encounters)
    }

    @Test fun toggleOrChapterRebuildDoesNotManufactureALookup() {
        val selected = mutableStateOf(true)
        val current = mutableStateOf(chapter)
        val prefs = app.getSharedPreferences("word-history", 0)
        prefs.edit().putBoolean("enabled", false).commit()
        compose.setContent {
            Text(if (selected.value) "Статья" else "Книга")
            if (selected.value) RecordWordLookup(source, current.value, engine, WikiVisibleSpan(0, 0, 5), db.wordHistoryDao())
        }
        compose.waitForIdle()
        compose.runOnIdle { prefs.edit().putBoolean("enabled", true).commit() }
        compose.waitForIdle()
        compose.runOnIdle { current.value = chapter.copy(parseMs = 99) }
        compose.waitForIdle()
        assertEquals(0, stats().lookups)
        compose.runOnIdle { selected.value = false }
        compose.onNodeWithText("Книга").assertExists()
        compose.runOnIdle { selected.value = true }
        compose.onNodeWithText("Статья").assertExists()
        await { stats().lookups == 1 }
        compose.runOnIdle { current.value = chapter }
        compose.waitForIdle()
        assertEquals(1, stats().lookups)
    }

    @Test fun restoredTranslationWaitsForAStableUncoveredOccurrence() {
        val requests = ReadingRequests()
        val words = (chapter.blocks[0] as ReaderBlock.Text).tokens.filter { it.kind == com.hanreader.app.zh.TokenKind.HAN }
        val unit = adaptiveKey(words.first(), engine)
        val seen = ReadingPlace(0, 0, words.first().start)
        val next = ReadingPlace(0, 0, words.last().start)
        val entire = listOf(WikiVisibleSpan(0, 0, text.length))
        val active = mutableStateOf(false)
        val stable = mutableStateOf(entire)
        val glosses = ReaderGlosses(words.associate { it.glossKey to "говорить" })
        val known = setOf("hablar")
        requests.request(unit, seen)
        var latest = AdaptivePage()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val result = rememberAdaptivePage(source, chapter, engine, entire, glosses,
                emptyMap(), known, known, known, emptyMap(), requests, true, emptySet(),
                history = false, canGrant = active.value, grantSpans = stable.value)
            SideEffect { latest = result }
        }
        await { latest.grants[unit] == next }
        compose.mainClock.advanceTimeBy(WORD_ENCOUNTER_DWELL_MS * 2)
        assertTrue(requests.hasPending())
        compose.runOnIdle { active.value = true }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { stable.value = emptyList() }
        compose.mainClock.advanceTimeBy(WORD_ENCOUNTER_DWELL_MS * 2)
        assertTrue(requests.hasPending())
        compose.runOnIdle { stable.value = entire }
        await { latest.grants[unit] == next }
        compose.mainClock.advanceTimeBy(WORD_ENCOUNTER_DWELL_MS + 100)
        await { !requests.hasPending() }
        assertTrue(requests.restored(unit, seen))
        assertTrue(requests.restored(unit, next))
    }
}
