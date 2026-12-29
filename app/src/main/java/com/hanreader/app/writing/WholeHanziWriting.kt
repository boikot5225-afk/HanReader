package com.hanreader.app.writing

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

internal enum class HandwritingIssue(val label: String) {
    Missing("Не хватает черт"), Extra("Есть лишние черты"), Shape("Не та черта или не на своём месте"),
    Layout("Компоненты стоят не на своих местах"), Order("Сверь порядок и направление черт"),
    Confusion("Получился похожий знак"), Recall("Знак не вспомнился"),
}

/** Where a component drifted compared with the model: offsets and sizes in sign-sized units. */
internal data class LayoutDrift(val component: Int, val relativeTo: Int?, val dx: Float, val dy: Float, val scale: Float)

/** Indices in the checked model (local for a component). One stroke for direction, two for order. */
internal data class TechniqueFocus(val first: Int, val second: Int? = null)

/** How many strokes were drawn and how many the task needs, when some are extra. */
internal data class StrokeCount(val drawn: Int, val expected: Int) {
    val text: String get() = "${if (drawn - expected == 1) "Лишняя черта" else "Лишние черты"}: нужно $expected, у тебя $drawn."
}

/** «1 черта», «3 черты», «5 черт». */
internal fun strokesText(count: Int): String = "$count " + when {
    count % 100 in 11..14 -> "черт"
    count % 10 == 1 -> "черта"
    count % 10 in 2..4 -> "черты"
    else -> "черт"
}

/**
 * [issue] fails the attempt: the sign is not what was asked (strokes missing or extra, wrong strokes,
 * components swapped). [remarks] are advice only: proportions or stroke order of a recognisable sign.
 */
internal data class HandwritingCheck(
    val issue: HandwritingIssue?,
    val matching: Set<Int> = emptySet(),
    val distance: Float = Float.POSITIVE_INFINITY,
    val remarks: List<HandwritingIssue> = emptyList(),
    val drift: LayoutDrift? = null,
    val missingComponent: Int? = null,
    val guideOnly: Boolean = false,
    val technique: TechniqueFocus? = null,
    val extra: StrokeCount? = null,
) {
    val passed: Boolean get() = issue == null
    val unclassified: Boolean get() = issue == HandwritingIssue.Extra || issue == HandwritingIssue.Shape && matching.isEmpty()
    val correctForm: Boolean get() = passed || issue == HandwritingIssue.Order

    fun judged(strict: Boolean) = if (strict && passed && HandwritingIssue.Order in remarks)
        copy(issue = HandwritingIssue.Order, remarks = remarks - HandwritingIssue.Order) else this
}

/**
 * Judges the structure of a finished sign, not calligraphy. Strokes are paired one to one
 * by shape and place (optimal assignment), each stroke is checked by its own shape and its place
 * either in the whole sign or inside its component, so a component drawn larger, smaller or slightly
 * shifted still counts. Calibrated on Make Me a Hanzi medians with handwriting-like distortions
 * (component scale ±20 %, shifts, strokes 30 % shorter or longer, slant): 100 % accepted, while
 * another sign with the same stroke count or swapped components is rejected.
 */
internal object WholeHanziMatcher {
    private const val SAMPLES = 16
    private const val SHAPE_LIMIT = 0.20f
    private const val WALK_BEND_LIMIT = 0.28f
    private const val PLACE_LIMIT = 0.24f
    private const val LAYOUT_FAIL = 0.32f
    private const val LAYOUT_REMARK = 0.26f
    private const val ANCHORED_SHIFT = 0.13f
    private const val COMPONENT_SHIFT = 0.16f
    private const val TINY = 0.012f
    private const val TRACED = 0.1f
    private const val PARTIAL_COST_LIMIT = 0.28f
    private const val PARTIAL_MARGIN = 0.06f
    private const val UNAVAILABLE_PAIR = 1000f
    private const val WARP_BAND = 4
    private const val CORNER_COS = 0.54f
    private val STRETCHES = floatArrayOf(.5f, .62f, .79f, 1f, 1.26f, 1.6f, 2f)

