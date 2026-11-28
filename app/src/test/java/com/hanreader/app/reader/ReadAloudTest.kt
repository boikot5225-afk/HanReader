package com.hanreader.app.reader

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.epub.TxtBook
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
    fun startsAtTheVisiblePartAndSplitsAtPageTurns() {
        val sentence = Sentences.of(chapter)[1]
        val cut = sentence.start + 5
        val pages = listOf(Page(emptyList(), sentence.block, 0), Page(emptyList(), sentence.block, 0, cut))
        val parts = Sentences.atPageBreaks(listOf(sentence), pages)
        assertEquals(listOf(sentence.text.take(5), sentence.text.drop(5)), parts.map { it.text })
        assertEquals(cut, parts[1].start)
        assertEquals(sentence.start, parts[1].sentenceStart)
        val visible = Sentences.fromPosition(parts[1], cut + 1)
        assertEquals(cut + 1, visible.start)
        assertEquals(sentence.text.drop(6), visible.text)
        assertEquals(1, Sentences.startAt(parts, sentence.block, cut))
    }

    @Test
    fun playbackAndSentenceButtonsKeepPageBoundariesInOrder() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        val sentences = Sentences.of(chapter)
        val sentence = sentences[1]
        val cut = sentence.start + 5
        val pages = listOf(Page(emptyList(), 0, 0), Page(emptyList(), sentence.block, 0, cut))
        reader.onChapterEnd = {}
        reader.start(chapter, sentence.block, cut, pages)
        assertEquals(sentence.text.drop(5), tts.lastSpokenText)
        assertEquals(cut, reader.current?.start)
        reader.pause()
        reader.next()
        assertEquals(sentences[2], reader.current)
        reader.previous()
        assertEquals(sentence.text.take(5), reader.current?.text)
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
        assertEquals(sentence.text, tts.lastSpokenText)
        assertNull(reader.word)

        val direct = reader.utteranceId
        callback.onStart(recording)
        looper.idle()
        assertNull(reader.word)
        callback.onStart(direct)
        looper.idle()
        assertTrue(reader.estimatedTracking)
        val first = reader.word!!.first
        looper.idleFor(Duration.ofMillis(1_100))
        assertTrue(reader.word!!.first > first)

        // Engines can send a real range even without reporting a synthesis sample rate.
        callback.onRangeStart(direct, 2, 4, 0)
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
    fun singleSentenceStopsOnlyAfterItsNextPage() {
        val (reader, tts) = newManualReader()
        val list = Sentences.of(chapter)
        val sentence = list[1]
        val cut = sentence.start + 5
        val pages = listOf(Page(emptyList(), 0, 0), Page(emptyList(), sentence.block, 0, cut))
        reader.changePractice(mode = SpeechMode.SINGLE)
        reader.start(chapter, sentence.block, sentence.start, pages)
        finishCurrent(reader, tts)
        assertTrue(reader.playing)
        assertEquals(sentence.text.drop(5), tts.lastSpokenText)
        finishCurrent(reader, tts)
        assertFalse(reader.playing)
        assertTrue(reader.sentenceFinished)
        assertEquals(2, tts.spokenTextList.size)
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
        reader.changePractice(SpeechMode.REPEAT, repetitions = 2, pauseSeconds = 1)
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
            assertEquals(SpeechMode.REPEAT, restored.mode)
            assertEquals(2, restored.repetitions)
            assertEquals(1, restored.pauseSeconds)
            restored.close()
        }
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

        reader.pause()
        val paused = reader.word
        looper.idleFor(Duration.ofSeconds(1))
        assertEquals(paused, reader.word)
        reader.resume()
        assertEquals(recording, tts.lastSynthesizeToFile)
        looper.idleFor(Duration.ofMillis(250))
        assertTrue(reader.word!!.first >= paused!!.first)
        reader.close()
        assertFalse(recording.exists())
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

    private fun newManualReader(): Pair<ReadAloud, ShadowTextToSpeech> {
        ShadowTextToSpeech.addLanguageAvailability(Locale.SIMPLIFIED_CHINESE)
        val reader = ReadAloud(app, trackAudio = false)
        val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        tts.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        return reader to tts
    }

    private fun finishCurrent(reader: ReadAloud, tts: ShadowTextToSpeech) {
        tts.utteranceProgressListener.onDone(reader.utteranceId)
        shadowOf(Looper.getMainLooper()).idle()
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
