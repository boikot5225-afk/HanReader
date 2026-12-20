package com.hanreader.app

import android.app.Application
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import com.hanreader.app.reader.ReadAloudTest
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import org.robolectric.shadows.ShadowMediaPlayer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ReadAloudTest.ManualTtsShadow::class])
class CardVoiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = app.getSharedPreferences("kokoro", 0)
    private val en = Languages.ENGLISH
    private val key = Kokoro.key(en)
    private val main = shadowOf(Looper.getMainLooper())
    private val tts get() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())

    private fun initAndroid(status: Int = TextToSpeech.SUCCESS) {
        tts.onInitListener.onInit(status)
        ShadowTextToSpeech.addLanguageAvailability(en.locale)
        main.idle()
    }

    @Test fun cachedKokoroCardCompletesThroughMediaPlayerWithoutAndroidSpeech() {
        val word = "bird"
        val voice = "af_alloy"
        prefs.edit().putString(key, voice).apply()
        val folder = File(app.cacheDir, "kokoro-v1").apply { mkdirs() }
        val digest = MessageDigest.getInstance("SHA-256").digest("$voice|$word".toByteArray())
        val clip = File(folder, digest.joinToString("") { "%02x".format(it) })
        clip.writeBytes(SpeechAnalysis.wav(ShortArray(1600) { 42 }))
        val results = mutableListOf<Boolean>()
        val speaker = Speaker(app)
        try {
            initAndroid()
            ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(100, 0) }
            speaker.listen(word, en.tag) { results.add(it) }
            val end = System.nanoTime() + 5_000_000_000L
            while (results.isEmpty() && System.nanoTime() < end) {
                Thread.sleep(5)
                main.idleFor(Duration.ofMillis(150))
            }
            assertEquals(speaker.message, listOf(true), results)
            assertTrue(tts.spokenTextList.isEmpty())
        } finally {
            speaker.close()
            clip.delete()
        }
    }

    @Test fun existingVoicesApplyToManualAndAutomaticCardsWithoutSystemSpeech() {
        val calls = mutableListOf<Triple<String, String, Float>>()
        val speaker = Speaker(app) { voice, text, rate -> calls.add(Triple(voice, text, rate)) }
        try {
            initAndroid(TextToSpeech.ERROR)
            speaker.rate = 0.85f
            val examples = mapOf(Languages.CHINESE to "小鸟", en to "bird",
                Languages.SPANISH to "pájaro", Languages.JAPANESE to "とり")
            for ((language, word) in examples) {
                val voice = Kokoro.voicesFor(language).last()
                prefs.edit().putString(Kokoro.key(language), voice).apply()
                assertTrue(speaker.readyFor(language.tag))
                speaker.speak(word, language.tag)
                main.idle()
                assertEquals(Triple(voice, word, 0.85f), calls.last())
            }
            calls.clear()
            prefs.edit().putString(key, "af_alloy").apply()
            speaker.speakAutomatically("a", "hidden", en.tag, AutoSpeechMode.OFF)
            speaker.speakAutomatically("bird", "", en.tag, AutoSpeechMode.EXAMPLE)
            speaker.speakAutomatically("bird", "A little bird.", en.tag, AutoSpeechMode.BOTH)
            main.idle()
            assertEquals(listOf("bird", "A little bird."), calls.map { it.second })
            assertTrue(calls.all { it.first == "af_alloy" })
            assertTrue(tts.spokenTextList.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun strictRejectsErrorsAndUnsupportedTextWithoutAndroidOrCredit() {
        prefs.edit().putString(key, "af_alloy").apply()
        val results = mutableListOf<Boolean>()
        val speaker = Speaker(app) { _, _, _ -> throw Kokoro.httpError(503) }
        try {
            initAndroid()
            speaker.listen("bird", en.tag) { results.add(it) }
            main.idle()
            assertTrue(speaker.message.contains("503"))
            speaker.listen("птица", en.tag) { results.add(it) }
            main.idle()
            assertEquals(listOf(false, false), results)
            assertTrue(tts.spokenTextList.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun autoWaitsForAndroidThenRetriesKokoroOnNextPhrase() {
        prefs.edit().putString(key, "af_alloy").putString("mode.$key", "AUTO").apply()
        val calls = mutableListOf<String>()
        val speaker = Speaker(app) { _, text, _ ->
            calls.add(text)
            if (text == "bird") throw Kokoro.httpError(503)
        }
        try {
            initAndroid()
            speaker.speakAutomatically("bird", "A bird.", en.tag, AutoSpeechMode.BOTH)
            main.idle()
            assertEquals(listOf("bird"), calls)
            assertTrue(speaker.message.contains("Android"))
            tts.utteranceProgressListener.onDone("listen-1")
            main.idle()
            assertEquals(listOf("bird", "A bird."), calls)
            assertEquals(listOf("bird"), tts.spokenTextList)
            prefs.edit().putString("mode.$key", "ANDROID").apply()
            speaker.speak("tree", en.tag)
            assertEquals("tree", tts.lastSpokenText)
            assertEquals(2, calls.size)
        } finally { speaker.close() }
    }

    @Test fun cancelledCardCannotCompleteOrContinueItsQueue() {
        prefs.edit().putString(key, "af_alloy").putString("mode.$key", "STRICT").apply()
        val calls = mutableListOf<String>()
        val results = mutableListOf<Boolean>()
        val pending = CompletableDeferred<Unit>()
        val speaker = Speaker(app) { _, text, _ ->
            calls.add(text)
            if (text != "new") pending.await()
        }
        try {
            initAndroid()
            speaker.speakAutomatically("word", "Old example.", en.tag, AutoSpeechMode.BOTH)
            main.idle()
            speaker.listen("old", en.tag) { results.add(it) }
            main.idle()
            assertTrue(results.isEmpty())
            speaker.listen("new", en.tag) { results.add(it) }
            pending.complete(Unit)
            main.idle()
            assertEquals(listOf("word", "old", "new"), calls)
            assertEquals(listOf(true), results)
            assertTrue(tts.spokenTextList.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun repeatedTapsReusePendingWordButCanRestartAfterSoundBegins() {
        prefs.edit().putString(key, "af_alloy").apply()
        val calls = mutableListOf<String>()
        val ready = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        val speaker = Speaker(app) { _, text, _, started ->
            calls.add(text)
            ready.await()
            started()
            ended.await()
        }
        try {
            initAndroid()
            speaker.speakAutomatically("bird", "", en.tag, AutoSpeechMode.WORD)
            main.idleFor(Duration.ofMillis(100))
            assertEquals("", speaker.status)
            speaker.speak(" bird ", en.tag)
            main.idleFor(Duration.ofMillis(400))
            assertTrue(speaker.preparing)
            speaker.speak("bird", en.tag)
            assertEquals(listOf("bird"), calls)
            ready.complete(Unit)
            main.idle()
            assertFalse(speaker.preparing)
            speaker.speak("bird", en.tag)
            ended.complete(Unit)
            main.idleFor(Duration.ofMillis(500))
            assertEquals(listOf("bird", "bird"), calls)
            assertEquals("", speaker.status)
            assertTrue(tts.spokenTextList.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun aNewVoiceOrAListeningTaskCannotBeMergedWithAPendingCard() {
        prefs.edit().putString(key, "af_alloy").apply()
        val voices = mutableListOf<String>()
        val pending = CompletableDeferred<Unit>()
        val results = mutableListOf<Boolean>()
        val speaker = Speaker(app) { voice, _, _ ->
            voices.add(voice)
            pending.await()
        }
        try {
            initAndroid()
            speaker.speak("bird", en.tag)
            main.idleFor(Duration.ofMillis(400))
            assertTrue(speaker.preparing)
            prefs.edit().putString(key, "af_bella").apply()
            speaker.speak("bird", en.tag)
            assertFalse(speaker.preparing)
            speaker.listen("bird", en.tag) { results.add(it) }
            pending.complete(Unit)
            main.idleFor(Duration.ofMillis(500))
            assertEquals(listOf("af_alloy", "af_bella", "af_bella"), voices)
            assertEquals(listOf(true), results)
            assertEquals("", speaker.status)
        } finally { speaker.close() }
    }

    @Test fun strictErrorStopsRevealedQueueAndAllowsExplicitRetry() {
        prefs.edit().putString(key, "af_alloy").apply()
        val calls = mutableListOf<String>()
        val pending = CompletableDeferred<Unit>()
        val speaker = Speaker(app) { _, text, _ ->
            calls.add(text)
            pending.await()
            if (calls.size == 1) throw Kokoro.httpError(503)
        }
        try {
            initAndroid()
            speaker.speakAutomatically("bird", "", en.tag, AutoSpeechMode.WORD)
            speaker.speakRevealedExample("bird", "A bird.", en.tag)
            pending.complete(Unit)
            main.idle()
            assertEquals(listOf("bird"), calls)
            assertTrue(speaker.status.contains("503"))
            speaker.speak("bird", en.tag)
            main.idle()
            assertEquals(listOf("bird", "bird"), calls)
            assertEquals("", speaker.status)
            assertTrue(tts.spokenTextList.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun stopCancelsRevealedSentenceAndLoadingNotice() {
        prefs.edit().putString(key, "af_alloy").apply()
        val calls = mutableListOf<String>()
        val pending = CompletableDeferred<Unit>()
        val speaker = Speaker(app) { _, text, _ -> calls.add(text); pending.await() }
        try {
            initAndroid()
            speaker.speak("old", en.tag)
            speaker.speakRevealedExample("old", "Old example.", en.tag)
            main.idleFor(Duration.ofMillis(400))
            assertTrue(speaker.preparing)
            speaker.stop()
            pending.complete(Unit)
            main.idleFor(Duration.ofMillis(500))
            assertEquals(listOf("old"), calls)
            assertEquals("", speaker.status)
        } finally { speaker.close() }
    }

    @Test fun revealingAfterStrictFailureKeepsErrorUntilExplicitRetry() {
        prefs.edit().putString(key, "af_alloy").apply()
        val calls = mutableListOf<String>()
        val speaker = Speaker(app) { _, text, _ ->
            calls.add(text)
            if (calls.size == 1) throw Kokoro.httpError(503)
        }
        try {
            initAndroid()
            speaker.speakAutomatically("bird", "", en.tag, AutoSpeechMode.WORD)
            main.idle()
            assertTrue(speaker.message.contains("503"))
            speaker.speakRevealedExample("bird", "A bird.", en.tag)
            main.idle()
            assertEquals(listOf("bird"), calls)
            assertTrue(speaker.message.contains("503"))
            speaker.speak("A bird.", en.tag)
            main.idle()
            assertEquals(listOf("bird", "A bird."), calls)
            assertEquals("", speaker.message)
            assertTrue(tts.spokenTextList.isEmpty())
        } finally { speaker.close() }
    }

    @Test fun missingOrRepeatedExampleDoesNotRepeatTheWord() {
        prefs.edit().putString(key, "af_alloy").apply()
        val calls = mutableListOf<String>()
        val speaker = Speaker(app) { _, text, _ -> calls.add(text) }
        try {
            initAndroid()
            speaker.speakAutomatically("bird", " bird ", en.tag, AutoSpeechMode.BOTH)
            speaker.speakAutomatically("bird", " bird ", en.tag, AutoSpeechMode.EXAMPLE)
            speaker.speakRevealedExample("bird", " bird ", en.tag)
            speaker.speakRevealedExample("bird", " ", en.tag)
            main.idle()
            assertEquals(listOf("bird"), calls)
        } finally { speaker.close() }
    }

    @Test fun androidInitializationPlaysOnlyTheCurrentCardAndItsRevealedExample() {
        val speaker = Speaker(app)
        try {
            speaker.speak("old", en.tag)
            speaker.speak("bird", en.tag)
            speaker.speakRevealedExample("bird", "A bird.", en.tag)
            assertTrue(tts.spokenTextList.isEmpty())
            ShadowTextToSpeech.addLanguageAvailability(en.locale)
            initAndroid()
            assertEquals(listOf("bird", "A bird."), tts.spokenTextList)
            assertEquals("", speaker.status)
        } finally { speaker.close() }
    }

    @Test fun pausingBeforeAndroidInitializationDiscardsThePendingWord() {
        val speaker = Speaker(app)
        try {
            speaker.speakAutomatically("bird", "", en.tag, AutoSpeechMode.WORD)
            speaker.stop()
            ShadowTextToSpeech.addLanguageAvailability(en.locale)
            initAndroid()
            assertTrue(tts.spokenTextList.isEmpty())
            assertEquals("", speaker.status)
        } finally { speaker.close() }
    }

    @Test fun asyncAndroidErrorsAreVisibleOnlyOnTheActiveCard() {
        val speaker = Speaker(app)
        try {
            initAndroid()
            speaker.speak("old", en.tag)
            speaker.speak("bird", en.tag)
            tts.utteranceProgressListener.onError("card-1", TextToSpeech.ERROR_SYNTHESIS)
            main.idle()
            assertEquals("", speaker.status)
            tts.utteranceProgressListener.onError("card-2", TextToSpeech.ERROR_SYNTHESIS)
            main.idle()
            assertTrue(speaker.status.contains("Android"))
            speaker.speak("bird", en.tag)
            assertEquals("", speaker.status)
        } finally { speaker.close() }
    }

    @Test fun revealedSentenceCannotInterruptAnAndroidListeningTask() {
        val speaker = Speaker(app)
        val results = mutableListOf<Boolean>()
        try {
            initAndroid()
            speaker.listen("bird", en.tag) { results.add(it) }
            speaker.speakRevealedExample("bird", "A bird.", en.tag)
            assertEquals(listOf("bird"), tts.spokenTextList)
            tts.utteranceProgressListener.onDone("listen-1")
            main.idle()
            assertEquals(listOf(true), results)
        } finally { speaker.close() }
    }
}