    // Handwritten 辶 often has a short lead-in and a long rightward exit into the sweep.
    // Compare the two turns in drawing order, with the same normalisation as the printed model.
    private val handwrittenWalk by lazy {
        shape(samples(listOf(StrokePoint(0f, .1f), StrokePoint(.2f, 0f),
            StrokePoint(.02f, .55f), StrokePoint(0f, .75f), StrokePoint(.08f, .88f),
            StrokePoint(.42f, 1f))))
    }

    /** Short movements can be real strokes in dense signs. Only ordinary strokes are certain. */
    internal fun possibleStrokeCounts(drawing: List<List<StrokePoint>>): IntRange =
        drawing.count { it.size >= 2 && StrokeGeometry.length(it) >= TINY }..drawing.size

    // A few dense characters (瀝, 黧) have a real median shorter than the tap filter.
    // Keep a short movement only near such a stroke, never a tap or stationary input.
    private fun usableStrokes(drawing: List<List<StrokePoint>>, model: List<List<StrokePoint>>) =
        drawing.filter { stroke ->
            if (stroke.size < 2) return@filter false
            if (StrokeGeometry.length(stroke) >= TINY) return@filter true
            val span = size(stroke)
            span > 0f && model.any { target ->
                val length = StrokeGeometry.length(target)
                length > 0f && length < TINY && span >= length * .5f &&
                    distance(center(stroke), center(target)) <= .04f
            }
        }

    fun check(
        drawing: List<List<StrokePoint>>,
        model: List<List<StrokePoint>>,
        anchored: Boolean = false,
        components: List<Int?> = emptyList(),
        walkBendIndex: Int? = null,
    ): HandwritingCheck {
        val strokes = usableStrokes(drawing, model)
        if (strokes.isEmpty() || model.isEmpty()) return HandwritingCheck(HandwritingIssue.Recall)
        if (strokes.size < model.size) return incomplete(strokes, model, anchored, components, walkBendIndex)
        if (strokes.size > model.size) return HandwritingCheck(HandwritingIssue.Extra,
            extra = StrokeCount(strokes.size, model.size))
        val actual = (if (anchored) strokes else normalize(strokes)).map(::samples)
        val expected = (if (anchored) model else normalize(model)).map(::samples)
        val n = expected.size
        val costs = Array(n) { i -> FloatArray(n) { j -> cost(actual[i], expected[j]) + 0.04f * abs(i - j) / max(1, n - 1) } }
        val assignment = assign(costs)
        val drawnFor = IntArray(n).also { for (i in 0 until n) it[assignment[i]] = i }
        val mean = (0 until n).map { costs[it][assignment[it]] }.average().toFloat()
        val groups = (0 until n).groupBy { components.getOrNull(it) }
        val matching = mutableSetOf<Int>()
        val reversed = mutableSetOf<Int>()
        for (group in groups.values) {
            val local = normalize(group.map { actual[drawnFor[it]] }, 0.05f)
            val localModel = normalize(group.map { expected[it] }, 0.05f)
            group.forEachIndexed { k, j ->
                val user = actual[drawnFor[j]]
                val template = expected[j]
                val weight = min(1f, max(size(user), size(template)) / 0.18f)
                val forward = mean(shape(user), shape(template)) * weight
                val backward = mean(shape(user), shape(template).asReversed()) * weight
                // The rounded handwritten variant may have quite different endpoints from print.
                // Its descent fixes direction even when both distances to the print shape are high.
                val backwards = if (j == walkBendIndex && hasBend(template))
                    user.last().y < user.first().y else backward + 0.05f < forward
                if (backwards && size(template) > 0.12f) reversed += j
                val place = min(distance(center(user), center(template)), distance(center(local[k]), center(localModel[k])))
                if (fits(user, template, j == walkBendIndex) && place <= PLACE_LIMIT) matching += j
            }
        }
        if (matching.size < n) return HandwritingCheck(HandwritingIssue.Shape, matching, mean)
        val drift = if (anchored) anchoredDrift(actual, expected) else drift(actual, expected, drawnFor, components)
        // Give a recognisable component a little room, but keep isolated strokes in their slot.
        val layoutLimit = when {
            !anchored -> LAYOUT_FAIL
            n > 1 -> COMPONENT_SHIFT
            else -> ANCHORED_SHIFT
        }
        if (drift != null && hypot(drift.dx, drift.dy) > layoutLimit) return HandwritingCheck(HandwritingIssue.Layout, matching, mean, drift = drift)
        if (anchored && drift != null && (drift.scale < 0.6f || drift.scale > 1.65f))
            return HandwritingCheck(HandwritingIssue.Layout, matching, mean, drift = drift)
        val outOfOrder = (1 until n).firstOrNull { j ->
            drawnFor[j - 1] > drawnFor[j] && j !in StrokeMatcher.possibleNextStrokeIndices(listOf(j - 1, j), model)
        }
        val technique = reversed.minOrNull()?.let { TechniqueFocus(it) }
            ?: outOfOrder?.let { TechniqueFocus(it - 1, it) }
        val remarks = buildList {
            val adviceLimit = if (anchored) ANCHORED_SHIFT else LAYOUT_REMARK
            val shown = drift?.takeIf { hypot(it.dx, it.dy) > adviceLimit || it.scale < 0.7f || it.scale > 1.45f }
            if (shown != null) add(HandwritingIssue.Layout)
            if (technique != null) add(HandwritingIssue.Order)
        }
        return HandwritingCheck(null, matching, mean, remarks, drift?.takeIf { HandwritingIssue.Layout in remarks },
            technique = technique)
    }

