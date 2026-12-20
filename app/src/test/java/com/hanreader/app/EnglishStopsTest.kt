package com.hanreader.app

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class EnglishStopsTest {
    // Synthetic bands isolate the landmark tests from any recorded speaker.
    private fun sound(frames: Int, sample: (Double) -> Double) =
        ShortArray(frames * 160) { sample(2 * PI * it / 160).toInt().toShort() }

    private fun padded(word: ShortArray) = ShortArray(3200) + word + ShortArray(3200)
    private fun signal(word: ShortArray) = requireNotNull(DrillSignal.extract(padded(word)))

    private fun vowel(frames: Int) = sound(frames) {
        3000 * sin(2 * it) + 9000 * sin(6 * it) + 3500 * sin(18 * it)
    }
    private val glide = sound(5) { 2200 * sin(2 * it) + 900 * sin(4 * it) + 500 * sin(10 * it) }
    private val friction = sound(5) { 1800 * sin(2 * it) + 300 * sin(16 * it) + 450 * sin(45 * it) }
    private val hiss = sound(8) { 2400 * sin(56 * it) }
    private val burst = sound(5) { 1500 * sin(32 * it) }
    private val fade = sound(6) { 800 * sin(6 * it) }
    private val buzz = sound(6) { 1100 * sin(2 * it) }

    @Test fun westAndVestUseTheOnsetBeforeTheSameVowelAndHiss() {
        val ending = vowel(12) + hiss
        assertEquals(false, EnglishStops.west(signal(glide + ending))?.second)
        assertEquals(true, EnglishStops.west(signal(friction + ending))?.second)
        val strongStart = ShortArray(glide.size) { (4 * glide[it]).toShort() }
        assertNull(EnglishStops.west(signal(strongStart + ending)))
        assertNull(EnglishStops.west(signal(ending)))
        assertNull(EnglishStops.west(signal(buzz + ending)))
        assertNull(EnglishStops.west(signal(glide + vowel(12))))
        assertNull(EnglishStops.west(signal(glide + ending + vowel(8))))
    }

    @Test fun longAndShortVowelsNeedSupportFromTheEnding() {
        assertEquals(false, EnglishStops.cap(signal(burst + vowel(8) + fade))?.second)
        assertEquals(true, EnglishStops.cap(signal(burst + vowel(21) + buzz))?.second)
        assertEquals(true, EnglishStops.cap(signal(burst + burst + vowel(18) + buzz))?.second)
        assertNull(EnglishStops.cap(signal(burst + vowel(8) + buzz)))
        assertNull(EnglishStops.cap(signal(burst + vowel(21) + fade)))
        assertNull(EnglishStops.cap(signal(burst + vowel(21) + ShortArray(1600) + fade)))
        assertNull(EnglishStops.cap(signal(burst + vowel(21) + ShortArray(1600) + buzz)))
    }

    @Test fun intermediateLengthGivesTimeWithoutChoosingAWord() {
        val pcm = padded(burst + vowel(12) + buzz)
        val pair = SoundPair.drills("en").first { it.a == "cap" }
        val result = LocalContrast.assess(pair, pcm, SpeechAnalysis.analyze(pcm)!!)!!
        assertNull(result.closer)
        assertFalse(result.allowReference)
        assertTrue(result.detail.contains("120 мс"))
        assertEquals(result.lines(pair, true), result.lines(pair, false))
    }

    @Test fun aMissingOnsetCannotBeResolvedByAReferenceVoice() {
        val pcm = padded(vowel(12) + hiss)
        val pair = SoundPair.drills("en").first { it.a == "west" }
        val result = LocalContrast.assess(pair, pcm, SpeechAnalysis.analyze(pcm)!!)!!
        assertNull(result.closer)
        assertFalse(result.allowReference)
    }

    @Test fun noisyBackgroundMasksTheWeakParts() {
        fun noisy(word: ShortArray): DrillSignal {
            val pcm = padded(word)
            val noise = sound(pcm.size / 160) { 650 * sin(45 * it) }
            return requireNotNull(DrillSignal.extract(ShortArray(pcm.size) { (pcm[it] + noise[it]).toShort() }))
        }
        assertNull(EnglishStops.west(noisy(glide + vowel(12) + hiss)))
        val sample = noisy(burst + vowel(21) + buzz)
        assertNull(EnglishStops.cap(sample))
        assertNull(EnglishStops.vowelDetail(sample))
    }

    @Test fun incompleteOrRepeatedWordsGiveNoDuration() {
        for (word in listOf(vowel(12), vowel(20) + buzz, burst + vowel(13),
            burst + vowel(12) + hiss, burst + vowel(8) + ShortArray(1600) + vowel(8) + buzz)) {
            val sample = signal(word)
            assertNull(EnglishStops.cap(sample))
            assertNull(EnglishStops.vowelDetail(sample))
        }
    }
}
