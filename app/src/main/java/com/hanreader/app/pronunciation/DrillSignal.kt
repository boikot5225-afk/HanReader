package com.hanreader.app

import kotlin.math.sqrt

/**
 * 10 ms acoustic landmarks in one isolated word. Use the original 16 kHz
 * samples, including weak unvoiced consonants the pitch track may have cut.
 * These are relative amplitudes, not calibrated sound pressure levels.
 */
internal class DrillSignal private constructor(
    val level: DoubleArray,
    val roughness: DoubleArray,
    val noiseGate: Double,
    private val samples: ShortArray,
    private val first: Int,
    private val phase: Int
) {
    val frames get() = level.size
    val indices get() = level.indices
    val startsAtEdge get() = first <= 1

    fun strongest(from: Int, until: Int): Double =
        (from.coerceAtLeast(0) until until.coerceAtMost(frames)).maxOfOrNull { level[it] } ?: 0.0

    // A closure between two vowels should be well below *both* flanking
    // peaks. A fading vowel or a quiet onset by itself is not a boundary.
    fun dip(range: IntRange, radius: Int, maxRatio: Double): Int? {
        fun ratio(i: Int): Double {
            val sides = minOf(strongest(i - radius, i), strongest(i + 1, i + radius + 1))
            if (sides < 0.2) return Double.POSITIVE_INFINITY
            return (level[i - 1] + 2 * level[i] + level[i + 1]) / (4 * sides)
        }
        val pos = range.filter { it in 1 until frames - 1 }.minByOrNull(::ratio) ?: return null
        return pos.takeIf { ratio(it) < maxRatio }
    }

    private fun window(frame: Int): DoubleArray {
        val offset = (first + frame) * N + phase
        return DoubleArray(N) { samples[offset + it] * hann[it] }
    }

    fun bandShare(frame: Int, low: Int, high: Int): Double {
        val window = window(frame)
        var band = 0.0
        var total = 0.0
        for (bin in 1..74) {
            val value = PhoneContrast.power(window, coefficients[bin])
            total += value
            if (bin in low..high) band += value
        }
        return band / total.coerceAtLeast(1.0)
    }

    fun center(frame: Int, low: Int, high: Int): Double {
        val window = window(frame)
        var sum = 0.0
        var moment = 0.0
        for (bin in low..high) {
            val value = PhoneContrast.power(window, coefficients[bin])
            sum += value
            moment += bin * value
        }
        return 100 * moment / sum.coerceAtLeast(1.0)
    }

    companion object {
        private const val N = SpeechAnalysis.RATE / 100
        private val hann = DoubleArray(N) { 0.5 - 0.5 * kotlin.math.cos(2 * kotlin.math.PI * it / (N - 1)) }
        private val coefficients = DoubleArray(N / 2) { 2 * kotlin.math.cos(2 * kotlin.math.PI * it / N) }

        fun extract(pcm: ShortArray, phase: Int = 0): DrillSignal? {
            require(phase in 0 until N)
            if (pcm.size !in N * 12..SpeechAnalysis.RATE * SpeechAnalysis.MAX_SECONDS) return null
            val count = (pcm.size - phase) / N
            val rough = DoubleArray(count)
            val rms = DoubleArray(count) { frame ->
                var sum = 0.0
                var square = 0.0
                var diff = 0.0
                val start = N * frame + phase
                for (i in start until start + N) {
                    val x = pcm[i].toDouble()
                    sum += x
                    square += x * x
                    if (i > start) {
                        val delta = x - pcm[i - 1]
                        diff += delta * delta
                    }
                }
                val energy = (square - sum * sum / N).coerceAtLeast(1.0)
                rough[frame] = sqrt(diff / energy)
                sqrt(energy / N)
            }
            val sorted = rms.sorted()
            val peak = sorted.last()
            if (peak < 12 || sorted[count / 10] > peak * 0.20) return null
            for (i in rms.indices) rms[i] /= peak
            // A single click must not move a boundary into room silence.
            val noiseGate = minOf(0.12, 2.0 * sorted[count / 10] / peak)
            val gate = maxOf(0.025, noiseGate)
            val start = (0 until count - 1).firstOrNull { rms[it] > gate && rms[it + 1] > gate } ?: return null
            val end = (1 until count).lastOrNull { rms[it] > gate && rms[it - 1] > gate } ?: return null
            if (end - start + 1 !in 12..160) return null
            return DrillSignal(rms.copyOfRange(start, end + 1), rough.copyOfRange(start, end + 1), noiseGate, pcm, start, phase)
        }
    }
}
