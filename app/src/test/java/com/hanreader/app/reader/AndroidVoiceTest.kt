package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.Speaker
import com.hanreader.app.lang.Languages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidVoiceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test fun longKokoroPassagesKeepAllOffsets() {
        for (text in listOf("A long sentence with many words ".repeat(18), "猫".repeat(179) + "🌙" + "空".repeat(190))) {
            val chunks = Kokoro.parts(Spoken(2, 4, 17, 17 + text.length, text))
            assertEquals(text, chunks.joinToString("") { it.text })
            chunks.forEach {
                assertTrue(it.text.length <= 180 && !it.text.last().isHighSurrogate())
                assertEquals(text.substring(it.start - 17, it.end - 17), it.text)
            }
        }
    }

    @Test fun separateVoicesAndSamples() {
        val sizes = mapOf(Languages.CHINESE to 8, Languages.ENGLISH to 28,
            Languages.SPANISH to 3, Languages.JAPANESE to 5)
        val all = sizes.keys.flatMap { language ->
            assertTrue(Kokoro.supports(language, Kokoro.sample(language)))
            Kokoro.voicesFor(language).also { assertEquals(sizes.getValue(language), it.size) }
        }
        assertEquals(44, all.distinct().size)
        assertEquals(4, sizes.keys.map(Kokoro::key).distinct().size)
        assertEquals("voice", Kokoro.key(Languages.CHINESE))
        assertTrue(!Kokoro.supports(Languages.ENGLISH, "你好"))
        assertTrue(!Kokoro.supports(Languages.JAPANESE, "Hola"))
        assertTrue(!Kokoro.supports(Languages.SPANISH, "x".repeat(181)))
    }

    @Test fun cachedVoiceIsIsolatedAndClearingDoesNotDeleteOtherAudio() = runBlocking {
        val folder = File(app.cacheDir, "kokoro-v1").apply { mkdirs() }
        val other = File.createTempFile("unrelated-", ".wav", app.cacheDir)
        try {
            val voices = Kokoro.voicesFor(Languages.CHINESE)
            assertEquals(8, voices.toSet().size)
            val text = "夜色渐深。"
            val clips = voices.mapIndexed { index, voice ->
                val key = MessageDigest.getInstance("SHA-256").digest("$voice|$text".toByteArray())
                val file = File(folder, key.joinToString("") { "%02x".format(it) })
                val bytes = ByteArray(64) { index.toByte() }
                "RIFF".toByteArray().copyInto(bytes)
                "WAVE".toByteArray().copyInto(bytes, 8)
                file.writeBytes(bytes)
                bytes
            }
            voices.forEachIndexed { index, voice ->
                assertTrue(Kokoro.audio(app, voice, text) { true }.contentEquals(clips[index]))
            }
            assertTrue(!Kokoro.validAudio(ByteArray(64)))
            assertTrue(!Kokoro.validAudio(clips.first().copyOf(44)))
            assertTrue(Kokoro.clearCache(app))
            assertTrue(folder.listFiles()?.isEmpty() == true)
            assertTrue(other.exists())
        } finally {
            other.delete()
        }
    }

    @Test fun cardAndReaderLabelsUseTheSameSavedVoice() {
        val previous = Languages.current
        try {
            Languages.current = Languages.ENGLISH
            app.getSharedPreferences("kokoro", 0).edit()
                .putString(Kokoro.key(Languages.ENGLISH), "af_alloy").apply()
            compose.setContent { MaterialTheme { VoiceDialog(onDismiss = {}) } }
            compose.onNodeWithText("Книга и аудирование · Kokoro · Alloy").assertIsDisplayed()
            compose.onNodeWithText("Словарь и карточки · Kokoro · Alloy").assertIsDisplayed()
        } finally {
            Languages.current = previous
        }
    }

    @Test fun chineseDialogRequiresPairingEvenWithOldServerSettings() {
        val previous = Languages.current
        app.getSharedPreferences("neural_voice", 0).edit().putBoolean("enabled", true)
            .putString("url", "https://old-voice.invalid").putString("token", "obsolete-test-token").commit()
        try {
            Languages.current = Languages.CHINESE
            compose.setContent { MaterialTheme { VoiceDialog(onDismiss = {}) } }
            compose.onNodeWithText("Книга и аудирование · Android").assertIsDisplayed()
            compose.onNodeWithText("Словарь и карточки · Android").assertIsDisplayed()
            compose.onNodeWithText("✓ Android").assertIsDisplayed()
            compose.onNodeWithText("Kokoro · Yunjian").assertDoesNotExist()
            compose.onNodeWithText("Kokoro").assertIsNotEnabled()
            compose.onNodeWithText("Авто").assertIsNotEnabled()
            compose.onNodeWithText("Нейросетевой голос").assertDoesNotExist()
            compose.onNodeWithText("Адрес сервера").assertDoesNotExist()
        } finally {
            Languages.current = previous
            app.getSharedPreferences("neural_voice", 0).edit().clear().commit()
        }
    }

    @Test
    @Config(shadows = [ReadAloudTest.ManualTtsShadow::class])
    fun listeningRequiresCompletionOfTheCurrentPrompt() {
        val speaker = Speaker(app)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            val looper = shadowOf(Looper.getMainLooper())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            looper.idle()
            val language = Languages.CHINESE
            ShadowTextToSpeech.addLanguageAvailability(language.locale)
            val results = mutableListOf<Boolean>()
            speaker.listen("出示", language.tag) { results.add(it) }
            assertEquals("出示", tts.lastSpokenText)
            val callback = tts.utteranceProgressListener
            callback.onStart("listen-1")
            looper.idle()
            assertTrue(results.isEmpty())
            speaker.stop()
            speaker.listen("拆开", language.tag) { results.add(it) }
            callback.onDone("listen-1")
            looper.idle()
            assertTrue(results.isEmpty())
            callback.onError("listen-2", TextToSpeech.ERROR_SYNTHESIS)
            callback.onDone("listen-2")
            looper.idle()
            assertEquals(listOf(false), results)
            speaker.listen("拆开", language.tag) { results.add(it) }
            callback.onDone("listen-3")
            looper.idle()
            assertEquals(listOf(false, true), results)
        } finally {
            speaker.close()
        }
    }

    @Test fun wordSpeechUsesAndroidForEveryLanguageDespiteLegacyServerPreference() {
        app.getSharedPreferences("neural_voice", 0).edit().putBoolean("enabled", true)
            .putString("url", "https://old-voice.invalid").commit()
        val speaker = Speaker(app)
        try {
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            shadowOf(Looper.getMainLooper()).idle()
            for ((language, text) in listOf(Languages.SPANISH to "pista", Languages.ENGLISH to "book", Languages.CHINESE to "你好")) {
                ShadowTextToSpeech.addLanguageAvailability(language.locale)
                speaker.speak(text, language.tag)
                assertEquals(text, tts.lastSpokenText)
            }
        } finally {
            speaker.close()
            app.getSharedPreferences("neural_voice", 0).edit().clear().commit()
        }
    }

    @Test
    @Config(shadows = [LocaleDefaultVoiceShadow::class])
    fun speakingAChineseCardKeepsTheSelectedMandarinVoice() {
        val speaker = Speaker(app)
        try {
            val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()
            val tts = shadowOf(engine)
            val mandarin = Languages.CHINESE
            ShadowTextToSpeech.addLanguageAvailability(mandarin.locale)
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            val selected = testVoice("chosen-mandarin", Locale.forLanguageTag("zh-Hans-CN"))
            engine.setVoice(selected)

            speaker.speak("手杖", mandarin.tag)
            assertEquals("手杖", tts.lastSpokenText)
            assertEquals(selected, engine.voice)

            speaker.speakAutomatically("手杖", "他们带了手杖。", mandarin.tag, AutoSpeechMode.BOTH)
            assertEquals(listOf("手杖", "他们带了手杖。"), tts.spokenTextList.takeLast(2))
            assertEquals(selected, engine.voice)

            engine.setVoice(testVoice("cantonese", Locale.forLanguageTag("yue-HK")))
            speaker.speak("手杖", mandarin.tag)
            assertEquals(mandarin.locale, engine.voice.locale)
        } finally {
            speaker.close()
        }
    }

    @Test
    @Config(shadows = [LocaleDefaultVoiceShadow::class])
    fun latinVoiceKeepsTheSelectedRegionAndCanUseAnotherInstalledRegion() {
        val speaker = Speaker(app)
        try {
            val engine = ShadowTextToSpeech.getLastTextToSpeechInstance()
            val tts = shadowOf(engine)
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            val latinVoices = listOf(
                Languages.ENGLISH to testVoice("british", Locale.UK),
                Languages.SPANISH to testVoice("mexican", Locale.forLanguageTag("es-MX")),
            )
            latinVoices.forEach { ShadowTextToSpeech.addVoice(it.second) }
            for ((language, voice) in latinVoices) {
                engine.setVoice(testVoice("other", Locale.FRENCH))
                speaker.speak("Text", language.tag)
                assertEquals(voice, engine.voice)
                ShadowTextToSpeech.addLanguageAvailability(language.locale)
                speaker.speak("Text", language.tag)
                assertEquals(voice, engine.voice)
            }
        } finally {
            speaker.close()
        }
    }

    @Implements(TextToSpeech::class)
    class LocaleDefaultVoiceShadow : ShadowTextToSpeech() {
        @Implementation
        override fun setLanguage(locale: Locale): Int {
            val result = super.setLanguage(locale)
            if (result >= TextToSpeech.LANG_AVAILABLE) setVoice(testVoice("default", locale))
            return result
        }
    }
}

private fun testVoice(name: String, locale: Locale) =
    Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet())
