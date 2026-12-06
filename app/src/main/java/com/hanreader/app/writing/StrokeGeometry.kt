package com.hanreader.app.writing

import kotlin.math.hypot

/** Pure geometry of a stroke's median line, for drawing it step by step. */
object StrokeGeometry {
    fun length(points: List<StrokePoint>): Float =
        points.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.sum()

    /** The first [fraction] (0..1) of the line by length; the last point is interpolated. */
    fun partial(points: List<StrokePoint>, fraction: Float): List<StrokePoint> {
        if (points.size < 2 || fraction >= 1f) return points
        if (fraction <= 0f) return points.take(1)
        var left = length(points) * fraction
        val out = arrayListOf(points.first())
        for ((a, b) in points.zipWithNext()) {
            val step = hypot(b.x - a.x, b.y - a.y)
            if (step >= left) {
                val t = if (step == 0f) 0f else left / step
                out += StrokePoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                return out
            }
            out += b
            left -= step
        }
        return out
    }
}