    private fun incomplete(strokes: List<List<StrokePoint>>, model: List<List<StrokePoint>>,
        anchored: Boolean, components: List<Int?>, walkBendIndex: Int?): HandwritingCheck {
        // A partial drawing can have a smaller bounding box simply because an outer stroke is missing.
        val onPad = partialMatches(strokes.map(::samples), model.map(::samples), walkBendIndex)
        val scaled = if (anchored) null else partialMatches(normalize(strokes).map(::samples),
            normalize(model).map(::samples), walkBendIndex)
        val matching = when {
            onPad == null -> scaled.orEmpty()
            scaled == null || onPad == scaled -> onPad
            else -> emptySet()
        }
        val missingComponent = if (matching.isEmpty()) null else
            model.indices.filterNot { it in matching }.map { components.getOrNull(it) }.distinct().singleOrNull()
        return HandwritingCheck(HandwritingIssue.Missing, matching, missingComponent = missingComponent)
    }

    private fun partialMatches(actual: List<List<StrokePoint>>, expected: List<List<StrokePoint>>,
        walkBendIndex: Int?): Set<Int>? {
        // Unused model strokes are matched to dummy rows. They add no cost.
        val costs = Array(expected.size) { i ->
            FloatArray(expected.size) { j -> if (i in actual.indices) cost(actual[i], expected[j]) else 0f }
        }
        val pairing = assign(costs)
        if (actual.indices.any { i ->
                val j = pairing[i]
                // The ordinary pairing cost compares only with print. A short, correctly placed
                // handwritten bend can still identify the missing sweep in a partial answer.
                val bend = j == walkBendIndex
                val nearHandwrittenBend = bend && distance(center(actual[i]), center(expected[j])) <= ANCHORED_SHIFT &&
                    matchesHandwrittenWalk(actual[i], expected[j])
                (costs[i][j] > PARTIAL_COST_LIMIT && !nearHandwrittenBend) || !fits(actual[i], expected[j], bend)
            }) return null

        val matched = pairing.take(actual.size).toSet()
        val score = actual.indices.sumOf { costs[it][pairing[it]].toDouble() }
        for (missing in expected.indices.filterNot { it in matched }) {
            // Force a real stroke into this slot. A near-tie means we cannot locate the omission.
            for (i in actual.size until expected.size) costs[i][missing] = UNAVAILABLE_PAIR
            val alternative = assign(costs)
            val alternativeScore = alternative.indices.sumOf { costs[it][alternative[it]].toDouble() }
            for (i in actual.size until expected.size) costs[i][missing] = 0f
            if (alternativeScore <= score + PARTIAL_MARGIN) return null
        }
        return matched
    }

