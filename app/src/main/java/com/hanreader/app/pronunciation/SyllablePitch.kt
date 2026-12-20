package com.hanreader.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2

/** A second pitch pass for one Mandarin syllable. Suppress high harmonics
 * before finding periods, especially in the rapid fall of a fourth tone.
 * Keep the original 20 ms timeline, silence, clipping and noise decisions. */
internal object SyllablePitch {
    private const val N = 320 // 40 ms at 8 kHz
    private val filter = DoubleArray(31) { (1 - cos(2 * PI * it / 30)) / 30 }

    fun refine(pcm: ShortArray, trace: VoiceTrace): VoiceTrace {
        if (trace.clipping || !trace.timingReliable || trace.pauses != 0 || trace.millis !in 140..1600)
            return trace
        val first = (trace.startFrame * 160 - 80).coerceAtLeast(0)
        val end = minOf(pcm.size / 2, (trace.startFrame + trace.energy.size) * 160 + 80)
        if (end - first < N) return trace
        val band = DoubleArray(end - first) { i ->
            val center = (i + first) * 2
            var sum = 0.0
            for (j in filter.indices) sum += filter[j] * pcm[(center + j - 15).coerceIn(pcm.indices)]
            sum
        }
        val frequencies = trace.energy.mapIndexed { frame, amp ->
            if (amp < 0.055f) null else {
                val start = ((trace.startFrame + frame) * 160 - 80 - first).coerceIn(0, band.size - N)
                frequency(band, start)
            }
        }
        val valid = frequencies.filterNotNull().sorted()
        if (valid.isEmpty()) return trace.copy(pitch = frequencies.map { null })
        val median = valid[valid.size / 2]
        val contour = frequencies.mapIndexed { i, hz ->
            if (hz == null) return@mapIndexed null
            // Ignore isolated peaks, including a period error at the very
            // start/end. Do not extrapolate through a break in voicing.
            fun near(j: Int): Boolean {
                val other = frequencies.getOrNull(j) ?: return false
                return abs(log2(hz / other)) <= 0.4
            }
            if (near(i - 1) || near(i + 1)) (12 * log2(hz / median)).toFloat() else null
        }
        return trace.copy(pitch = contour)
    }

    private fun frequency(signal: DoubleArray, start: Int): Double? {
        var sum = 0.0
        for (i in start until start + N) sum += signal[i]
        val x = DoubleArray(N) { signal[start + it] - sum / N }
        // Normalised square difference function. Both energy sums use
        // exactly the overlapping samples, even at the longest periods.
        val score = DoubleArray(131)
        var best = 0.0
        for (lag in 2..130) {
            var product = 0.0
            var energy = 0.0
            for (i in lag until N) {
                val a = x[i]
                val b = x[i - lag]
                product += a * b
                energy += a * a + b * b
            }
            score[lag] = 2 * product / energy.coerceAtLeast(1.0)
            if (lag >= 17) best = maxOf(best, score[lag])
        }
        val threshold = maxOf(0.52, best * 0.85)
        val peak = (3..129).firstOrNull {
            score[it] >= threshold && score[it] >= score[it - 1] && score[it] > score[it + 1]
        } ?: return null
        if (peak < 17) return null
        // Parabolic interpolation avoids steps of a semitone for high voices.
        val a = score[peak - 1]
        val b = score[peak]
        val c = score[peak + 1]
        val offset = 0.5 * (a - c) / (a + c - 2 * b)
        return 8000.0 / (peak + offset)
    }
}
