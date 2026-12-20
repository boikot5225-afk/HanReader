package com.hanreader.app

import com.hanreader.app.LocalContrast.Finding
import kotlin.math.sqrt

/** Cue-specific checks for isolated words. Ranges between the two
 * decisions are intentionally left undecided. */
internal object WordLandmarks {
    private fun List<Double>.median() = sorted()[size / 2]

    // A casual cut through one pitch period can move a boundary by
    // 10 ms. Shift the measurement grid in 2 ms steps over one frame.
    // The vowel and glide are especially sensitive to that boundary.
    fun stable(samples: ShortArray, first: DrillSignal, strict: Boolean,
               detect: (DrillSignal) -> Finding?): Finding? {
        val needed = if (strict) 5 else 3
        var found: Finding? = null
        var votes = 0
        for (step in 0..4) {
            val signal = if (step == 0) first else DrillSignal.extract(samples, step * SpeechAnalysis.RATE / 500)
            val cue = signal?.let(detect)
            if (cue != null) {
                if (found != null && found.second != cue.second) return null
                if (found == null) found = cue
                votes++
            }
            if (votes + 4 - step < needed) return null
        }
        return found
    }

    fun initialFriction(samples: ShortArray, first: DrillSignal) =
        stable(samples, first, strict = false) { sibilant(it, english = true) }

    // Relative onset of aspiration and sustained voicing, in 10 ms steps.
    // Do not infer a weak burst if noise could have hidden a long one.
    fun aspiration(s: DrillSignal): Finding? = with(s) {
        val voice = indices.firstOrNull { level[it] > 0.34 && roughness[it] < 0.65 } ?: return null
        if (voice > 18 || voice + 6 > frames ||
            (voice until voice + 6).count { level[it] >= 0.18 && roughness[it] < 0.75 } < 5) return null
        // In tightly trimmed clips the lower decile also contains speech.
        // Require a clearly audible onset in that case. A vowel by itself
        // could be a clipped pā and provides no evidence for bā.
        val audibleEdge = startsAtEdge && level.first() >= 0.12
        val breath = (0 until voice).filter { level[it] >= maxOf(0.02, noiseGate) && roughness[it] >= 0.55 }
        return when {
            voice in 6..16 && breath.size >= 4 && breath.size * 2 >= voice && voice - breath.last() <= 2 &&
                (breath.first() until voice).none { level[it] < 0.015 } &&
                (0 until voice).none { level[it] > 0.3 && roughness[it] < 0.5 } ->
                Finding(true, "Перед голосом слышен протяжный выдох.")
            voice in 1..2 && (noiseGate < 0.04 || audibleEdge) && (0 until voice).none { roughness[it] > 0.8 } &&
                // A quiet vowel becoming louder isn't evidence of a stop.
                (voice until voice + 5).map { roughness[it] }.median() >= 0.16 &&
                (roughness.first() >= 0.5 ||
                    (voice until voice + 5).map { center(it, 1, 10) }.median() - center(0, 1, 10) >= 100) ->
                Finding(false, "Голос начинается почти сразу, без долгого выдоха.")
            else -> null
        }
    }

    fun ship(s: DrillSignal): Finding? = with(s) {
        // Exclude the shared /ʃ/ and the release of /p/ before measuring
        // the vowel. The two band centroids are not formant estimates.
        val start = (1 until frames).firstOrNull { level[it] > 0.3 && roughness[it] < 0.64 } ?: return null
        val noise = (0 until start).filter { level[it] > maxOf(0.045, noiseGate) && roughness[it] > 1.0 }
        if (noise.size !in 4..32 || start - noise.last() > 4 ||
            noise.map { center(it, 18, 74) }.median() !in 2700.0..5600.0) return null
        val vowel = (start until frames).takeWhile { roughness[it] < 0.74 && level[it] > 0.16 }
        if (vowel.size !in 5..38 || frames - vowel.last() > 34) return null
        if ((vowel.last() + 1 until frames).count { roughness[it] > 1.0 && level[it] > 0.06 } > 5)
            return null
        val low = vowel.map { center(it, 2, 9) }.median()
        val high = vowel.map { center(it, 14, 33) }.median()
        return when {
            low in 300.0..550.0 && high in 1600.0..2600.0 && high / low < 6.3 ->
                Finding(false, "После /ʃ/ слышна более открытая гласная.")
            // A short /ɪ/ can have high second-band energy too. Require
            // sustained evidence before suggesting the tenser vowel.
            (vowel.size >= 11 || vowel.size >= 9 && vowel.size >= noise.size) && low in 200.0..350.0 && high >= 2100.0 && high / low > 7.0 ->
                Finding(true, "После /ʃ/ слышна более закрытая гласная.")
            else -> null
        }
    }

