package com.hanreader.app.writing

import kotlin.math.ceil

/** A highlighted part of the writing square, in cells of its 5 x 5 grid; right and bottom are exclusive. */
internal data class WritingZone(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal const val ZONE_GRID = 5
private const val ZONE_STEP = 0.02f
/** Share of the ready strokes inside the frame of the missing part from which the part encloses them. */
private const val ENCLOSING = 0.5f

/**
 * Where to write the [target] strokes. Coarse on purpose: a zone shows the place, not the strokes.
 * An ordinary part gets one solid rectangle. A part that encloses the [ready] strokes, like 辶 in 通,
 * keeps separate cells along its own edges, otherwise the whole square would be highlighted.
 */
internal fun writingZones(target: List<List<StrokePoint>>, ready: List<List<StrokePoint>>): List<WritingZone> {
    val points = target.flatMap(::dense)
    if (points.isEmpty()) return emptyList()
    val cells = points.map { cell(it.x) to cell(it.y) }.distinct()
    val x = points.minOf { it.x }..points.maxOf { it.x }
    val y = points.minOf { it.y }..points.maxOf { it.y }
    val others = ready.flatMap(::dense)
    if (others.isNotEmpty() && others.count { it.x in x && it.y in y } >= others.size * ENCLOSING)
        return cells.map { (column, row) -> WritingZone(column, row, column + 1, row + 1) }
    return listOf(WritingZone(cells.minOf { it.first }, cells.minOf { it.second },
        cells.maxOf { it.first } + 1, cells.maxOf { it.second } + 1))
}

private fun cell(value: Float) = (value * ZONE_GRID).toInt().coerceIn(0, ZONE_GRID - 1)

/** Model lines have few points: without the points between them a long stroke would leave gaps. */
private fun dense(stroke: List<StrokePoint>): List<StrokePoint> = stroke.take(1) + stroke.zipWithNext().flatMap { (a, b) ->
    val steps = ceil(StrokeGeometry.length(listOf(a, b)) / ZONE_STEP).toInt().coerceAtLeast(1)
    (1..steps).map { StrokePoint(a.x + (b.x - a.x) * it / steps, a.y + (b.y - a.y) * it / steps) }
}
