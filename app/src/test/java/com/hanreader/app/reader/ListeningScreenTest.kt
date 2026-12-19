package com.hanreader.app.reader

import android.app.Application
import android.net.Uri
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.BookEntity
import com.hanreader.app.lang.Languages
import com.hanreader.app.media.MediaBook
import com.hanreader.app.media.MediaChapter
import com.hanreader.app.media.MediaParagraph
import com.hanreader.app.media.MediaPlayback
import com.hanreader.app.media.MediaSpan
import com.hanreader.app.media.MediaTimeline
import com.hanreader.app.media.RecordingListeningScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi", shadows = [ReadAloudTest.ManualTtsShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListeningScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun chapter(text: String) = ChapterContent(0, "Test",
        listOf(ReaderBlock.Text(text, false, emptyList())), 0, text.length)

    @Test fun hiddenWordsStayOutOfSemanticsUntilTheLearnerChecksAnAnswer() {
        val language = Languages.ENGLISH
        val phrase = "A bird flew past the window."
        ShadowTextToSpeech.addLanguageAvailability(language.locale)
        val reader = ReadAloud(app, trackAudio = false, language = language)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            compose.runOnIdle { assertTrue(reader.startListening(chapter(phrase), 0, 0)) }
            val answers = mutableListOf<Boolean>()
            val practice = checkNotNull(reader.listening)
            compose.setContent {
                MaterialTheme {
                    ListeningScreen(reader, practice, onReadHere = {},
                        onAnswer = { _, understood, _ -> answers.add(understood) })
                }
            }
            compose.onNodeWithText(phrase, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Понял").assertDoesNotExist()
            compose.onNodeWithText("Ещё раз без текста").assertDoesNotExist()
            compose.runOnIdle {
                val id = reader.utteranceId
                tts.utteranceProgressListener.onStart(id)
                tts.utteranceProgressListener.onDone(id)
            }
            compose.onNodeWithText(phrase, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Понял").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText(phrase).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Не понял").assertDoesNotExist()
            compose.onNodeWithText("Ещё раз без текста").performScrollTo().performClick()
            compose.onNodeWithText(phrase, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription(phrase, substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Твоя оценка", substring = true).assertDoesNotExist()
            compose.runOnIdle {
                assertTrue(reader.playing)
                assertEquals("Android", reader.voiceStatus)
                assertFalse(reader.mediaText.contains(phrase))
            }
            compose.onNodeWithText("Пауза").performClick()
            compose.onNodeWithText(phrase, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Продолжить").performClick()
            compose.runOnIdle {
                val id = reader.utteranceId
                tts.utteranceProgressListener.onStart(id)
                tts.utteranceProgressListener.onDone(id)
            }
            compose.onNodeWithText("С начала раздела").assertIsDisplayed()
            compose.onNodeWithText("Понял").assertDoesNotExist()
            compose.onNodeWithText("Не понял").assertDoesNotExist()
            compose.onNodeWithText(phrase, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Показать текст без оценки").performScrollTo().performClick()
            compose.onNodeWithText("Твоя оценка · понял на слух").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Ещё раз без текста").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Вернуться к книге").performClick()
            compose.runOnIdle {
                assertEquals(listOf(true), answers)
                assertNull(reader.listening)
                assertFalse(reader.playing)
            }
        } finally { reader.close() }
    }

    @Test fun lateClicksCannotExposePauseOrBookmarkAnotherPhrase() {
        val language = Languages.ENGLISH
        val book = chapter("Is it morning? We should go!")
        ShadowTextToSpeech.addLanguageAvailability(language.locale)
        val reader = ReadAloud(app, trackAudio = false, language = language)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            compose.runOnIdle {
                assertTrue(reader.startListening(book, 0, 0))
                checkNotNull(reader.listening).select(ListeningMode.CONTINUOUS)
            }
            val practice = checkNotNull(reader.listening)
            var bookmark: Spoken? = null
            compose.setContent {
                MaterialTheme {
                    ListeningScreen(reader, practice, onReadHere = { bookmark = it }, onAnswer = { _, _, _ -> })
                }
            }
            // Invoke the old button in the same frame as a transition, before recomposition.
            fun clickFor(label: String) = checkNotNull(compose.onNodeWithText(label).performScrollTo()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            val reveal = clickFor("Показать текст без оценки")
            compose.runOnIdle {
                reader.next()
                assertEquals(1, practice.position)
                reveal()
                assertTrue(reader.playing)
                assertFalse(practice.visible)
                practice.select(ListeningMode.CHECK)
                practice.completed()
                assertTrue(practice.canAnswer)
                practice.select(ListeningMode.ECHO)
                reader.replaySentence()
            }
            val readHere = clickFor("Читать отсюда в книге")
            compose.runOnIdle {
                reader.previous()
                assertEquals(0, practice.position)
                readHere()
                assertNull(bookmark)
            }
            val oldVisit = clickFor("Читать отсюда в книге")
            compose.runOnIdle {
                assertTrue(reader.startListening(book, 0, 0))
                assertNotSame(practice, reader.listening)
                oldVisit()
                assertNull(bookmark)
            }
        } finally { reader.close() }
    }

    @Test fun originalVideoHasOnlyAudioControlsAndReturnsAtTheReplayedCue() {
        val uri = Uri.parse("content://sample/clip")
        val hidden = "Hidden. Another line."
        val paragraph = MediaParagraph(hidden, listOf(MediaSpan(0, 7, 0, 2000),
            MediaSpan(8, hidden.length, 2500, 6000)), emptyList())
        val timeline = MediaTimeline(MediaBook("Clip", "en", uri.toString(), true, 6500,
            listOf(MediaChapter("Test", listOf(paragraph)))))
        val playback = MediaPlayback(app)
        try {
            playback.listenWithoutText()
            assertFalse(playback.audioOnly)
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(app, uri), ShadowMediaPlayer.MediaInfo(6500, 0))
            playback.load(timeline, uri, 1)
            shadowOf(Looper.getMainLooper()).idle()
            var result: Triple<Int, Int, Int>? = null
            compose.runOnIdle {
                assertTrue(playback.canListenWithoutText)
                playback.listenWithoutText()
                assertTrue(playback.playing)
                assertTrue(playback.audioOnly)
            }
            compose.setContent {
                MaterialTheme {
                    if (playback.audioOnly) RecordingListeningScreen(playback) { ch, block, char ->
                        result = Triple(ch, block, char)
                    }
                }
            }
            compose.onNodeWithText("Another line", substring = true, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithText("Ещё раз без текста").performScrollTo().performClick()
            compose.runOnIdle {
                assertSame(timeline, playback.timeline)
                assertEquals(1, playback.listeningSentence)
                assertEquals(2500L, playback.position)
            }
            compose.onNodeWithText("К месту звучания в тексте").performScrollTo().performClick()
            compose.runOnIdle {
                assertFalse(playback.audioOnly)
                assertEquals(Triple(0, 0, 8), result)
            }
        } finally { playback.release() }
    }

    @Test fun compactPlayerKeepsAllEssentialControlsAtDoubleFontSize() {
        val language = Languages.ENGLISH
        ShadowTextToSpeech.addLanguageAvailability(language.locale)
        val reader = ReadAloud(app, trackAudio = false, language = language)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            compose.runOnIdle { reader.startSentence(chapter("A short line."), 0, 0) }
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    MaterialTheme { ReadAloudBar(reader, onSeek = {}, modifier = Modifier.height(HEADER_H)) }
                }
            }
            val buttons = listOf("Предыдущее предложение", "Пауза", "Следующее предложение",
                "Настройки озвучки", "Остановить чтение").map { label ->
                compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            }
            assertTrue(buttons.zipWithNext().all { (left, right) -> left.right <= right.left })
            compose.onNodeWithContentDescription("Остановить чтение").performClick()
            compose.runOnIdle { assertFalse(reader.active) }
        } finally { reader.close() }
    }

    @Test fun strictRetryKeepsTheFailedSentenceAndNeverSpeaksWithAndroid() {
        val language = Languages.ENGLISH
        val key = Kokoro.key(language)
        val prefs = app.getSharedPreferences("kokoro", 0)
        prefs.edit().putString(key, "af_alloy").putString("mode.$key", "STRICT").commit()
        val reader = ReadAloud(app, language = language)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            compose.runOnIdle { reader.startSentence(chapter("你好。再见。"), 0, 0) }
            compose.setContent { MaterialTheme { ReadAloudMessage(reader) } }
            compose.onNodeWithText("переход на Android отключён", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Повторить").assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertTrue(reader.canRetry)
                assertEquals(0, reader.position)
                assertFalse(reader.playing)
                assertNull(tts.lastSpokenText)
            }
        } finally {
            reader.close()
            prefs.edit().clear().commit()
        }
    }

    @Test fun returnToVoiceAndListenHereMoveOnlyOnePositionAtATime() {
        val language = Languages.ENGLISH
        ShadowTextToSpeech.addLanguageAvailability(language.locale)
        val reader = ReadAloud(app, trackAudio = false, language = language)
        val playback = MediaPlayback(app)
        val chapter = chapter("First line. Second line.")
        val book = BookEntity(title = "Test", author = "", fileName = "test", chapterCount = 1)
        val visible = listOf(WikiVisibleSpan(0, 12, 24))
        var scrolled: Pair<Int, Int>? = null
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            compose.runOnIdle {
                reader.startSentence(chapter, 0, 0)
                reader.pause()
            }
            compose.setContent {
                val nav = voiceNavigation(reader, playback, null, emptyList(), chapter, visible, book,
                    { b, c -> scrolled = b to c }, { _, _, _ -> error("Wrong chapter") }, {})
                MaterialTheme { Column { VoiceNavigationActions(nav) {} } }
            }
            compose.onNodeWithText("Следовать за голосом").performClick()
            compose.onNodeWithText("К голосу").assertIsEnabled().performClick()
            compose.runOnIdle {
                assertFalse(reader.followVoice)
                assertEquals(0 to 0, scrolled)
                assertFalse(reader.playing)
                assertEquals(0, reader.position)
                scrolled = null
            }
            compose.onNodeWithText("Слушать отсюда").assertIsEnabled().performClick()
            compose.runOnIdle {
                assertFalse(reader.followVoice)
                assertNull(scrolled)
                assertTrue(reader.playing)
                assertEquals(1, reader.position)
                assertEquals(12, reader.current?.start)
            }
        } finally {
            reader.changeFollow(true)
            reader.close()
        }
    }

    @Test fun unsupportedKokoroTextWaitsForAnExplicitFallbackChoice() {
        val language = Languages.ENGLISH
        val key = Kokoro.key(language)
        val prefs = app.getSharedPreferences("kokoro", 0)
        prefs.edit().putString(key, "af_alloy").putString("mode.$key", "STRICT").commit()
        ShadowTextToSpeech.addLanguageAvailability(language.locale)
        val reader = ReadAloud(app, language = language)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            compose.runOnIdle {
                // English Kokoro rejects this script locally, before creating a network request.
                assertTrue(reader.startListening(chapter("你好。"), 0, 0))
                assertFalse(reader.playing)
                assertNull(tts.lastSpokenText)
                val practice = checkNotNull(reader.listening)
                assertFalse(practice.canAnswer)
                practice.reveal()
                reader.replayWithoutText(practice.position)
                assertFalse(practice.visible)
                assertFalse(practice.finished)
                assertTrue(practice.reviewing)
                assertFalse(reader.playing)
                assertEquals("Kokoro", reader.voiceStatus)
                assertTrue(reader.message.contains("языка"))
                assertFalse(reader.message.contains(practice.current.text))
                assertNull(tts.lastSpokenText)
                assertEquals(Kokoro.Choice(Kokoro.Mode.STRICT, "af_alloy"), Kokoro.choice(app, language))
                prefs.edit().putString("mode.$key", "AUTO").commit()
                reader.voiceChanged()
                reader.resume()
                assertTrue(reader.playing)
                assertEquals("Android", reader.voiceStatus)
                assertFalse(checkNotNull(reader.listening).visible)
            }
        } finally {
            reader.close()
            prefs.edit().remove(key).remove("mode.$key").commit()
        }
    }
}
