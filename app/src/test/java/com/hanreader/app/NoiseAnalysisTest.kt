package com.hanreader.app

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class NoiseAnalysisTest {
    // Two harmonics with a known pitch sweep. Uncorrelated broadband noise
    // has higher RMS than the voice, including during the leading silence.
    private fun sweep(rate: Int, start: Int, end: Int, seed: Int): ShortArray {
        val rng = Random(seed)
        var phase = 0.0
        return ShortArray(rate * 2) { i ->
            val t = (i - rate / 2).toDouble() / rate
            val voice = if (t in 0.0..1.0) {
                phase += 2 * PI * (start + (end - start) * t) / rate
                270 * sin(phase) + 80 * sin(2 * phase)
            } else 0.0
            (voice + rng.nextInt(-550, 551)).toInt().toShort()
        }
    }

    @Test fun noisyPitchTracksPreserveDirectionAndRawInput() {
        for (rate in listOf(16000, 24000)) {
            val rising = sweep(rate, 140, 225, 17)
            val original = rising.copyOf()
            val heard = SpeechAnalysis.analyze(rising, rate)
            assertEquals("подъём", heard?.movement)
            assertTrue(heard!!.pitch.count { it != null } >= 35)
            assertTrue(heard.startFrame in 23..26)
            assertTrue(heard.millis in 960..1080)
            assertArrayEquals(original, rising)
            val falling = sweep(rate, 220, 130, 19)
            assertEquals("снижение", SpeechAnalysis.analyze(falling, rate)?.movement)
        }
    }

    @Test fun maskingNoiseAloneAndShortBurstsDoNotPassAsVoice() {
        for (level in listOf(80, 550, 3000)) {
            val rng = Random(level)
            val noise = ShortArray(SpeechAnalysis.RATE * SpeechAnalysis.MAX_SECONDS) {
                rng.nextInt(-level, level + 1).toShort()
            }
            assertNull(SpeechAnalysis.analyze(noise))
            // A single 40 ms blip is not a sustained voice track.
            for (i in 0 until 640) {
                val n = i + 16000
                noise[n] = (noise[n] + level * 2 * sin(2 * PI * i / 80)).toInt().toShort()
            }
            assertNull(SpeechAnalysis.analyze(noise))
        }
    }

    @Test fun longPauseIsDetectedEvenWithSteadyBackgroundNoise() {
        val recording = sweep(16000, 130, 170, 43) + sweep(16000, 220, 180, 49)
        val result = SpeechAnalysis.analyze(recording)
        assertNotNull(result)
        assertEquals(1, result!!.pauses)
        assertTrue(result.pitch.count { it != null } >= 75)
        assertFalse(result.timingReliable)
        val model = result.copy(energy = result.energy.take(10), pauses = 0, timingReliable = true)
        assertTrue(SpeechAnalysis.feedback(result, model, true).single().contains("шума"))
        assertTrue(SpeechAnalysis.feedback(model, result, true).single().contains("шума"))
    }
}
