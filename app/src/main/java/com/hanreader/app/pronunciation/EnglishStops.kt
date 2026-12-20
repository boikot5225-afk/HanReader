package com.hanreader.app

import com.hanreader.app.LocalContrast.Finding
import kotlin.math.sqrt

/** Landmarks for isolated English drills. One frame is 10 ms. */
internal object EnglishStops {
    private fun List<Double>.median() = sorted()[size / 2]

    fun west(s: DrillSignal): Finding? = with(s) {
        // Both words end in /st/. Its sustained hiss anchors the vowel.
        // Background noise can imitate weak initial /v/.
        if (noiseGate > 0.03) return null
        val hiss = indices.filter { level[it] > 0.03 && roughness[it] > 0.95 }.take(3)
        if (hiss.size < 3 || hiss.last() - hiss.first() > 4 ||
            hiss.map { center(it, 18, 74) }.median() < 3300) return null
        val end = hiss.first()
        if (end !in 9..48 || frames - end > 45 || (0 until end).any { level[it] < 0.015 } ||
            (hiss.last() until frames).count { level[it] > 0.35 && roughness[it] < 0.70 } >= 4) return null
        val start = (0 until end).firstOrNull { level[it] > 0.06 } ?: return null
        val loud = (start until end).filter { level[it] > 0.35 && roughness[it] < 0.70 }
        val vowel = loud.filter { it >= start + 5 }
        if (start > 6 || loud.size < 5 || vowel.size < 4) return null

        // Rounded /w/ starts with low resonances and changes as the vowel
        // opens. Require a rise in level as well as a spectral change. If
        // the recording already starts at full strength, the onset may be lost.
        val onset = start until start + 5
        val mid = onset.map { center(it, 8, 23) }.median()
        val low = onset.map { center(it, 2, 9) }.median()
        val onsetRoughness = onset.map { roughness[it] }.median()
        val vowelLow = vowel.map { center(it, 2, 9) }.median()
        if (loud.first() - start <= 7 && onsetRoughness < 0.25 && low < 550 && mid < 1200 &&
            onset.map { level[it] }.median() < 0.75 * vowel.maxOf { level[it] } &&
            onset.map { bandShare(it, 4, 13) }.median() >= 0.02 &&
            (vowelLow - low > 90 || vowel.map { center(it, 8, 23) }.median() - mid > 200 ||
                vowel.map { roughness[it] }.median() - onsetRoughness > 0.08))
            return Finding(false, "В начале слова слышен плавный переход к гласной без заметного шума.")

        // Require frication above 3 kHz clear of the estimated noise.
        // The low voicing bar of /v/ can mask this in the full-band signal.
        val strong = loud.firstOrNull { level[it] > 0.45 } ?: return null
        val weak = (0 until strong).filter { level[it] > maxOf(0.03, 3 * noiseGate) }
        if (weak.size >= 3 && weak.map { center(it, 8, 23) }.median() > 1400 &&
            weak.map { center(it, 18, 74) }.median() > 2600 &&
            vowelLow - weak.map { center(it, 2, 9) }.median() > 100 &&
            weak.map { level[it] * sqrt(bandShare(it, 30, 74)) }.median() > maxOf(0.005, noiseGate))
            return Finding(true, "В начале слова перед гласной слышен слабый шум трения.")
        return null
    }

    private data class Vowel(val frames: Int, val second: Boolean?) {
        val detail get() = "Гласная после /k/ звучит около ${frames * 10} мс."
    }

    fun cap(s: DrillSignal): Finding? {
        val vowel = measure(s) ?: return null
        return Finding(vowel.second ?: return null, vowel.detail)
    }

    fun vowelDetail(s: DrillSignal): String? {
        val vowel = measure(s) ?: return null
        if (vowel.second != null) return null
        return "${vowel.detail} Сравни длину на слух. Перед /b/ гласная обычно дольше."
    }

    private fun measure(s: DrillSignal): Vowel? = with(s) {
        if (frames > 75 || noiseGate > 0.04) return null
        val loud = indices.filter { level[it] > 0.35 && roughness[it] in 0.16..0.67 }
        if (loud.size < 5 || loud.first() > 20) return null
        val start = loud.first()
        val end = loud.last()
        val burst = (0 until start).filter { roughness[it] > 0.58 && level[it] > 0.04 }
        if (burst.size < 2 || start - burst.last() > 3 || burst.last() - burst.first() > burst.size + 1 ||
            (start..end).any { level[it] < 0.15 || roughness[it] > 0.75 }) return null
        val tail = end + 1 until frames
        if (tail.count() < 3 || level.last() > 0.18 || tail.any { level[it] > 0.55 } ||
            tail.count { level[it] > 0.04 && roughness[it] > 0.9 } >= 4) return null

        // Keep the weak edges of the vowel, excluding aspiration and
        // the low-frequency buzz that can persist during lip closure.
        val low = (start..end).map { center(it, 2, 9) }.median()
        if (low < 400) return null
        fun edge(i: Int) = level[i] > 0.20 && roughness[i] in 0.18..0.58
        val first = if (edge(start - 1)) start - 1 else start
        val last = if (edge(end + 1)) end + 1 else end
        val duration = last - first + 1
        if (duration !in 5..36) return null
        // Silence has no spectral centre. A later sound after a silent
        // closure cannot be treated as low-frequency voicing of /b/.
        val ending = tail.takeWhile { level[it] >= maxOf(0.025, noiseGate) }
        if (ending.size < 3) return Vowel(duration, null)
        val buzz = ending.count { level[it] > 0.05 && roughness[it] < 0.18 && center(it, 2, 9) < 350 }
        val drop = low - ending.map { center(it, 2, 9) }.median()

        // Lengths overlap across speaking rates. Only use extreme lengths
        // supported by the /k/ timing and the sound after the vowel.
        val second = when {
            duration <= 9 && burst.size in 3..duration && duration <= 2.5 * burst.size &&
                buzz == 0 && drop < 80 && ending.size >= 5 -> false
            duration >= 18 && (first..last).count { level[it] > 0.6 } >= maxOf(14.0, duration * 0.7) &&
                (buzz >= 3 || duration >= 2 * burst.size && drop > 120) -> true
            else -> null
        }
        return Vowel(duration, second)
    }
}
