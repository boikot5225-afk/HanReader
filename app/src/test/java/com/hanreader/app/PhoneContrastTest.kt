package com.hanreader.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PhoneContrastTest {
    // A controlled harmonic source. Exact test frequencies are multiples of F0.
    private fun band(hz: Int, ms: Int, rate: Int = 16000, level: Int = 6000): ShortArray =
        ShortArray(rate * ms / 1000) { i ->
            val t = 2 * PI * i / rate
            (level * (sin(160 * t) + 0.7 * sin(320 * t) + 0.48 * sin(hz * t))).roundToInt().toShort()
        }

    private fun glide(start: Double, end: Double): ShortArray = ShortArray(8000) { i ->
        val t = i / 16000.0
        (5000 * sin(2 * PI * (start * t + (end - start) * t * t))).roundToInt().toShort()
    }

    private fun wav(input: ShortArray, rate: Int = 16000) = SpeechAnalysis.wav(input).also {
        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(24, rate).putInt(28, rate * 2)
    }

    @Test fun vowelContrastSurvivesSampleRateGainAndSilence() {
        val pair = SoundPair.drills("en").first()
        fun word(rate: Int, vowel: Int, level: Int) =
            band(4320, 100, rate, level) + band(vowel, 260, rate, level) + band(960, 100, rate, level)
        val a = wav(word(24000, 1760, 6000), 24000)
        val b = wav(word(24000, 2720, 6000), 24000)
        val mine = ShortArray(3200) + word(16000, 2720, 750) + ShortArray(1600)
        val result = PhoneContrast.feedback(pair, false, mine, a, b)
        assertTrue(result.first().contains("/ɪ/"))
        assertTrue(result.last().contains("ближе к образцу «sheep»"))
        assertTrue(result.last().contains("Послушай «ship»"))
        val alternate = PhoneContrast.feedback(pair, true, mine, a, b)
        assertTrue(alternate.last().contains("ближе к образцу «sheep»"))
        assertFalse(alternate.last().contains("Послушай «ship»"))
    }

    @Test fun consonantInMiddleIsComparedIndependentlyOfOuterVowels() {
        val pair = SoundPair.drills("es")[2]
        fun word(outside: Int, middle: Int) = band(outside, 140) + band(middle, 180) + band(outside, 140)
        val a = wav(word(800, 960))
        val b = wav(word(800, 2080))
        val result = PhoneContrast.feedback(pair, false, word(800, 960), a, b)
        assertTrue(result.first().contains("/ɲ/"))
        assertTrue(result.last().contains("«caña»"))
        // No diagnosis if the only difference lies outside the measured region.
        val left = wav(band(800, 80) + band(960, 400))
        val right = wav(band(3200, 80) + band(960, 400))
        uncertain(PhoneContrast.feedback(pair, true, word(800, 960), left, right))
    }

    @Test fun japaneseClosureIsNotWarpedAway() {
        val pair = SoundPair.drills("ja").first()
        val onset = ShortArray(800) { (2200 * sin(2 * PI * 5000 * it / 16000)).toInt().toShort() }
        fun word(gapMs: Int) = ShortArray(1600) + onset + band(2560, 80) +
            ShortArray(gapMs * 16) + band(1280, 140) + ShortArray(1600)
        for ((ms, expected) in listOf(20 to "きて", 120 to "きって", 140 to "きって")) {
            val sample = word(ms)
            val cue = LocalContrast.assess(pair, sample, SpeechAnalysis.analyze(sample)!!)!!
            assertTrue(cue.detail.contains("Смычка"))
            assertEquals(expected, cue.closer)
            assertFalse(cue.allowReference)
        }
    }

    @Test fun toneUsesRelativeMovementRatherThanVocalRegister() {
        val pair = SoundPair.drills("zh").first()
        val a = wav(glide(180.0, 180.0))
        val b = wav(glide(155.0, 235.0))
        val result = PhoneContrast.feedback(pair, false, glide(102.0, 155.0), a, b)
        assertTrue(result.last().contains("ближе к образцу «麻»"))
        uncertain(PhoneContrast.feedback(pair, false, glide(102.0, 155.0), b, a))
    }

    @Test fun syntheticThirdAndFourthTonesRequireDipAndFallInTheReferences() {
        val pair = SoundPair.drills("zh")[1]
        val dip = glide(200.0, 125.0) + glide(125.0, 185.0)
        val fall = glide(220.0, 130.0)
        assertTrue(PhoneContrast.feedback(pair, false, dip, wav(dip), wav(fall)).last().contains("«买»"))
        uncertain(PhoneContrast.feedback(pair, false, dip, wav(fall), wav(dip)))
    }

    @Test fun rejectOverloadSilenceMalformedWaveAmbiguityAndUnrelatedInput() {
        val pair = SoundPair.drills("en")[1]
        val mine = band(960, 400)
        val a = wav(mine)
        val b = wav(band(2880, 400))
        uncertain(PhoneContrast.feedback(pair, false, mine, a, a))
        uncertain(PhoneContrast.feedback(pair, false, mine, a, b.copyOf(50)))
        uncertain(PhoneContrast.feedback(pair, false, ShortArray(8000), a, b))
        uncertain(PhoneContrast.feedback(pair, false, mine.clone().apply { fill(Short.MAX_VALUE, 0, 400) }, a, b))
        uncertain(PhoneContrast.feedback(pair, false, band(4800, 400), a, b))
        uncertain(PhoneContrast.feedback(pair, false, mine + ShortArray(7200) + mine, a, b))
    }

    @Test fun localToneGuideSurvivesWeakModelsAndAvoidsGrading() {
        val pair = SoundPair.drills("zh")[1]
        val dip = glide(200.0, 125.0) + glide(125.0, 185.0)
        val trace = SpeechAnalysis.analyze(dip)!!
        val help = PhoneContrast.toneGuide(pair, false, trace)
        assertTrue(help.first().contains("↘ середина ↗"))
        assertTrue(help.last().contains("mǎi"))
        assertTrue(PhoneContrast.toneGuide(pair, true, trace).last().contains("mài"))
        assertTrue(PhoneContrast.toneGuide(pair, true, trace.copy(timingReliable = false)).isEmpty())
        assertTrue(PhoneContrast.toneGuide(pair, false, trace.copy(clipping = true)).isEmpty())
        assertTrue(PhoneContrast.toneGuide(pair, true, trace.copy(pauses = 1)).isEmpty())
        assertTrue(PhoneContrast.toneGuide(SoundPair.drills("en").first(), false, trace).isEmpty())
        uncertain(PhoneContrast.feedback(pair, false, dip, wav(dip), wav(dip)))
    }

    @Test fun aspirationUsesDelayAndDeclinesIdenticalOrReversedReferences() {
        val pair = SoundPair.drills("zh")[2]
        val random = kotlin.random.Random(37)
        val hiss = ShortArray(1600) { random.nextInt(-3400, 3401).toShort() }
        val short = band(1280, 300)
        val long = hiss + short
        // Include room silence so the aspiration itself is not the noise floor.
        fun capture(x: ShortArray) = ShortArray(1600) + x + ShortArray(1600)
        val a = wav(capture(short))
        val b = wav(capture(long))
        assertTrue(PhoneContrast.feedback(pair, true, capture(band(960, 240)), a, b).last().contains("ближе к образцу «八»"))
        assertTrue(PhoneContrast.feedback(pair, false, capture(hiss + band(960, 260)), a, b).last().contains("ближе к образцу «趴»"))
        uncertain(PhoneContrast.feedback(pair, false, short, a, a))
        uncertain(PhoneContrast.feedback(pair, true, capture(long), b, a))
    }

    private fun hissAndVowel(rate: Int, hz: Int, level: Int): ShortArray {
        val pad = ShortArray(rate / 10)
        val hiss = ShortArray(rate / 10) { (level * sin(2 * PI * hz * it / rate)).toInt().toShort() }
        return pad + hiss + band(960, 240, rate) + pad
    }

    @Test fun mandarinFricativesUseTheHissBeforeTheVoicedPart() {
        val pair = SoundPair.drills("zh")[3]
        val a = wav(hissAndVowel(24000, 5800, 950), 24000)
        val b = wav(hissAndVowel(24000, 3400, 950), 24000)
        val mine = hissAndVowel(16000, 3600, 850)
        assertTrue(PhoneContrast.feedback(pair, false, mine, a, b).last().contains("ближе к образцу «是»"))
        uncertain(PhoneContrast.feedback(pair, false, mine, b, a))
        uncertain(PhoneContrast.feedback(pair, false, hissAndVowel(16000, 4600, 800), a, b))
        uncertain(PhoneContrast.feedback(pair, false, band(960, 300), a, b))
    }

    @Test fun englishFrictionRequiresAgreementOnStrengthAndFrequency() {
        val pair = SoundPair.drills("en")[1]
        val a = wav(hissAndVowel(16000, 4400, 650))
        val b = wav(hissAndVowel(16000, 6000, 1800))
        val mine = hissAndVowel(16000, 5900, 1600)
        assertTrue(PhoneContrast.feedback(pair, false, mine, a, b).last().contains("ближе к образцу «sin»"))
        uncertain(PhoneContrast.feedback(pair, false, hissAndVowel(16000, 5900, 650), a, b))
        uncertain(PhoneContrast.feedback(pair, false, mine, a, a))
    }

    private fun uncertain(lines: List<String>) {
        assertFalse(lines.isEmpty())
        assertTrue(lines.none { it.contains("ближе") || it.contains('%') })
    }
}