    fun spanishR(s: DrillSignal): Finding? = with(s) {
        // A trough can be caused by a single pitch period. Require
        // sustained vowels on both sides and actual recovery between taps.
        val start = indices.firstOrNull { level[it] > 0.2 } ?: return null
        val end = indices.lastOrNull { level[it] > 0.2 } ?: return null
        val n = end + 1 - start
        if (n !in 15..75 || roughness.slice(start..end).count { it > 0.9 } > 2) return null
        val mid = start + n / 5..end - n / 5
        val dips = mid.filter { i ->
            val side = minOf(strongest(i - 4, i), strongest(i + 1, i + 5))
            side >= 0.25 && level[i] < side * 0.60 && level[i] < level[i - 1] && level[i] <= level[i + 1]
        }
        if (dips.isEmpty()) return null
        val first = dips.first()
        val last = dips.last()
        if (strongest(start, first) < 0.45 || strongest(last + 1, end + 1) < 0.45) return null
        if (dips.size in 2..4 && dips.zipWithNext().all { (x, y) ->
                y - x in 2..5 && strongest(x + 1, y) > 1.8 * maxOf(level[x], level[y])
            }) return Finding(true, "В середине слова слышны несколько коротких прерываний.")
        val edge = minOf(strongest(first - 4, first), strongest(first + 1, first + 5))
        if (dips.size == 1 && level[first] < edge * 0.38 &&
            strongest(first - 2, first) >= 0.70 * strongest(start, first) &&
            strongest(first + 1, first + 3) >= 0.70 * strongest(first + 1, end + 1) &&
            mid.count { level[it] < edge * 0.55 } <= 2)
            return Finding(false, "В середине слова слышно одно короткое прерывание.")
        return null
    }

    fun spanishStress(s: DrillSignal): Finding? = with(s) {
        val split = dip(frames / 4..frames * 3 / 4, frames / 3, 0.30) ?: return null
        // Four frames of vowel must fit on each side, including at
        // the shortest accepted duration and an off-centre boundary.
        if (split < 4 || frames - split - 1 < 4) return null
        // /p/ should have a brief interval of low energy without sustained hiss.
        if ((split - 3..split + 3).count { roughness[it] > 0.8 && level[it] > 0.02 } > 1 ||
            indices.count { roughness[it] > 0.88 && level[it] > 0.035 } > 3) return null
        fun vowel(range: IntRange): Pair<Double, Double>? {
            val peak = range.maxOf { level[it] }
            val loud = range.filter { level[it] > peak * 0.45 && roughness[it] < 0.8 }
            if (peak < 0.28 || loud.size < 4 || loud.last() - loud.first() > loud.size + 2) return null
            return peak to sqrt(loud.sumOf { level[it] * level[it] })
        }
        val (a, energyA) = vowel(0 until split) ?: return null
        val (b, energyB) = vowel(split + 1 until frames) ?: return null
        // Final lengthening is common even without final stress.
        return when {
            a > b * 1.2 && energyA > energyB * 1.3 -> Finding(false, "По силе звучания выделяется первый слог.")
            b > a * 1.35 && energyB > energyA * 1.55 -> Finding(true, "По силе звучания выделяется второй слог.")
            else -> null
        }
    }

    fun sibilant(s: DrillSignal, english: Boolean): Finding? = with(s) {
        val vowel = (1 until frames).firstOrNull { level[it] > 0.24 && roughness[it] < 0.75 } ?: return null
        val gate = maxOf(if (english) 0.015 else 0.03, noiseGate)
        val hiss = (0 until vowel).filter { level[it] >= gate && roughness[it] >= 0.95 }
        if (hiss.size !in 5..40 || vowel - hiss.last() > 4 || hiss.last() - hiss.first() > hiss.size + 4) return null
        if ((0 until hiss.first()).count { roughness[it] < 0.7 && level[it] > 0.12 } >= 4 ||
            vowel + 4 > frames || (vowel until vowel + 4).any { roughness[it] > 0.8 || level[it] < 0.14 })
            return null
        val centers = hiss.map { center(it, 18, 74) }
        if (english) {
            val strength = sqrt(hiss.map { level[it] * level[it] }.average())
            val center = centers.median()
            val rough = hiss.map { roughness[it] }.median()
            return when {
                (center > 5200 && strength > 0.13) ||
                    (strength > 0.19 && center > 4200 && rough > 1.5) ->
                    Finding(true, "В начале слова слышен сильный высокочастотный свист.")
                center < 4600 && strength in 0.03..0.11 && rough < 1.5 ->
                    Finding(false, "Шум перед гласной слабый, без выраженного свиста.")
                else -> null
            }
        }
        return when {
            centers.median() > 5300 && centers.count { it > 5000 } * 4 >= 3 * hiss.size ->
                Finding(false, "В начале слога преобладает высокочастотный свист.")
            centers.median() < 4550 && centers.count { it < 4850 } * 4 >= 3 * hiss.size ->
                Finding(true, "В начале слога преобладает более низкий шипящий звук.")
            else -> null
        }
    }
}