    /** The component pair that moved most against each other, and the component whose size changed most. */
    private fun drift(actual: List<List<StrokePoint>>, expected: List<List<StrokePoint>>, drawnFor: IntArray,
        components: List<Int?>): LayoutDrift? {
        val groups = expected.indices.filter { components.getOrNull(it) != null }.groupBy { components[it]!! }
        if (groups.size < 2) return null
        val written = groups.mapValues { (_, g) -> g.flatMap { actual[drawnFor[it]] } }
        val target = groups.mapValues { (_, g) -> g.flatMap { expected[it] } }
        var worst: LayoutDrift? = null
        var worstShift = -1f
        val keys = groups.keys.sorted()
        for (a in keys) for (b in keys) if (a < b) {
            val (wa, wb) = center(written.getValue(a)) to center(written.getValue(b))
            val (ma, mb) = center(target.getValue(a)) to center(target.getValue(b))
            val dx = (wb.x - wa.x) - (mb.x - ma.x)
            val dy = (wb.y - wa.y) - (mb.y - ma.y)
            if (hypot(dx, dy) > worstShift) { worstShift = hypot(dx, dy); worst = LayoutDrift(b, a, dx, dy, 1f) }
        }
        val scaled = keys.maxByOrNull { abs(ln(size(written.getValue(it)) / max(size(target.getValue(it)), 0.02f))) }
        val scale = scaled?.let { size(written.getValue(it)) / max(size(target.getValue(it)), 0.02f) } ?: 1f
        return when {
            worst == null -> null
            worstShift <= LAYOUT_REMARK && scaled != null && (scale < 0.7f || scale > 1.45f) ->
                LayoutDrift(scaled, null, 0f, 0f, scale)
            else -> worst
        }
    }

    private fun anchoredDrift(actual: List<List<StrokePoint>>, expected: List<List<StrokePoint>>): LayoutDrift {
        val written = actual.flatten()
        val target = expected.flatten()
        val (w, m) = center(written) to center(target)
        return LayoutDrift(0, null, w.x - m.x, w.y - m.y, size(written) / max(size(target), 0.02f))
    }

    /**
     * A missing component written in its place next to the shown part. Strokes traced over the shown part are not
     * extra, and the whole sign written out is accepted too: the task asks for the part, writing more is no mistake.
     */
    fun checkPart(drawing: List<List<StrokePoint>>, whole: List<List<StrokePoint>>, part: List<Int>,
        components: List<Int?> = emptyList(), walkBendIndex: Int? = null): HandwritingCheck {
        if (part.isEmpty() || part.any { it !in whole.indices }) return HandwritingCheck(HandwritingIssue.Missing)
        val model = part.map { whole[it] }
        val strokes = usableStrokes(drawing, whole)
        val shown = whole.indices.filterNot { it in part }
        val templates = whole.map(::samples)
        // Filter even when a traced stroke exactly compensates for an omitted one. In close
        // parallel groups favour a plausible target, and allow repeated tracing of the same ink.
        val own = strokes.filterNot { stroke ->
            val drawn = samples(stroke)
            fun nearest(indices: List<Int>) = indices.minOfOrNull { index ->
                val template = templates[index]
                val delta = distance(center(drawn), center(template))
                val ratio = size(drawn) / max(size(template), TINY)
                if (delta <= TRACED && ratio in .55f..1.6f && fits(drawn, template, index == walkBendIndex))
                    delta else Float.POSITIVE_INFINITY
            } ?: Float.POSITIVE_INFINITY
            nearest(shown) + .012f < nearest(part)
        }
        if (own.isEmpty() && strokes.isNotEmpty()) return HandwritingCheck(HandwritingIssue.Missing, guideOnly = true)
        val localBend = walkBendIndex?.let { part.indexOf(it) }
        val result = check(own, model, anchored = true, walkBendIndex = localBend)
        if (result.passed || strokes.size != whole.size) return result
        // A complete sign may have been scaled as a whole. Check its placement as a unit.
        val full = check(strokes, whole, components = components, walkBendIndex = walkBendIndex)
        if (!full.passed) return result
        val local = check(part.map { strokes[it] }, model, anchored = true, walkBendIndex = localBend)
        return HandwritingCheck(null, model.indices.toSet(), full.distance, local.remarks, technique = local.technique)
    }

