package com.hanreader.app.media

/** One recognised word with its time in the whole recording (ms). */
data class TimedWord(val text: String, val startMs: Long, val endMs: Long)

/** Characters [start, end) of a paragraph, heard from [t0] to [t1] ms. */
data class MediaSpan(val start: Int, val end: Int, val t0: Long, val t1: Long)

data class MediaParagraph(val text: String, val sentences: List<MediaSpan>, val words: List<MediaSpan>)

data class MediaChapter(val title: String, val paragraphs: List<MediaParagraph>)

/**
 * Turns one recognised piece (its text and word timings) into paragraphs with timed sentences.
 * The service returns one segment per request, so sentences and paragraphs are made here.
 */
object Transcript {
    private const val CLOSING = "”’」』\")）»"
    /** A pause this long between sentences starts a new paragraph. */
    const val PARAGRAPH_PAUSE_MS = 1500L
    const val PARAGRAPH_SENTENCES = 4
    /** A sentence without punctuation longer than this is cut at pauses between words. */
    const val LONG_SENTENCE = 120
    const val WORD_PAUSE_MS = 600L

    fun paragraphs(rawText: String, words: List<TimedWord>, sentenceEnd: String): List<MediaParagraph> {
        val text = normalize(rawText)
        return paragraphsWithTimings(text, align(text, words), sentenceEnd)
    }

