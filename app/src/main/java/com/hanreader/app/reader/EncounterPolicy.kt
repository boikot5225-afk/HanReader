package com.hanreader.app.reader

/** A brief glimpse is insufficient evidence even for a passive encounter. */
internal const val WORD_ENCOUNTER_DWELL_MS = 1_800L

/** A small slice of a neighbouring page or a clipped baseline should not count as reading. */
internal fun sufficientlyVisible(start: Float, end: Float, viewStart: Float, viewEnd: Float): Boolean {
    val extent = minOf(end - start, viewEnd - viewStart)
    return extent > 0f && minOf(end, viewEnd) - maxOf(start, viewStart) >= 0.8f * extent
}

/** Merge actual overlaps while keeping off-screen gaps out of the observed text. */
internal fun encounterRanges(spans: List<WikiVisibleSpan>): List<WikiVisibleSpan> = buildList {
    for (span in spans.sortedWith(compareBy({ it.block }, { it.start }))) {
        if (span.block < 0 || span.start < 0 || span.start >= span.end) continue
        val previous = lastOrNull()
        if (previous != null && previous.block == span.block && previous.end >= span.start) {
            if (previous.end < span.end) this[lastIndex] = previous.copy(end = span.end)
        } else add(span)
    }
}

/**
 * Continuous visibility at source positions, using a monotonic UI clock. Slow scrolling
 * can reveal a line every few frames. The lines still on screen retain their own time.
 * No per-word timers, chapter scan or data from a previous page are needed.
 */
internal class EncounterWindow {
    private data class Slice(val span: WikiVisibleSpan, val since: Long)
    private var slices: List<Slice> = emptyList()

    fun update(visible: List<WikiVisibleSpan>, now: Long) {
        val previous = slices
        var cursor = 0
        slices = buildList {
            for (current in encounterRanges(visible)) {
                var start = current.start
                while (cursor < previous.size) {
                    val (old, since) = previous[cursor]
                    if (old.block > current.block || (old.block == current.block && old.start >= current.end)) break
                    if (old.block == current.block && old.end > start) {
                        if (old.start > start) add(Slice(current.copy(start = start, end = old.start), now))
                        start = minOf(old.end, current.end)
                        add(Slice(current.copy(start = maxOf(current.start, old.start), end = start), minOf(now, since)))
                        if (old.end >= current.end) break
                    }
                    cursor++
                }
                if (start < current.end) add(Slice(current.copy(start = start), now))
            }
        }
    }

    fun ready(now: Long): List<WikiVisibleSpan> = encounterRanges(slices.mapNotNull { slice ->
        if (now - slice.since >= WORD_ENCOUNTER_DWELL_MS) slice.span else null
    })

    fun nextDelay(now: Long): Long? = slices.mapNotNull {
        (WORD_ENCOUNTER_DWELL_MS - (now - it.since)).takeIf { delay -> delay > 0 }
    }.minOrNull()
}
