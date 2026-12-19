package com.hanreader.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class TrainingVoiceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val played = mutableListOf<Pair<String, String>>()
    private val speaker = Speaker(app) { voice, text, _ -> played.add(voice to text) }

    @After fun close() = speaker.close()

    @Test fun secondVoiceDoesNotChangeOtherSessions() {
        val lang = Languages.ENGLISH
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(lang), "af_alloy").apply()
        val pair = SoundPair.drills(lang.tag).first()
        compose.setContent {
            MaterialTheme {
                PronunciationDialog(pair.a, pair.first, pair.b, lang.tag, speaker, {}, pair = pair, onNext = {})
            }
        }
        fun awaitButton(name: String) {
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(name) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.onNodeWithText("Образец · Kokoro · Alloy").performScrollTo().performClick()
        awaitButton("Другой голос · Aoede")
        compose.onNodeWithText("Другой голос · Aoede").performScrollTo().performClick()
        awaitButton("Образец · Kokoro · Aoede")
        assertEquals(listOf("af_alloy" to "ship", "af_aoede" to "ship"), played)
        compose.onNodeWithText("Проверить на слух").performScrollTo().performClick()
        compose.onNodeWithText("Прослушать").performClick()
        awaitButton("Ещё раз")
        assertEquals("af_aoede", played.last().first)
        assertEquals("af_alloy", Kokoro.choice(app, lang).voice)
        assertEquals("Kokoro · Alloy", speaker.source(lang.tag))
    }

    @Test fun requestVoiceStaysWithinTheSelectedLanguage() {
        compose.runOnIdle {
            for (lang in Languages.ALL) {
                val voices = Kokoro.voicesFor(lang)
                app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(lang), voices.first()).apply()
                val sample = SoundPair.drills(lang.tag).first().a
                speaker.listenPractice(sample, lang.tag, voices.last()) {}
                assertEquals(voices.last() to sample, played.last())
                speaker.listenPractice(sample, lang.tag, "unknown") {}
                assertEquals(voices.first() to sample, played.last())
            }
        }
    }
}
