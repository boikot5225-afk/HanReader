package com.hanreader.app.reader

import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp

/** A label can move a little along its own word. At a page edge a pointer identifies the anchor. */
private class Label(
    val layout: TextLayoutResult,
    val preferredX: Float,
    val minX: Float,
    val maxX: Float,
    val compact: Boolean
)

private class Plan(
    val previous: Plan?,
    val label: Label?,
    val left: Float,
    val right: Float
)

/**
 * Order-preserving fit for one line. Keep the leftmost possible end for each count of complete
 * translations. A compact marker has its own reserved place above the word. Once the best count
 * is known, walk back from the right margin and restore centring wherever space permits.
 * The states are bounded by the number of *visible hints on one line*, not the chapter size.
 */
internal fun fitGlossLine(
    line: List<Placed>,
    metrics: RubyMetrics,
    widthPx: Float,
    text: (Placed) -> String
): List<GlossPlaced> {
    if (line.isEmpty() || widthPx < 1f) return emptyList()
    val maxWidth = widthPx.toInt()
    val ellipsis = metrics.gloss("…", maxWidth)
    val density = ellipsis.layoutInput.density
    val centres = line.map { (it.x + minOf(it.x + it.width, widthPx)) / 2f }
    // Keep even a narrow glyph at the margin tappable, without taking space from its neighbours.
    val gap = minOf(with(density) { 3.dp.toPx() },
        (centres.zipWithNext { a, b -> b - a }.minOrNull() ?: widthPx) / 3f)
    var paths = mapOf(0 to Plan(null, null, 0f, -gap))
    for ((i, p) in line.withIndex()) {
        val centre = centres[i]
        val full = metrics.gloss(text(p), maxWidth)
        val width = full.size.width.toFloat()
        val choices = ArrayList<Label>(2)
        if (width > 0 && !full.hasVisualOverflow && width <= widthPx) {
            val ideal = (centre - width / 2f).coerceIn(0f, widthPx - width)
            val shift = minOf(with(density) { 8.dp.toPx() }, p.width / 4f, width / 4f)
            choices += Label(full, ideal, maxOf(0f, ideal - shift), minOf(widthPx - width, ideal + shift), false)
        }
        val room = minOf(
            if (i == 0) 2f * centre else centre - centres[i - 1] - gap,
            if (i == line.lastIndex) 2f * (widthPx - centre) else centres[i + 1] - centre - gap
        ).toInt().coerceAtLeast(1)
        val marker = if (ellipsis.size.width <= room) ellipsis else metrics.gloss("…", room)
        val mx = (centre - marker.size.width / 2f).coerceIn(0f, widthPx - marker.size.width)
        choices += Label(marker, mx, mx, mx, true)

        val next = HashMap<Int, Plan>()
        for ((count, prev) in paths) for (choice in choices) {
            val left = maxOf(prev.right + gap, choice.minX)
            if (left > choice.maxX + 0.01f) continue
            val right = left + choice.layout.size.width
            val score = if (choice.compact) count else count + 1
            if (right < (next[score]?.right ?: Float.POSITIVE_INFINITY)) {
                next[score] = Plan(prev, choice, left, right)
            }
        }
        paths = next
    }
    var path = paths.maxByOrNull { it.key }?.value ?: return emptyList()
    val placed = ArrayList<GlossPlaced>(line.size)
    var end = widthPx
    for (i in line.indices.reversed()) {
        val label = checkNotNull(path.label)
        val x = maxOf(path.left, minOf(label.preferredX, end - label.layout.size.width))
        val p = line[i]
        placed += GlossPlaced(p.token, x, p.lineTop, label.layout, centres[i], label.compact)
        end = x - gap
        path = checkNotNull(path.previous)
    }
    placed.reverse()
    return placed
}