    fun closerAlternative(drawing: List<List<StrokePoint>>, attempt: HandwritingCheck, models: List<HanziCharacterData>): String? {
        if (drawing.isEmpty()) return null
        return models.mapNotNull { model ->
            val result = check(drawing, model.medians)
            if (result.passed && result.distance <= 0.14f && result.distance * 1.25f + 0.005f < attempt.distance)
                model.character to result.distance else null
        }.minByOrNull { it.second }?.first
    }

    private fun cost(user: List<StrokePoint>, template: List<StrokePoint>): Float {
        val weight = min(1f, max(size(user), size(template)) / 0.18f)
        // Pair by geometry before diagnosing direction. Otherwise a reversed stroke can
        // steal an adjacent stroke's slot (e.g. the two halves of 羽).
        val actual = shape(user)
        val expected = shape(template)
        val forward = mean(actual, expected) * weight + .25f *
            min(distance(user.first(), template.first()), distance(user.last(), template.last()))
        val reverse = mean(actual, expected.asReversed()) * weight + .25f *
            min(distance(user.first(), template.last()), distance(user.last(), template.first()))
        return min(forward, reverse + .01f) + .6f * distance(center(user), center(template))
    }

    /** Same stroke by form. Compound strokes are also compared by their turns rather than proportions, see [stretchedForm]. */
    private fun fits(user: List<StrokePoint>, template: List<StrokePoint>, walkBend: Boolean = false): Boolean {
        // Axis stretching can make a straight shortcut cheap enough to pass. Test the
        // actual turn first, including a smooth one, for models with a bent second stroke.
        if (walkBend && hasBend(template) && !hasBend(user)) return false
        val weight = min(1f, max(size(user), size(template)) / 0.18f)
        val form = min(mean(shape(user), shape(template)), mean(shape(user), shape(template).asReversed())) * weight
        // A handwritten 辶 can start short and curve smoothly into the bottom stroke.
        // Require a turn before granting extra tolerance so a straight line gets no bonus.
        val limit = if (walkBend && hasCorner(user)) WALK_BEND_LIMIT else SHAPE_LIMIT
        if (form <= limit) return true
        if (walkBend && matchesHandwrittenWalk(user, template)) return true
        return hasCorner(template) && stretchedForm(user, template) * weight <= limit
    }

    /** Perpendicular deviation from the chord, relative to its length and independent of direction. */
    private fun hasBend(stroke: List<StrokePoint>): Boolean {
        val start = stroke.first()
        val dx = stroke.last().x - start.x
        val dy = stroke.last().y - start.y
        val threshold = .10f * (dx * dx + dy * dy)
        return stroke.any { abs(dx * (it.y - start.y) - dy * (it.x - start.x)) > threshold }
    }

    private fun matchesHandwrittenWalk(user: List<StrokePoint>, template: List<StrokePoint>): Boolean {
        val height = user.last().y - user.first().y
        if (abs(height) !in (size(template) * .4f)..(size(template) * 1.8f)) return false
        val path = shape(if (height < 0f) user.asReversed() else user)
        val top = path.take(7).maxOf { it.x }
        val bend = path.subList(7, 14).minOf { it.x }
        return top - path.first().x >= .07f && top - bend >= .07f &&
            path.last().x - bend >= .08f && mean(path, handwrittenWalk) <= .16f
    }

