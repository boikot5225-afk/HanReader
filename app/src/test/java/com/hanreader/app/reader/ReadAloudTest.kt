package com.hanreader.app.reader

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.TtsLog
import com.hanreader.app.epub.TxtBook
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.lang.Languages
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.ZhSegmenterTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.util.DataSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.Locale

/** Reading aloud sentence by sentence; Android's speech engine is simulated. Own sample text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadAloudTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val engine = ZhEngine(ZhSegmenterTest.dict, 0)
    private val chapter = ChapterBuilder.build(
        TxtBook("第一章\n那天晚上一直在下雨。“你来了？”他问。\n门开了！老板笑了笑……".toByteArray(), "x"), 0, engine
    )

    @Test fun kokoroErrorsNeverEchoNetworkData() {
        assertFalse(Kokoro.httpError(401).retry)
        assertTrue(Kokoro.httpError(503).retry)
        assertTrue(Kokoro.httpError(429).reason.contains("лимит"))
        assertTrue(Kokoro.httpError(429).reason.contains("очередь"))
        assertTrue(Kokoro.httpError(502).reason.contains("Kokoro"))
        assertTrue(Kokoro.failure(java.net.SocketTimeoutException()).retry)
        assertFalse(Kokoro.failure(java.io.IOException("secret")).reason.contains("secret"))
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun legacyKokoroPausesWithoutSpeakingAndroidAndAutoRetriesNextLine() {
        val lang = Languages.ENGLISH
        val key = Kokoro.key(lang)
        val prefs = app.getSharedPreferences("kokoro", 0)
        prefs.edit().putString(key, "af_alloy").commit()
        assertEquals(Kokoro.Mode.STRICT, Kokoro.choice(app, lang).mode)
        assertEquals(Kokoro.Mode.ANDROID, Kokoro.choice(app, Languages.CHINESE).mode)
        ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        val reader = ReadAloud(app, language = lang)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        try {
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            val mixed = ChapterBuilder.build(TxtBook("你好。\nHello there.".toByteArray(), "x"), 0, engine)
            reader.startSentence(mixed, 0, 0)
            assertTrue(reader.active)
            assertFalse(reader.playing)
            assertTrue(reader.message.contains("языка"))
            assertTrue(reader.canRetry)
            assertEquals("Kokoro · Alloy", reader.bookSource)
            reader.resume()
            assertFalse(reader.playing)
            assertEquals(0, reader.position)
            assertNull(tts.lastSpokenText)
            prefs.edit().putString("mode.$key", "AUTO").commit()
            reader.voiceChanged()
            reader.resume()
            assertTrue(reader.message.contains("Android"))
            assertFalse(reader.canRetry)
            assertEquals("Kokoro · Alloy → Android", reader.bookSource)
            assertEquals("Android", reader.voiceStatus)
            reader.next()
            assertTrue(reader.utteranceId.startsWith("net-"))
            assertEquals("", reader.message)
            Kokoro.configure(app, lang, Kokoro.Choice(Kokoro.Mode.ANDROID, "af_alloy"))
            assertEquals(Kokoro.Mode.ANDROID, Kokoro.choice(app, lang).mode)
        } finally {
            reader.close()
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun switchingLanguagesRestoresEachPlayersSettings() {
        ReadAloud(app, trackAudio = false, language = Languages.SPANISH).let { spanish ->
            assertTrue(spanish.followVoice)
            spanish.changeFollow(false)
            spanish.changeRate(1.2f)
            spanish.changePractice(SpeechMode.SINGLE, repetitions = 5, pauseSeconds = 2, repeatPauseSeconds = 3)
            spanish.toggleRepeat()
            spanish.close()
        }
        ReadAloud(app, trackAudio = false, language = Languages.CHINESE).let { chinese ->
            assertTrue(chinese.followVoice)
            assertEquals(1.0f, chinese.rate, 0.001f)
            assertFalse(chinese.repeat)
            chinese.changeRate(0.8f)
            chinese.changePractice(SpeechMode.CONTINUOUS, repetitions = 2, pauseSeconds = 5, repeatPauseSeconds = 0)
            chinese.close()
        }
        ReadAloud(app, trackAudio = false, language = Languages.SPANISH).let { spanish ->
            assertFalse(spanish.followVoice)
            assertEquals(1.2f, spanish.rate, 0.001f)
            assertEquals(SpeechMode.SINGLE, spanish.mode)
            assertTrue(spanish.repeat)
            assertEquals(5, spanish.repetitions)
            assertEquals(2, spanish.pauseSeconds)
            assertEquals(3, spanish.repeatPauseSeconds)
            spanish.close()
        }
        ReadAloud(app, trackAudio = false, language = Languages.CHINESE).let { chinese ->
            assertEquals(0.8f, chinese.rate, 0.001f)
            assertEquals(SpeechMode.CONTINUOUS, chinese.mode)
            assertFalse(chinese.repeat)
            assertEquals(2, chinese.repetitions)
            assertEquals(5, chinese.pauseSeconds)
            assertEquals(0, chinese.repeatPauseSeconds)
            chinese.close()
        }
        ReadAloud(app, trackAudio = false, language = Languages.ENGLISH).let { english ->
            assertEquals(1.0f, english.rate, 0.001f)
            assertEquals(SpeechMode.CONTINUOUS, english.mode)
            assertFalse(english.repeat)
            english.close()
        }
    }

    @Test
    fun oldSettingsAreTheBaselineWithoutLinkingTheLanguageProfiles() {
        val legacy = app.getSharedPreferences("read_aloud", Context.MODE_PRIVATE)
        legacy.edit().putFloat("rate", 0.8f).putString("mode", "REPEAT").putInt("repetitions", 5)
            .putInt("sentence_pause", 2).putInt("pause_seconds", 3).commit()

        ReadAloud(app, trackAudio = false, language = Languages.CHINESE).let { chinese ->
            assertTrue(chinese.repeat)
            chinese.changeRate(0.6f)
            chinese.toggleRepeat()
            chinese.close()
        }
        ReadAloud(app, trackAudio = false, language = Languages.SPANISH).let { spanish ->
            assertEquals(0.8f, spanish.rate, 0.001f)
            assertEquals(SpeechMode.CONTINUOUS, spanish.mode)
            assertTrue(spanish.repeat)
            assertEquals(5, spanish.repetitions)
            assertEquals(2, spanish.pauseSeconds)
            assertEquals(3, spanish.repeatPauseSeconds)
            spanish.close()
        }
        ReadAloud(app, trackAudio = false, language = Languages.CHINESE).let { chinese ->
            assertEquals(0.6f, chinese.rate, 0.001f)
            assertFalse(chinese.repeat)
            assertEquals(5, chinese.repetitions)
            chinese.close()
        }
    }

    @Test
    fun sentencesOfAChapter() {
        val list = Sentences.of(chapter)
        assertEquals(listOf("第一章", "那天晚上一直在下雨。", "“你来了？”", "他问。", "门开了！", "老板笑了笑……"), list.map { it.text })
        // Each sentence points back into its paragraph.
        list.forEach { s -> assertEquals(s.text, (chapter.blocks[s.block] as ReaderBlock.Text).text.substring(s.start, s.end)) }
        // The reader finds the containing sentence and keeps its source offsets.
        val second = list[2]
        assertEquals(2, Sentences.startAt(list, second.block, second.start + 1))
        assertEquals(list.size, Sentences.startAt(list, 99, 0))
    }

    @Test
    fun startsAtTheVisibleWord() {
        val sentence = Sentences.of(chapter)[1]
        val visible = Sentences.fromPosition(sentence, sentence.start + 5)
        assertEquals(sentence.start + 5, visible.start)
        assertEquals(sentence.text.drop(5), visible.text)
        assertEquals(sentence, Sentences.fromPosition(sentence, sentence.start))
    }

    @Test
    fun sentenceButtonsMoveByWholeSentences() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        val sentences = Sentences.of(chapter)
        val sentence = sentences[1]
        reader.onChapterEnd = {}
        reader.start(chapter, sentence.block, sentence.start + 5)
        assertEquals(sentence.text.drop(5), tts.lastSpokenText)
        reader.pause()
        reader.next()
        assertEquals(sentences[2], reader.current)
        assertEquals(2, reader.position)
        assertEquals(sentences.size, reader.total)
        reader.previous()
        assertEquals(sentence, reader.current)
        // "Read from here" starts at the beginning of the word's sentence.
        reader.startSentence(chapter, sentence.block, sentence.start + 5)
        assertEquals(sentence.text, tts.lastSpokenText)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun earlyRangesWaitForPlaybackAndTheirFrames() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        val looper = shadowOf(Looper.getMainLooper())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.idle()
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        val id = reader.utteranceId
        val callback = tts.utteranceProgressListener
        callback.onBeginSynthesis(id, 16_000, 2, 1)
        callback.onRangeStart(id, 0, 2, 0)
        callback.onRangeStart(id, 2, 4, 12_000)
        callback.onRangeStart(id, 4, 6, 16_000)
        looper.idle()
        assertNull(reader.audible)
        assertNull(reader.word)

        callback.onStart(id)
        looper.idle()
        assertEquals(sentence, reader.audible)
        assertEquals(sentence.start until sentence.start + 2, reader.word)
        looper.idleFor(Duration.ofMillis(749))
        assertEquals(sentence.start until sentence.start + 2, reader.word)
        looper.idleFor(Duration.ofMillis(1))
        assertEquals((sentence.start + 2) until (sentence.start + 4), reader.word)

        reader.pause()
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals((sentence.start + 2) until (sentence.start + 4), reader.word)
        reader.resume()
        assertEquals(sentence.text.drop(2), tts.lastSpokenText)
        assertNull(reader.audible)
        callback.onStart(id)
        looper.idle()
        assertNull(reader.audible)

        // Invalid frame numbers leave the estimated highlight running.
        val resumed = reader.utteranceId
        callback.onBeginSynthesis(resumed, 16_000, 2, 1)
        callback.onStart(resumed)
        callback.onRangeStart(resumed, 0, 2, 0)
        callback.onRangeStart(resumed, 2, 4, 0)
        looper.idle()
        assertEquals(sentence.text.drop(2), reader.audible?.text)
        assertTrue(reader.estimatedTracking)
        val estimated = reader.word!!.first
        looper.idleFor(Duration.ofMillis(900))
        assertTrue(reader.word!!.first > estimated)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun failedRecordingStillTracksDirectSpeechWithoutWordCallbacks() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        val looper = shadowOf(Looper.getMainLooper())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.idle()
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        val recording = reader.utteranceId
        val callback = tts.utteranceProgressListener
        callback.onError(recording, TextToSpeech.ERROR_SYNTHESIS)
        looper.idle()
        val live = initializeLatestEngine()
        assertEquals(sentence.text, live.lastSpokenText)
        assertNull(reader.word)

        val direct = reader.utteranceId
        callback.onStart(recording)
        looper.idle()
        assertNull(reader.word)
        live.utteranceProgressListener.onStart(direct)
        looper.idle()
        assertTrue(reader.estimatedTracking)
        val first = reader.word!!.first
        looper.idleFor(Duration.ofMillis(1_100))
        assertTrue(reader.word!!.first > first)

        // Engines can send a real range even without reporting a synthesis sample rate.
        live.utteranceProgressListener.onRangeStart(direct, 2, 4, 0)
        looper.idle()
        assertFalse(reader.estimatedTracking)
        assertEquals((sentence.start + 2) until (sentence.start + 4), reader.word)
        reader.pause()
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals((sentence.start + 2) until (sentence.start + 4), reader.word)
        reader.close()
    }

    @Implements(TextToSpeech::class)
    class ManualTtsShadow : ShadowTextToSpeech() {
        @Implementation
        override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String?): Int =
            super.speak(text, queueMode, params, null)
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun stalledChinesePrefetchReconnectsAndReadsTheNextParagraph() {
        val first = "很快一个多月过去，国庆后的第一天，侯贵平来到六年级上课，看到最后排空了一个位子，那里原本坐着一个叫葛丽的胖女孩，便随口问：“葛丽没来吗？”"
        val second = "班长王雪梅小声地回答：“她生病请假了。”"
        val third = "侯贵平不以为意。"
        val excerpt = ChapterBuilder.build(TxtBook("$first\n$second\n$third".toByteArray(), "x"), 0, engine)
        val (reader, recording) = newManualReader(trackAudio = true)
        val looper = shadowOf(Looper.getMainLooper())
        try {
            assertEquals(listOf(first, second, third), Sentences.of(excerpt, Languages.CHINESE).map { it.text })
            reader.startSentence(excerpt, 0, 0)
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(recording.lastSynthesizeToFile.absolutePath),
                ShadowMediaPlayer.MediaInfo(500, 0))
            finishCurrent(reader, recording)
            looper.idleFor(Duration.ofMillis(600))
            assertEquals(second, reader.current?.text)
            val stuckRecording = reader.utteranceId
            assertTrue(stuckRecording.startsWith("rec-"))

            // The engine accepts the recording but never completes it. The same client cannot play it.
            recording.lastSynthesizeToFile.writeBytes(ByteArray(44))
            recording.utteranceProgressListener.onBeginSynthesis(stuckRecording, 44_100, 2, 1)
            recording.utteranceProgressListener.onAudioAvailable(stuckRecording, ByteArray(80))
            looper.idleFor(Duration.ofMillis(100))
            recording.utteranceProgressListener.onAudioAvailable(stuckRecording, ByteArray(50))
            looper.idleFor(Duration.ofSeconds(16))
            val diagnostic = TtsLog.lines().last { "диагностика $stuckRecording (запись не готова" in it }
            assertTrue("аудиоблоков=2 байт=130" in diagnostic)
            assertTrue("WAV=44 байт" in diagnostic)
            assertTrue("первоеАудио=+" in diagnostic && "последнееАудио=+" in diagnostic && "конец=∅" in diagnostic)
            val live = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            assertTrue(live !== recording)
            assertTrue(recording.spokenTextList.isEmpty())
            assertTrue(reader.playing)
            val breakAt = second.indexOf('她') + 1
            reader.nextSpeechPageStart = { breakAt.takeIf { end -> it.text == second && end > it.start } }
            live.onInitListener.onInit(TextToSpeech.SUCCESS)
            looper.idle()
            assertEquals(second.take(breakAt), live.lastSpokenText)

            recording.utteranceProgressListener.onDone(stuckRecording)
            looper.idle()
            finishCurrent(reader, live)
            assertEquals(second.drop(breakAt), live.lastSpokenText)
            finishCurrent(reader, live)
            assertEquals(listOf(second.take(breakAt), second.drop(breakAt), third), live.spokenTextList)
        } finally {
            reader.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun synthesisErrorDuringPrefetchLetsTheCurrentSentenceFinishAndDoesNotRecordAgain() {
        val (reader, recording) = newManualReader(trackAudio = true)
        val looper = shadowOf(Looper.getMainLooper())
        val sentences = Sentences.of(chapter, Languages.CHINESE)
        val first = sentences[0]
        val second = sentences[1]
        try {
            reader.startSentence(chapter, first.block, first.start)
            val firstFile = recording.lastSynthesizeToFile
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(firstFile.absolutePath),
                ShadowMediaPlayer.MediaInfo(500, 0))
            finishCurrent(reader, recording)
            looper.idleFor(Duration.ofMillis(100))
            val prefetchedFile = recording.lastSynthesizeToFile
            assertTrue(firstFile != prefetchedFile)

            recording.utteranceProgressListener.onError("rec-2-1", TextToSpeech.ERROR_SYNTHESIS)
            looper.idle()
            assertEquals(0, reader.position)
            assertEquals(first, reader.audible)
            assertTrue(reader.playing)
            assertFalse(prefetchedFile.exists())

            looper.idleFor(Duration.ofMillis(600))
            assertEquals(1, reader.position)
            assertEquals(prefetchedFile, recording.lastSynthesizeToFile)
            val live = initializeLatestEngine()
            assertTrue(live !== recording)
            assertEquals(listOf(second.text), live.spokenTextList)
            finishCurrent(reader, live)
            assertEquals(sentences[2].text, live.lastSpokenText)
        } finally {
            reader.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun missingInitializationPausesAndALateCallbackDoesNotRestartPlayback() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        val looper = shadowOf(Looper.getMainLooper())
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        looper.idleFor(Duration.ofSeconds(13))
        assertTrue(reader.active)
        assertFalse(reader.playing)
        assertTrue(reader.message.contains("не отвечает"))

        initializeLatestEngine()
        assertTrue(tts.spokenTextList.isEmpty())
        reader.resume()
        assertEquals(sentence.text, tts.lastSpokenText)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun missingStartRetriesShorterThenReopensEngineOnPlay() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        val stale = reader.utteranceId
        looper.idleFor(Duration.ofSeconds(13))
        val retry = initializeLatestEngine()
        val shortened = retry.lastSpokenText
        assertTrue(shortened.length < sentence.text.length)
        assertTrue(sentence.text.startsWith(shortened))
        assertEquals(listOf(sentence.text), tts.spokenTextList)
        tts.utteranceProgressListener.onDone(stale)
        looper.idleFor(Duration.ofSeconds(13))
        assertEquals(1, reader.position)
        assertEquals(listOf(shortened), retry.spokenTextList)
        assertFalse(reader.playing)
        assertTrue(reader.message.contains("не отвечает"))

        reader.resume()
        val reopened = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        assertTrue(reopened !== retry)
        retry.onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.idle()
        assertTrue(reopened.spokenTextList.isEmpty())
        reopened.onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.idle()
        assertEquals(shortened, reopened.lastSpokenText)
        repeat(sentence.text.length) { if (reader.position == 1) finishCurrent(reader, reopened) }
        assertEquals(sentence.text.filter(Char::isLetterOrDigit),
            reopened.spokenTextList.dropLast(1).joinToString("").filter(Char::isLetterOrDigit))
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun missingCompletionRestartsAtTheLastConfirmedWord() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        val list = Sentences.of(chapter)
        val sentence = list[1]
        reader.start(chapter, sentence.block, sentence.start)
        val callback = tts.utteranceProgressListener
        val id = reader.utteranceId
        callback.onStart(id)
        callback.onRangeStart(id, 2, 4, 0)
        looper.idle()
        assertEquals(sentence.start + 2, reader.confirmedOffset)
        looper.idleFor(Duration.ofSeconds(22))
        val retry = initializeLatestEngine()
        val remaining = sentence.text.drop(2)
        val shortened = retry.lastSpokenText
        assertTrue(shortened.length < remaining.length && remaining.startsWith(shortened))

        repeat(remaining.length) { if (reader.position == 1) finishCurrent(reader, retry) }
        assertEquals(remaining.filter(Char::isLetterOrDigit),
            retry.spokenTextList.dropLast(1).joinToString("").filter(Char::isLetterOrDigit))
        assertEquals(list[2].text, retry.lastSpokenText)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun unexpectedStopRetriesButOldStopCannotInterruptNewSpeech() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        val callback = tts.utteranceProgressListener
        val old = reader.utteranceId
        callback.onStop(old, true)
        looper.idle()
        val retry = initializeLatestEngine()
        callback.onStop(old, true)
        looper.idle()
        assertTrue(reader.playing)
        assertTrue(sentence.text.startsWith(retry.lastSpokenText))
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun chineseSynthesisErrorCanFinishTheSentenceInPieces() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        val list = Sentences.of(chapter)
        val sentence = list[1]
        reader.start(chapter, sentence.block, sentence.start)
        tts.utteranceProgressListener.onError(reader.utteranceId, TextToSpeech.ERROR_SYNTHESIS)
        looper.idle()
        val retry = initializeLatestEngine()
        assertTrue(retry.lastSpokenText.length < sentence.text.length)
        repeat(sentence.text.length) { if (reader.position == 1) finishCurrent(reader, retry) }
        assertEquals(list[2].text, retry.lastSpokenText)
        assertEquals(sentence.text.filter(Char::isLetterOrDigit),
            retry.spokenTextList.dropLast(1).joinToString("").filter(Char::isLetterOrDigit))
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun pageBreakBeforeChinesePunctuationDoesNotAskTheEngineToReadPunctuationAlone() {
        val (reader, tts) = newManualReader()
        val list = Sentences.of(chapter)
        val sentence = list[1]
        reader.nextSpeechPageStart = { (sentence.end - 1).takeIf { end -> end in (it.start + 1) until it.end } }
        reader.start(chapter, sentence.block, sentence.start)
        assertEquals(sentence.text.dropLast(1), tts.lastSpokenText)
        finishCurrent(reader, tts)
        assertEquals(list[2].text, tts.lastSpokenText)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun recordedSpeechFallingSilentAfterPlaybackStartsFallsBackToDirectSpeech() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        val looper = shadowOf(Looper.getMainLooper())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.idle()
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(tts.lastSynthesizeToFile.absolutePath),
            ShadowMediaPlayer.MediaInfo(12_000, 0))
        lateinit var player: ShadowMediaPlayer
        ShadowMediaPlayer.setCreateListener { _, shadow -> player = shadow }
        try {
            finishCurrent(reader, tts)
            looper.idleFor(Duration.ofMillis(200))
            assertEquals(sentence, reader.audible)
            player.doStop()
            looper.idleFor(Duration.ofSeconds(6))
            assertEquals(listOf(sentence.text), initializeLatestEngine().spokenTextList)
            assertEquals(1, reader.position)
        } finally {
            reader.close()
            ShadowMediaPlayer.setCreateListener(null)
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun directVoiceWithWholeSentenceMarkersContinuesOntoTheNextPageBeforeFinishingTheSentence() {
        val (reader, tts) = newManualReader()
        val sentence = Sentences.of(chapter)[1]
        val cut = sentence.start + 6
        val pages = listOf(
            Page(listOf(PageItem.Lines(sentence.block, 0..0, false)), sentence.block, 6, sentence.start),
            Page(listOf(PageItem.Lines(sentence.block, 1..1, false)), sentence.block, 4, cut)
        )
        reader.nextSpeechPageStart = { Paginator.nextSpeechPageStart(pages, it) }
        reader.changePractice(mode = SpeechMode.SINGLE)
        reader.start(chapter, sentence.block, sentence.start)
        assertEquals(sentence.text.take(6), tts.lastSpokenText)
        val firstPartId = reader.utteranceId
        val callback = tts.utteranceProgressListener
        val looper = shadowOf(Looper.getMainLooper())
        callback.onStart(firstPartId)
        callback.onRangeStart(firstPartId, 0, 6, 0)
        looper.idle()
        assertTrue(reader.estimatedTracking)
        val first = reader.word!!.first
        looper.idleFor(Duration.ofMillis(850))
        assertTrue(reader.word!!.first > first)

        finishCurrent(reader, tts)
        assertTrue(reader.playing)
        assertFalse(reader.sentenceFinished)
        assertEquals(sentence.text.drop(6), tts.lastSpokenText)
        callback.onStart(reader.utteranceId)
        looper.idle()
        assertEquals(1, Paginator.pageFor(pages, reader.audible!!.block, reader.confirmedOffset!!))
        finishCurrent(reader, tts)
        assertTrue(reader.sentenceFinished)
        assertFalse(reader.playing)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun singleSentenceStopsAfterIt() {
        val (reader, tts) = newManualReader()
        val list = Sentences.of(chapter)
        val sentence = list[1]
        reader.changePractice(mode = SpeechMode.SINGLE)
        reader.start(chapter, sentence.block, sentence.start)
        finishCurrent(reader, tts)
        assertFalse(reader.playing)
        assertTrue(reader.sentenceFinished)
        assertEquals(1, tts.spokenTextList.size)
        reader.resume()
        assertEquals(list[2].text, tts.lastSpokenText)
        reader.replaySentence()
        assertEquals(list[2].text, tts.lastSpokenText)
        assertFalse(reader.sentenceFinished)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun repeatsWaitAndKeepTheNextSentenceUnplayedUntilPlay() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        val list = Sentences.of(chapter)
        val sentence = list[1]
        reader.changePractice(SpeechMode.SINGLE, repetitions = 2, repeatPauseSeconds = 1)
        reader.toggleRepeat()
        reader.start(chapter, sentence.block, sentence.start)
        finishCurrent(reader, tts)
        assertTrue(reader.practicePause)
        looper.idleFor(Duration.ofMillis(999))
        assertEquals(listOf(sentence.text), tts.spokenTextList)
        reader.pause()
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals(listOf(sentence.text), tts.spokenTextList)
        reader.resume()
        assertEquals(List(2) { sentence.text }, tts.spokenTextList)
        finishCurrent(reader, tts)
        assertTrue(reader.sentenceFinished)
        assertFalse(reader.playing)
        looper.idleFor(Duration.ofSeconds(2))
        assertEquals(List(2) { sentence.text }, tts.spokenTextList)
        reader.resume()
        assertEquals(list[2].text, tts.lastSpokenText)
        reader.close()

        ReadAloud(app, trackAudio = false).also { restored ->
            assertEquals(SpeechMode.SINGLE, restored.mode)
            assertTrue(restored.repeat)
            assertEquals(2, restored.repetitions)
            assertEquals(1, restored.repeatPauseSeconds)
            restored.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun repeatButtonRepeatsThenReadingGoesOn() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        val list = Sentences.of(chapter)
        reader.changePractice(SpeechMode.CONTINUOUS, repetitions = 2, repeatPauseSeconds = 1)
        reader.toggleRepeat()
        reader.start(chapter, list[1].block, list[1].start)
        finishCurrent(reader, tts)
        looper.idleFor(Duration.ofSeconds(1))
        finishCurrent(reader, tts)
        assertEquals(listOf(list[1].text, list[1].text, list[2].text), tts.spokenTextList)

        // Until the button is off: turning it off during the pause goes on at once.
        reader.changePractice(repetitions = 0)
        finishCurrent(reader, tts)
        looper.idleFor(Duration.ofSeconds(1))
        finishCurrent(reader, tts)
        looper.idleFor(Duration.ofSeconds(1))
        finishCurrent(reader, tts)
        assertTrue(reader.practicePause)
        assertEquals(List(3) { list[2].text }, tts.spokenTextList.drop(2))
        reader.toggleRepeat()
        assertFalse(reader.practicePause)
        assertEquals(list[3].text, tts.lastSpokenText)
        reader.close()
    }

    @Test
    fun sleepTimerAtTheChapterEndPausesInsteadOfTurningThePage() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        var chapterEnded = 0
        reader.onChapterEnd = { chapterEnded++ }
        val list = Sentences.of(chapter)
        reader.setSleep(ReadAloud.SLEEP_CHAPTER)
        reader.start(chapter, list.last().block, list.last().start)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, chapterEnded)
        assertTrue(reader.active)
        assertFalse(reader.playing)
        assertEquals(0, reader.sleepMinutes)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun continuousPracticePauseCompletesOnItsOwn() {
        val (reader, tts) = newManualReader()
        val list = Sentences.of(chapter)
        reader.changePractice(pauseSeconds = 1)
        reader.start(chapter, list[1].block, list[1].start)
        finishCurrent(reader, tts)
        assertTrue(reader.practicePause)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertFalse(reader.practicePause)
        assertEquals(list[2].text, tts.lastSpokenText)
        reader.close()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun trackedVoiceWithoutMarkersMovesWithPlaybackAndResumesTheSameAudio() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        val looper = shadowOf(Looper.getMainLooper())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        looper.idle()
        val sentence = Sentences.of(chapter)[1]
        reader.start(chapter, sentence.block, sentence.start)
        val recording = tts.lastSynthesizeToFile
        assertEquals(sentence.text, tts.lastSynthesizeToFileText)
        assertNull(reader.audible)

        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(recording.absolutePath),
            ShadowMediaPlayer.MediaInfo(3_000, 0))
        finishCurrent(reader, tts)
        looper.idleFor(Duration.ofMillis(100))
        val first = reader.word!!.first
        assertTrue(reader.estimatedTracking)
        looper.idleFor(Duration.ofMillis(1_200))
        assertTrue(reader.word!!.first > first)

        // The next sentence is recorded while this one plays.
        assertEquals(Sentences.of(chapter)[2].text, tts.lastSynthesizeToFileText)
        val prefetched = tts.lastSynthesizeToFile

        reader.pause()
        val paused = reader.word
        looper.idleFor(Duration.ofSeconds(1))
        assertEquals(paused, reader.word)
        reader.resume()
        assertEquals(prefetched, tts.lastSynthesizeToFile)
        looper.idleFor(Duration.ofMillis(250))
        assertTrue(reader.word!!.first >= paused!!.first)
        reader.close()
        assertFalse(recording.exists())
        assertFalse(prefetched.exists())
    }

    @Test
    fun timelineUsesNativeAudioFramesWhenTheyCoverTheWords() {
        val tokens = listOf(
            RToken("银行", "", com.hanreader.app.zh.TokenKind.HAN, 10, 12, true),
            RToken("门口", "", com.hanreader.app.zh.TokenKind.HAN, 12, 14, true)
        )
        val speech = Spoken(0, 0, 10, 15, "银行门口。")
        val timeline = SpeechTimeline.create(speech, tokens, 16_000,
            listOf(SpeechMarker(800, 10..11), SpeechMarker(12_800, 12..13)), 1_500)
        assertFalse(timeline.estimated)
        assertNull(timeline.wordAt(49))
        assertEquals(10..11, timeline.wordAt(799))
        assertEquals(12..13, timeline.wordAt(800))
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun latinDirectSpeechWaitsForWordMarkersAndGroupsContractions() {
        val looper = shadowOf(Looper.getMainLooper())
        for ((language, text) in latinSamples) {
            val (reader, tts) = newManualReader(language)
            val chapter = latinChapter(text)
            val sentence = Sentences.of(chapter, language)[1]
            val words = speechWords(sentence, (chapter.blocks[0] as ReaderBlock.Text).tokens)
            reader.start(chapter, sentence.block, sentence.start)
            val id = reader.utteranceId
            val callback = tts.utteranceProgressListener
            callback.onStart(id)
            looper.idleFor(Duration.ofMillis(900))
            assertEquals(sentence, reader.audible)
            assertNull(reader.word)
            assertNull(reader.confirmedOffset)
            // Some engines report only part of a word.
            callback.onRangeStart(id, 0, 2, 0)
            looper.idle()
            assertEquals(words[0], reader.word)
            assertFalse(reader.estimatedTracking)
            val next = words[1].first - sentence.start
            callback.onRangeStart(id, next, next + 1, 200)
            callback.onRangeStart(id, 0, 1, 300)
            looper.idle()
            assertEquals(words[1], reader.word)
            assertEquals(words[1].first, reader.confirmedOffset)
            reader.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun latinSilentRecordingAndPrematureCompletionNeverSkipText() {
        val looper = shadowOf(Looper.getMainLooper())
        for ((language, text) in latinSamples) {
            val (reader, tts) = newManualReader(language, trackAudio = true)
            val chapter = latinChapter(text)
            val sentence = Sentences.of(chapter, language)[1]
            reader.start(chapter, sentence.block, sentence.start)
            val recording = tts.lastSynthesizeToFile
            // A correctly formatted PCM file with 100 ms of silence.
            val dataSize = 1_600 * 2
            recording.writeBytes(ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(dataSize)
            }.array())
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(recording.absolutePath), ShadowMediaPlayer.MediaInfo(100, 0))
            finishCurrent(reader, tts)
            assertEquals(listOf(sentence.text), tts.spokenTextList)
            assertEquals(1, reader.position)
            // Another engine failure: onDone without beginning playback.
            tts.utteranceProgressListener.onDone(reader.utteranceId)
            looper.idle()
            val retry = initializeLatestEngine()
            assertEquals(listOf(sentence.text), retry.spokenTextList)
            assertEquals(1, reader.position)
            finishCurrent(reader, retry)
            assertEquals(2, reader.position)
            reader.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun latinSpeechWithoutWordTimingsFollowsPagesAtSpokenFragmentBoundaries() {
        val looper = shadowOf(Looper.getMainLooper())
        for ((language, text) in latinSamples) {
            val (reader, tts) = newManualReader(language, trackAudio = true)
            val chapter = latinChapter(text)
            val sentence = Sentences.of(chapter, language)[1]
            val cut = sentence.start + sentence.text.indexOf(' ') + 1
            val pages = listOf(
                Page(listOf(PageItem.Lines(0, 0..0, false)), 0, 5, 0),
                Page(listOf(PageItem.Lines(0, 1..1, false)), 0, 20, cut)
            )
            reader.nextSpeechPageStart = { Paginator.nextSpeechPageStart(pages, it) }
            reader.start(chapter, sentence.block, sentence.start)
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(tts.lastSynthesizeToFile.absolutePath),
                ShadowMediaPlayer.MediaInfo(3_000, 0))
            finishCurrent(reader, tts)
            assertEquals(sentence.text.take(cut - sentence.start), tts.lastSpokenText)
            tts.utteranceProgressListener.onStart(reader.utteranceId)
            looper.idleFor(Duration.ofMillis(700))
            assertEquals(0, Paginator.pageFor(pages, 0, reader.audible!!.start))
            assertNull(reader.word)
            finishCurrent(reader, tts)
            tts.utteranceProgressListener.onStart(reader.utteranceId)
            looper.idle()
            assertEquals(sentence.text.drop(cut - sentence.start), tts.lastSpokenText)
            assertEquals(1, Paginator.pageFor(pages, 0, reader.audible!!.start))
            assertEquals(1, reader.position)
            reader.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun longLatinSentenceFitsAndroidRequestsAndKeepsItsPlaceInPractice() {
        val (reader, tts) = newManualReader(Languages.ENGLISH, trackAudio = true)
        val text = "Continue ".repeat(600) + "here."
        val chapter = latinChapter(text)
        reader.changePractice(mode = SpeechMode.SINGLE)
        reader.start(chapter, 0, 0)
        assertTrue(tts.lastSpokenText.length <= TextToSpeech.getMaxSpeechInputLength())
        assertTrue(tts.lastSpokenText.endsWith("Continue"))
        finishCurrent(reader, tts)
        assertTrue(reader.playing)
        assertEquals(0, reader.position)
        assertEquals(text, tts.spokenTextList.joinToString(" "))
        finishCurrent(reader, tts)
        assertTrue(reader.sentenceFinished)
        assertFalse(reader.playing)
        reader.close()
    }

    @Test
    fun phraseHighlightingDoesNotInventMissingLatinWordTimings() {
        for ((language, text) in latinSamples) {
            val chapter = latinChapter(text)
            val sentence = Sentences.of(chapter, language)[1]
            val tokens = (chapter.blocks[0] as ReaderBlock.Text).tokens
            val words = speechWords(sentence, tokens)
            val sparseMarkers = listOf(SpeechMarker(100, words.first()), SpeechMarker(1_500, words.last()))
            val sparse = SpeechTimeline.create(sentence, tokens, 1_000, sparseMarkers, 2_000, estimateWords = false)
            assertTrue(sparse.estimated)
            assertNull(sparse.wordAt(1_550))
            val allMarkers = words.mapIndexed { i, range -> SpeechMarker(100 + i * 300, range) }
            val precise = SpeechTimeline.create(sentence, tokens, 1_000, allMarkers, 2_000, estimateWords = false)
            assertFalse(precise.estimated)
            assertEquals(words[1], precise.wordAt(400))
        }
    }

    @Test
    fun recordingThatOnlyReportsBroadRangesOrOmitsTheLastWordStillTracksTheEnd() {
        val tokens = listOf("银行", "门口", "天气", "晴朗").mapIndexed { i, text ->
            RToken(text, "", com.hanreader.app.zh.TokenKind.HAN, i * 2, i * 2 + 2, true)
        }
        val speech = Spoken(0, 0, 0, 9, "银行门口天气晴朗。")
        val broadRanges = listOf(SpeechMarker(0, 0..3), SpeechMarker(1_000, 4..7))
        val missingEnd = listOf(SpeechMarker(0, 0..1), SpeechMarker(500, 2..3), SpeechMarker(1_000, 4..5))
        for (markers in listOf(broadRanges, missingEnd)) {
            val timeline = SpeechTimeline.create(speech, tokens, 1_000, markers, 2_000)
            assertTrue(timeline.estimated)
            assertEquals(0..1, timeline.wordAt(0))
            assertEquals(6..7, timeline.wordAt(1_900))
        }
    }

    @Test
    fun timelineWithoutMarkersFollowsTheSilencesOfTheRecording() {
        val rate = 1_000
        val samples = ShortArray(2_000) { i -> if (i < 100 || i in 800 until 1_000 || i >= 1_900) 0 else 3_000 }
        val pauses = WavPauses.of(samples, rate)!!
        assertEquals(100, pauses.speechStartMs)
        assertEquals(1_900, pauses.speechEndMs)
        assertEquals(listOf(800 until 1_000), pauses.gaps)

        val tokens = listOf(
            RToken("银行", "", com.hanreader.app.zh.TokenKind.HAN, 10, 12, true),
            RToken("门口", "", com.hanreader.app.zh.TokenKind.HAN, 13, 15, true)
        )
        val timeline = SpeechTimeline.create(Spoken(0, 0, 10, 16, "银行，门口。"), tokens, 0, emptyList(), 2_000, pauses = pauses)
        assertTrue(timeline.estimated)
        assertEquals(10..11, timeline.wordAt(999))
        assertEquals(13..14, timeline.wordAt(1_000))
    }

    private val latinSamples = listOf(
        Languages.ENGLISH to "Ready. Don't open the door! Wait.",
        Languages.SPANISH to "Listo. Dámelo esta noche. Espera."
    )

    private fun latinChapter(text: String): ChapterContent {
        val tokens = Regex("[\\p{L}']+").findAll(text).map {
            RToken(it.value, "", TokenKind.HAN, it.range.first, it.range.last + 1, true)
        }.toList()
        return ChapterContent(0, "Test", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
    }

    private fun newManualReader(language: LanguageInfo = Languages.CHINESE, trackAudio: Boolean = false): Pair<ReadAloud, ShadowTextToSpeech> {
        ShadowTextToSpeech.addLanguageAvailability(language.locale)
        val reader = ReadAloud(app, trackAudio = trackAudio, language = language)
        return reader to initializeLatestEngine()
    }

    private fun initializeLatestEngine(): ShadowTextToSpeech {
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        return tts
    }

    private fun finishCurrent(reader: ReadAloud, tts: ShadowTextToSpeech) {
        val id = reader.utteranceId
        tts.utteranceProgressListener.onStart(id)
        tts.utteranceProgressListener.onDone(id)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun headphonesUnpluggedDuringAnInterruptionCancelAutomaticListeningResume() {
        val (reader, _) = newManualReader()
        try {
            assertTrue(reader.startListening(chapter, 0, 0))
            val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val focus = shadowOf(audio).lastAudioFocusRequest.listener
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertFalse(reader.playing)
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertTrue(reader.playing)

            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            shadowOf(Looper.getMainLooper()).idle()
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(reader.playing)
            reader.resume()
            assertTrue(reader.playing)
        } finally { reader.close() }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun lateAudioFocusGainAfterStopCannotBypassTheNextFocusRequest() {
        val (reader, _) = newManualReader()
        val audio = shadowOf(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
        try {
            assertTrue(reader.startListening(chapter, 0, 0))
            val focus = audio.lastAudioFocusRequest.listener
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            reader.stop()
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(reader.playing)

            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            reader.startSentence(chapter, 0, 0)
            assertFalse(reader.playing)
            val rejected = audio.lastAudioFocusRequest.listener
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            reader.resume()
            assertFalse(reader.playing)
            rejected.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            reader.resume()
            assertFalse(reader.playing)

            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            reader.resume()
            assertTrue(reader.playing)
            val current = audio.lastAudioFocusRequest.listener
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertTrue(reader.playing)
            current.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertFalse(reader.playing)
            current.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            reader.resume()
            assertFalse(reader.playing)
        } finally {
            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            reader.close()
        }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun listeningHidesTheWordsAndRecordsOnlyAnExplicitUnaidedAnswer() {
        val (reader, tts) = newManualReader()
        val parts = Sentences.of(chapter)
        val line = parts[1]
        val reports = mutableListOf<Triple<Spoken, Boolean, Int>>()
        val record: (Spoken, Boolean, Int) -> Unit = { s, ok, repeats -> reports.add(Triple(s, ok, repeats)) }
        try {
            assertTrue(reader.startListening(chapter, line.block, line.start + 1))
            val practice = checkNotNull(reader.listening)
            assertEquals(line, practice.current)
            assertFalse(reader.mediaText.contains(line.text))
            assertFalse(practice.visible)
            practice.answer(true, record)
            assertTrue(reports.isEmpty())
            finishCurrent(reader, tts)
            assertFalse(reader.playing)
            assertTrue(practice.canAnswer)
            reader.replaySentence()
            assertFalse(practice.canAnswer)
            finishCurrent(reader, tts)
            practice.answer(false, record)
            assertTrue(practice.visible)
            practice.answer(true, record)
            reader.voiceChanged()
            reader.resume()
            assertEquals(parts[2], practice.current)
            assertFalse(practice.visible)
            practice.reveal()
            finishCurrent(reader, tts)
            practice.answer(true, record)
            reader.replaySentence()
            finishCurrent(reader, tts)
            assertFalse(practice.canAnswer)
            assertEquals(listOf(Triple(line, false, 1)), reports)
            reader.stop()
            assertNull(reader.listening)
        } finally { reader.close() }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun hiddenReplayStopsAfterOnePhraseAndResumesTheChosenMode() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        try {
            assertTrue(reader.startListening(chapter, 0, 0))
            val practice = checkNotNull(reader.listening)
            practice.select(ListeningMode.ECHO)
            practice.setDelay(2)
            reader.replaySentence()
            finishCurrent(reader, tts)
            assertTrue(reader.practicePause)
            val first = practice.current
            reader.replayWithoutText(0)
            assertFalse(reader.practicePause)
            assertFalse(practice.visible)
            assertEquals(first, reader.current)
            reader.replaySentence()
            assertFalse(practice.visible)
            finishCurrent(reader, tts)
            looper.idleFor(Duration.ofSeconds(3))
            assertEquals(first, practice.current)
            assertTrue(reader.sentenceFinished)
            assertFalse(reader.playing)
            assertFalse(practice.canAnswer)
            reader.resume()
            assertEquals(1, practice.position)
            assertEquals(ListeningMode.ECHO, practice.mode)
            assertTrue(practice.visible)
            assertFalse(practice.reviewing)
            reader.replayWithoutText(0) // stale click on the previous phrase
            assertTrue(practice.visible)
            finishCurrent(reader, tts)
            assertTrue(reader.practicePause)
        } finally { reader.close() }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun replayAfterRevealingALoopDoesNotKeepLoopingOrGradeTheAnswer() {
        val (reader, tts) = newManualReader()
        try {
            assertTrue(reader.startListening(chapter, 0, 0))
            val practice = checkNotNull(reader.listening)
            practice.select(ListeningMode.CONTINUOUS)
            reader.repeatListening(1)
            finishCurrent(reader, tts)
            assertTrue(reader.practicePause)
            reader.pause()
            practice.reveal()
            reader.replayWithoutText(0)
            assertNull(practice.loop)
            assertFalse(practice.visible)
            finishCurrent(reader, tts)
            assertFalse(reader.playing)
            assertTrue(reader.sentenceFinished)
            assertEquals(0, practice.position)
            assertFalse(practice.canAnswer)
            reader.resume()
            assertEquals(1, practice.position)
            assertFalse(practice.reviewing)
            assertFalse(practice.visible)
            finishCurrent(reader, tts)
            assertEquals(2, practice.position)
            reader.previous()
            reader.previous()
            practice.select(ListeningMode.CHECK)
            reader.replaySentence()
            finishCurrent(reader, tts)
            assertFalse(practice.canAnswer)
            practice.answer(true) { _, _, _ -> error("Text was already shown") }
        } finally { reader.close() }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun listeningLoopsTheSelectedExcerptAndDoesNotAdvanceTheBook() {
        val (reader, tts) = newManualReader()
        val parts = Sentences.of(chapter)
        val line = parts.last()
        val looper = shadowOf(Looper.getMainLooper())
        var ended = 0
        reader.onChapterEnd = { ended++ }
        try {
            reader.changePractice(SpeechMode.SINGLE, repetitions = 5, pauseSeconds = 2, repeatPauseSeconds = 3)
            assertTrue(reader.startListening(chapter, line.block, line.start))
            val practice = checkNotNull(reader.listening)
            practice.select(ListeningMode.CONTINUOUS)
            reader.repeatListening(2)
            assertEquals(parts[parts.lastIndex - 1], practice.current)
            finishCurrent(reader, tts)
            assertEquals(line, practice.current)
            finishCurrent(reader, tts)
            assertTrue(reader.practicePause)
            looper.idleFor(Duration.ofSeconds(1))
            assertEquals(parts[parts.lastIndex - 1], practice.current)
            reader.endListeningLoop()
            finishCurrent(reader, tts)
            finishCurrent(reader, tts)
            assertTrue(reader.sentenceFinished)
            assertFalse(reader.playing)
            assertFalse(practice.visible)
            assertFalse(practice.canAnswer)
            assertEquals(0, ended)
            reader.resume()
            assertEquals(parts.first(), practice.current)
            assertEquals(SpeechMode.SINGLE, reader.mode)
            assertEquals(2, reader.pauseSeconds)
        } finally { reader.close() }
    }

    @Test
    @Config(shadows = [ManualTtsShadow::class])
    fun echoPausesForReadingAndDoesNotTurnSeenTextIntoAnUnaidedAnswer() {
        val (reader, tts) = newManualReader()
        val looper = shadowOf(Looper.getMainLooper())
        try {
            assertTrue(reader.startListening(chapter, 0, 0))
            val practice = checkNotNull(reader.listening)
            practice.select(ListeningMode.ECHO)
            practice.setDelay(2)
            reader.replaySentence()
            finishCurrent(reader, tts)
            assertTrue(practice.visible)
            assertTrue(reader.practicePause)
            looper.idleFor(Duration.ofMillis(1_999))
            assertEquals(0, practice.position)
            looper.idleFor(Duration.ofMillis(1))
            assertEquals(1, practice.position)
            practice.select(ListeningMode.CHECK)
            reader.replaySentence()
            finishCurrent(reader, tts)
            assertFalse(practice.visible)
            assertFalse(practice.canAnswer)
            reader.resume()
            reader.repeatListening(1)
            finishCurrent(reader, tts)
            assertFalse(practice.canAnswer)
            reader.endListeningLoop()
            looper.idleFor(Duration.ofSeconds(3))
            assertFalse(reader.playing)
            assertEquals(2, practice.position)
            assertTrue(practice.canAnswer)
        } finally { reader.close() }
    }

    @Test
    fun readsOnAndMovesToTheNextChapter() {
        // Old enabled server settings must not bypass Android after updating the app.
        app.getSharedPreferences("neural_voice", 0).edit().putBoolean("enabled", true)
            .putString("url", "https://old-voice.invalid").commit()
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val r = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        var chapterEnded = 0
        r.onChapterEnd = { chapterEnded++ }

        val list = Sentences.of(chapter)
        // The simulated engine finishes every sentence at once: the whole chapter is read in order.
        r.start(chapter, list[1].block, 0)
        assertTrue(r.active && r.playing)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(list.drop(1).map { it.text }, tts.spokenTextList)
        assertEquals(1, chapterEnded)

        // Pausing right after a sentence starts: its late "done" is ignored, the reader stays on it.
        tts.clearLastSpokenText()
        r.start(chapter, list[2].block, list[2].start)
        r.pause()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(r.playing)
        assertEquals(list[2], r.current)
        assertEquals("“你来了？”", tts.lastSpokenText)

        // A delayed range from a paused utterance cannot restart the highlight.
        tts.utteranceProgressListener.onRangeStart(r.utteranceId, 1, 3, 0)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, r.word)

        // The speed is kept for the next time.
        r.changeRate(1.2f)
        assertEquals(1.2f, ReadAloud(app, trackAudio = false).rate, 0.001f)
        r.stop()
        assertFalse(r.active)
        assertEquals(null, r.current)
        r.close()
        app.getSharedPreferences("neural_voice", 0).edit().clear().commit()
    }
}