    internal fun normalize(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    internal fun paragraphsWithTimings(text: String, placed: List<MediaSpan>, sentenceEnd: String,
                                       breaks: List<Int> = emptyList()): List<MediaParagraph> {
        if (text.isEmpty()) return emptyList()
        val endings = sentenceEnd.replace("\n", "")
        val sentences = (listOf(0) + breaks + text.length).zipWithNext().flatMap { (from, to) ->
            sentences(text.substring(from, to), endings).map { (from + it.first)..(from + it.last) }
        }
            .flatMap { splitLong(text, it, placed) }
            .map { r -> timed(r, placed) }
        fillTimes(sentences)
        return group(text, sentences, placed, breaks)
    }

    /** Words found in [text] in order; a word the text does not contain keeps no place. */
    internal fun align(text: String, words: List<TimedWord>): List<MediaSpan> {
        val out = ArrayList<MediaSpan>()
        var cursor = 0
        for (w in words) {
            val token = w.text.trim()
            if (token.isEmpty()) continue
            var at = text.indexOf(token, cursor)
            var len = token.length
            if (at < 0 || at - cursor > 200) {
                // "door." in the words but "door," in the text: look for the letters alone.
                val core = token.trim { !it.isLetterOrDigit() }
                if (core.isEmpty()) continue
                at = text.indexOf(core, cursor)
                len = core.length
                if (at < 0 || at - cursor > 200) continue
            }
            cursor = at + len
            // Punctuation alone (。 as a word) is not something to highlight.
            if ((at until at + len).none { text[it].isLetterOrDigit() }) continue
            out += MediaSpan(at, at + len, w.startMs, maxOf(w.startMs, w.endMs))
        }
        return out
    }

    internal fun sentences(text: String, sentenceEnd: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        fun add(from: Int, to: Int) {
            var a = from; var b = to
            while (a < b && text[a].isWhitespace()) a++
            while (b > a && text[b - 1].isWhitespace()) b--
            if (a < b && (a until b).any { text[it].isLetterOrDigit() }) out += a until b
            // Stray punctuation joins the sentence before it.
            else if (a < b && out.isNotEmpty()) out[out.lastIndex] = out.last().first until b
        }
        var s = 0
        var i = 0
        while (i < text.length) {
            if (text[i] in sentenceEnd && com.hanreader.app.lang.SentenceBoundary.ends(text, i)) {
                var e = i + 1
                while (e < text.length && (text[e] in sentenceEnd || text[e] in CLOSING)) e++
                add(s, e)
                s = e
                i = e
            } else i++
        }
        add(s, text.length)
        return out
    }

    /** Long unpunctuated speech is cut where the speaker paused. */
    private fun splitLong(text: String, r: IntRange, words: List<MediaSpan>): List<IntRange> {
        if (r.last + 1 - r.first <= LONG_SENTENCE) return listOf(r)
        val inside = words.filter { it.start >= r.first && it.end <= r.last + 1 }
        val out = ArrayList<IntRange>()
        var from = r.first
        for (k in 1 until inside.size) {
            val next = inside[k]
            if (next.t0 - inside[k - 1].t1 >= WORD_PAUSE_MS && next.start - from >= 20) {
                var end = next.start
                while (end > from && text[end - 1].isWhitespace()) end--
                out += from until end
                from = next.start
            }
        }
        out += from..r.last
        return out
    }

    private class Timed(val range: IntRange, var t0: Long, var t1: Long, val known: Boolean)

    private fun timed(r: IntRange, words: List<MediaSpan>): Timed {
        val inside = words.filter { it.start in r }
        return if (inside.isEmpty()) Timed(r, -1, -1, false) else Timed(r, inside.first().t0, inside.maxOf { it.t1 }, true)
    }

    /** A sentence without any recognised word takes the time between its neighbours. */
    private fun fillTimes(list: List<Timed>) {
        for ((i, t) in list.withIndex()) {
            if (t.known) continue
            val before = list.subList(0, i).lastOrNull { it.t1 >= 0 }?.t1 ?: 0L
            val after = list.subList(i + 1, list.size).firstOrNull { it.known }?.t0 ?: before
            t.t0 = before
            t.t1 = maxOf(before, after)
        }
    }

    private fun group(text: String, sentences: List<Timed>, words: List<MediaSpan>, breaks: List<Int>): List<MediaParagraph> {
        val groups = ArrayList<MutableList<Timed>>()
        for (s in sentences) {
            val current = groups.lastOrNull()
            val gap = current?.let { s.t0 - it.last().t1 } ?: 0L
            if (current == null || current.size >= PARAGRAPH_SENTENCES || gap >= PARAGRAPH_PAUSE_MS ||
                breaks.any { it > current.last().range.last && it <= s.range.first }) groups += mutableListOf(s)
            else current += s
        }
        return groups.map { g ->
            val from = g.first().range.first
            val to = g.last().range.last + 1
            MediaParagraph(
                text.substring(from, to),
                g.map { MediaSpan(it.range.first - from, it.range.last + 1 - from, it.t0, it.t1) },
                words.filter { it.start >= from && it.end <= to }.map { it.copy(start = it.start - from, end = it.end - from) }
            )
        }
    }

    /** Paragraphs of the whole recording in chapters of about [minutes] minutes, each titled by its time. */
    fun chapters(paragraphs: List<MediaParagraph>, minutes: Int = 15): List<MediaChapter> {
        val span = minutes * 60_000L
        val out = ArrayList<MutableList<MediaParagraph>>()
        var started = 0L
        for (p in paragraphs) {
            val t0 = p.sentences.firstOrNull()?.t0 ?: started
            if (out.isEmpty() || t0 - started >= span) { out += mutableListOf(p); started = t0 } else out.last() += p
        }
        return out.map { list ->
            val a = list.first().sentences.firstOrNull()?.t0 ?: 0L
            val b = list.last().sentences.lastOrNull()?.t1 ?: a
            MediaChapter(clock(a) + "–" + clock(b), list)
        }
    }

    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}

/** Where to cut a long recording: near every [target] frames, at the quietest moment around it. */
object MediaChunks {
    /** [levels]: loudness of each 100 ms frame. Returns frame indexes of the cuts (not 0, not the end). */
    fun cuts(levels: FloatArray, target: Int = 3000, window: Int = 300): List<Int> {
        val out = ArrayList<Int>()
        var last = 0
        while (levels.size - last > target + target / 3) {
            val center = last + target
            val from = (center - window).coerceAtLeast(last + target / 2)
            val to = (center + window).coerceAtMost(levels.size - target / 4)
            var best = center
            var bestLevel = Float.MAX_VALUE
            for (f in from until to) {
                // The quietest half second, not one quiet frame inside a word.
                var sum = 0f
                for (k in f - 2..f + 2) sum += levels.getOrElse(k) { 0f }
                if (sum < bestLevel) { bestLevel = sum; best = f }
            }
            out += best
            last = best
        }
        return out
    }
}