    /**
     * A 横折钩 with a short top and a long vertical is still 横折钩. The user stroke is stretched along the axes
     * (never rotated, so a 点 does not become a 横) and aligned to the model by time warping, so a corner placed
     * earlier or later along the stroke still meets the model's corner. Only for strokes with a turn: on a bench of
     * Make Me a Hanzi signs with pieces of compound strokes 0.5–2× longer this raised acceptance of correct signs
     * from 66–82 % to 92–100 %, while signs sharing a component and the stroke count stayed rejected (98.8 %).
     */
    private fun stretchedForm(user: List<StrokePoint>, template: List<StrokePoint>): Float {
        val c = center(user)
        val model = shape(template)
        val back = model.asReversed()
        return STRETCHES.minOf { s ->
            val stretched = shape(user.map { StrokePoint(c.x + (it.x - c.x) * s, c.y + (it.y - c.y) / s) })
            min(warped(stretched, model), warped(stretched, back)) + 0.03f * abs(ln(s))
        }
    }

    /** Mean point distance along the best monotonic alignment of two equally sampled strokes (banded time warping). */
    private fun warped(a: List<StrokePoint>, b: List<StrokePoint>): Float {
        val n = min(a.size, b.size)
        val cost = Array(n + 1) { FloatArray(n + 1) { Float.MAX_VALUE / 4 } }
        cost[0][0] = 0f
        for (i in 1..n) for (j in max(1, i - WARP_BAND)..min(n, i + WARP_BAND))
            cost[i][j] = distance(a[i - 1], b[j - 1]) + minOf(cost[i - 1][j], cost[i][j - 1], cost[i - 1][j - 1])
        return cost[n][n] / n
    }

    private fun hasCorner(stroke: List<StrokePoint>): Boolean {
        val directions = stroke.zipWithNext { a, b ->
            val length = distance(a, b)
            if (length < 1e-6f) null else StrokePoint((b.x - a.x) / length, (b.y - a.y) / length)
        }.filterNotNull()
        return (0 until directions.size - 3).any { i ->
            directions[i].x * directions[i + 3].x + directions[i].y * directions[i + 3].y < CORNER_COS
        }
    }

    /** Minimum-cost one-to-one pairing (Hungarian method); result[drawn] = template. */
    internal fun assign(cost: Array<FloatArray>): IntArray {
        val n = cost.size
        val u = DoubleArray(n + 1)
        val v = DoubleArray(n + 1)
        val p = IntArray(n + 1)
        val way = IntArray(n + 1)
        for (i in 1..n) {
            p[0] = i
            var j0 = 0
            val minv = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
            val used = BooleanArray(n + 1)
            do {
                used[j0] = true
                val i0 = p[j0]
                var delta = Double.POSITIVE_INFINITY
                var j1 = 0
                for (j in 1..n) if (!used[j]) {
                    val current = cost[i0 - 1][j - 1] - u[i0] - v[j]
                    if (current < minv[j]) { minv[j] = current; way[j] = j0 }
                    if (minv[j] < delta) { delta = minv[j]; j1 = j }
                }
                for (j in 0..n) if (used[j]) { u[p[j]] += delta; v[j] -= delta } else minv[j] -= delta
                j0 = j1
            } while (p[j0] != 0)
            do { val j1 = way[j0]; p[j0] = p[j1]; j0 = j1 } while (j0 != 0)
        }
        return IntArray(n).also { result -> for (j in 1..n) result[p[j] - 1] = j - 1 }
    }

    private fun samples(stroke: List<StrokePoint>) = (0..SAMPLES).map { StrokeGeometry.partial(stroke, it / SAMPLES.toFloat()).last() }

    private fun shape(stroke: List<StrokePoint>): List<StrokePoint> {
        val c = center(stroke)
        val scale = max(size(stroke), 1e-6f)
        return stroke.map { StrokePoint((it.x - c.x) / scale, (it.y - c.y) / scale) }
    }

    private fun center(points: List<StrokePoint>) = StrokePoint(
        (points.minOf { it.x } + points.maxOf { it.x }) / 2, (points.minOf { it.y } + points.maxOf { it.y }) / 2)

    private fun size(points: List<StrokePoint>) = max(points.maxOf { it.x } - points.minOf { it.x }, points.maxOf { it.y } - points.minOf { it.y })

