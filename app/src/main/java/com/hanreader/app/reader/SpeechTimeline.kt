package com.hanreader.app.reader

import com.hanreader.app.zh.TokenKind

internal data class SpeechMarker(val frame: Int, val range: IntRange)

/** Snap a range inside a single word to the displayed word. Reject phrases and punctuation. */
internal fun markedWord(range: IntRange, words: List<IntRange>): IntRange? {
    val first = words.binarySearchBy(range.first) { it.last }.let { if (it < 0) -it - 1 else it }
    val word = words.getOrNull(first) ?: return null
    return word.takeIf { it.first <= range.last && (words.getOrNull(first + 1)?.first ?: Int.MAX_VALUE) > range.last }
}

internal fun speechWords(speech: Spoken, tokens: List<RToken>): List<IntRange> = tokens.mapNotNull { token ->
    if (token.kind != TokenKind.HAN && (token.kind != TokenKind.OTHER || token.text.none(Char::isDigit))) return@mapNotNull null
    val start = maxOf(speech.start, token.start)
    val end = minOf(speech.end, token.end)
    if (start < end) start until end else null
}

internal class SpeechTimeline private constructor(private val cues: List<Pair<Int, IntRange>>, val estimated: Boolean) {
    fun wordAt(positionMs: Int): IntRange? {
        val i = cues.binarySearchBy(positionMs) { it.first }
        return cues.getOrNull(if (i >= 0) i else -i - 2)?.second
    }

    companion object {
        fun create(speech: Spoken, tokens: List<RToken>, sampleRate: Int, markers: List<SpeechMarker>,
            durationMs: Int, estimatedUnitMs: Float = 0f, pauses: AudioPauses? = null,
            estimateWords: Boolean = true): SpeechTimeline {
            val words = speechWords(speech, tokens)
            val timed = if (sampleRate > 0 && durationMs > 0) markers.mapNotNull { marker ->
                val ms = marker.frame * 1_000L / sampleRate
                if (ms !in 0 until durationMs.toLong()) null
                else markedWord(marker.range, words)?.let { ms.toInt() to it }
            } else emptyList()
            val ordered = timed.zipWithNext().all { (a, b) -> a.first < b.first && a.second.first < b.second.first }
            val coverage = if (estimateWords) (words.size * 3 + 3) / 4 else words.size
            if (ordered && timed.isNotEmpty() && timed.first().second == words.first() &&
                timed.last().second == words.last() && timed.size >= coverage)
                return SpeechTimeline(timed, false)
            if (!estimateWords || words.isEmpty() || durationMs <= 0 && estimatedUnitMs <= 0f)
                return SpeechTimeline(emptyList(), true)

            if (pauses != null && durationMs > 0) aligned(speech, words, pauses, durationMs)?.let { return it }

            var offset = speech.start
            var elapsed = 0.0
            val weights = words.map { word ->
                val start = word.first
                val end = word.last + 1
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

        /**
         * Without word markers: the recording's silences mark the commas and full stops, so each phrase
         * gets its own stretch of audio and the error of the estimate stays inside one phrase.
         */
        private fun aligned(speech: Spoken, spans: List<IntRange>, pauses: AudioPauses, durationMs: Int): SpeechTimeline? {
            val from = pauses.speechStartMs.coerceIn(0, durationMs)
            val to = pauses.speechEndMs.coerceIn(from, durationMs)
            if (to - from < 50) return null
            val letters = spans.map { span -> span.count { speech.text[it - speech.start].isLetterOrDigit() }.coerceAtLeast(1) }
            // Word i begins a new phrase when punctuation stands between it and the previous word.
            val breaks = (1 until spans.size).filter { i ->
                pauseWeight(speech.text, spans[i - 1].last + 1 - speech.start, spans[i].first - speech.start) > 0
            }
            val gaps = pauses.gaps.filter { it.first > from && it.last < to }
            val chosen = if (breaks.isNotEmpty() && gaps.size >= breaks.size)
                gaps.sortedByDescending { it.last - it.first }.take(breaks.size).sortedBy { it.first } else null
            val starts = listOf(0) + (chosen?.let { breaks } ?: emptyList())
            val ends = starts.drop(1) + spans.size
            val cues = ArrayList<Pair<Int, IntRange>>()
            for (g in starts.indices) {
                val audioFrom = if (g == 0) from else chosen!![g - 1].last + 1
                val audioTo = if (g == starts.lastIndex) to else chosen!![g].first
                val group = starts[g] until ends[g]
                val total = group.sumOf { letters[it] }.toDouble()
                var done = 0
                for (i in group) {
                    cues += (audioFrom + (audioTo - audioFrom) * done / total).toInt() to spans[i]
                    done += letters[i]
                }
            }
            return SpeechTimeline(cues, true)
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
