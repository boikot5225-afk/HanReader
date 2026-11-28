package com.hanreader.app.reader

import com.hanreader.app.zh.TokenKind

internal data class SpeechMarker(val frame: Int, val range: IntRange)

internal class SpeechTimeline private constructor(private val cues: List<Pair<Int, IntRange>>, val estimated: Boolean) {
    fun wordAt(positionMs: Int): IntRange? {
        val i = cues.binarySearchBy(positionMs) { it.first }
        return cues.getOrNull(if (i >= 0) i else -i - 2)?.second
    }

    companion object {
        fun create(speech: Spoken, tokens: List<RToken>, sampleRate: Int, markers: List<SpeechMarker>,
            durationMs: Int, estimatedUnitMs: Float = 0f): SpeechTimeline {
            val words = tokens.filter { it.kind == TokenKind.HAN && it.start < speech.end && it.end > speech.start }
            val timed = if (sampleRate > 0 && durationMs > 0) markers.mapNotNull { marker ->
                val ms = marker.frame * 1_000L / sampleRate
                if (ms in 0 until durationMs.toLong()) ms.toInt() to marker.range else null
            }.distinctBy { it.first } else emptyList()
            val covered = words.count { token ->
                timed.any { (_, span) -> span.first < token.end && span.last >= token.start }
            }
            // A single broad range or a few isolated markers cannot track an entire fragment.
            if (timed.isNotEmpty() && (words.size <= 1 || timed.size > 1 && covered * 4 >= words.size * 3))
                return SpeechTimeline(timed, false)
            if (words.isEmpty() || durationMs <= 0 && estimatedUnitMs <= 0f)
                return SpeechTimeline(emptyList(), true)

            var offset = speech.start
            var elapsed = 0.0
            val weights = words.map { token ->
                val start = maxOf(token.start, speech.start)
                val end = minOf(token.end, speech.end)
                elapsed += pauseWeight(speech.text, offset - speech.start, start - speech.start)
                val at = elapsed
                val letters = (start until end).count { speech.text[it - speech.start].isLetterOrDigit() }
                elapsed += letters.coerceAtLeast(1)
                offset = end
                at to (start until end)
            }
            elapsed += pauseWeight(speech.text, offset - speech.start, speech.text.length)
            val unitMs = if (durationMs > 0) durationMs / elapsed else estimatedUnitMs.toDouble()
            return SpeechTimeline(weights.map { (at, span) -> (at * unitMs).toInt() to span }, true)
        }

        private fun pauseWeight(text: String, from: Int, to: Int): Double =
            (from until to).sumOf { i ->
                when (text[i]) {
                    '，', '、', ',', '；', ';', ':', '：' -> 0.85
                    '。', '.', '！', '？', '!', '?', '…' -> 1.2
                    else -> 0.0
                }
            }
    }
}