    private fun mean(a: List<StrokePoint>, b: List<StrokePoint>): Float = a.zip(b) { x, y -> distance(x, y) }.average().toFloat()

    private fun distance(a: StrokePoint, b: StrokePoint) = hypot(a.x - b.x, a.y - b.y)

    private fun normalize(strokes: List<List<StrokePoint>>, floor: Float = 0.12f): List<List<StrokePoint>> {
        val points = strokes.flatten()
        val l = points.minOf { it.x }
        val r = points.maxOf { it.x }
        val t = points.minOf { it.y }
        val b = points.maxOf { it.y }
        val scale = maxOf(r - l, b - t, floor)
        return strokes.map { stroke -> stroke.map { StrokePoint((it.x - (l + r) / 2) / scale, (it.y - (t + b) / 2) / scale) } }
    }
}

/** Plain-language advice about a drift, naming the component: «云 ниже, чем в образце». */
internal fun layoutAdvice(drift: LayoutDrift?, names: List<String>): String? {
    drift ?: return null
    val name = names.getOrNull(drift.component)?.takeIf { it.isNotBlank() }
    val other = drift.relativeTo?.let { names.getOrNull(it) }?.takeIf { it.isNotBlank() }
    if (drift.dx == 0f && drift.dy == 0f) return when {
        drift.scale > 1f -> "${name ?: "Компонент"} крупнее, чем в образце"
        else -> "${name ?: "Компонент"} мельче, чем в образце"
    }
    val direction = if (abs(drift.dx) >= abs(drift.dy)) { if (drift.dx > 0) "правее" else "левее" }
        else { if (drift.dy > 0) "ниже" else "выше" }
    val subject = name ?: "Написанное"
    return if (other != null) "$subject $direction относительно $other, чем в образце" else "$subject $direction, чем нужно"
}

internal class FreeInk {
    val strokes = mutableStateListOf<List<StrokePoint>>()
    val active = mutableStateListOf<StrokePoint>()
    fun begin(point: StrokePoint) { active.clear(); active += point }
    fun append(point: StrokePoint) { if (active.lastOrNull() != point) active += point }
    fun finish() { if (active.isNotEmpty()) strokes += active.toList() }
    fun cancel() = active.clear()
    fun clear() { strokes.clear(); cancel() }
}

@Composable
internal fun FreeHanziPad(ink: FreeInk, modifier: Modifier, enabled: Boolean, guide: HanziCharacterData? = null,
    shownStrokes: Set<Int> = emptySet(), guideColors: Map<Int, Color> = emptyMap(), target: List<Int> = emptyList()) {
    val colors = MaterialTheme.colorScheme
    val zones = remember(guide, target) {
        guide?.medians.orEmpty().let { medians ->
            writingZones(target.mapNotNull(medians::getOrNull), medians.filterIndexed { index, _ -> index !in target })
        }
    }
    Canvas(modifier.clip(RoundedCornerShape(18.dp)).background(colors.surfaceVariant)
        .semantics { contentDescription = "Поле для самостоятельного письма" }
        .capturePenStrokes(ink, enabled, { enabled }, { point, _ -> ink.begin(point) },
            { point, _ -> ink.append(point) }, ink::finish, ink::cancel)) {
        if (zones.isNotEmpty()) {
            val edge = size.minDimension / ZONE_GRID
            for (zone in zones) drawRect(colors.primary.copy(alpha = .16f), Offset(zone.left * edge, zone.top * edge),
                Size((zone.right - zone.left) * edge, (zone.bottom - zone.top) * edge))
        }
        drawWritingGrid(colors.outlineVariant)
        shownStrokes.forEach { index -> guide?.strokeShapes?.getOrNull(index)?.let {
            drawNormalizedShape(it, guideColors[index] ?: colors.onSurfaceVariant.copy(alpha = 0.22f))
        } }
        ink.strokes.forEach { drawSmoothStrokePath(it, colors.onSurface, size.minDimension * 0.025f) }
        if (ink.active.isNotEmpty()) drawSmoothStrokePath(ink.active, colors.onSurface, size.minDimension * 0.025f)
    }
}
