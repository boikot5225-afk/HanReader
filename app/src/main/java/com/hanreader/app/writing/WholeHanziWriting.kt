package com.hanreader.app.writing

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

internal enum class HandwritingIssue(val label: String) {
    Missing("Не хватает черт"), Extra("Есть лишние черты"), Shape("Проверь форму черт"),
    Layout("Проверь расположение и пропорции"), Order("Сверь порядок и направление черт"),
    Confusion("Получился похожий знак"), Recall("Знак не вспомнился"),
}

internal data class HandwritingCheck(
    val issue: HandwritingIssue?,
    val matching: Set<Int> = emptySet(),
    val distance: Float = Float.POSITIVE_INFINITY,
)

/** Compare completed drawings after one normalization of the whole sign, preserving its proportions. */
internal object WholeHanziMatcher {
    private const val MATCH_DISTANCE = 0.145f

    fun check(
        drawing: List<List<StrokePoint>>,
        model: List<List<StrokePoint>>,
        anchored: Boolean = false,
        components: List<Int?> = emptyList(),
    ): HandwritingCheck {
        if (drawing.isEmpty() || model.isEmpty()) return HandwritingCheck(HandwritingIssue.Recall)
        val user = if (anchored) drawing else normalize(drawing)
        val target = if (anchored) model else normalize(model)
        fun samples(strokes: List<List<StrokePoint>>) = strokes.map { stroke ->
            (0..12).map { StrokeGeometry.partial(stroke, it / 12f).last() }
        }
        val actual = samples(user)
        val expected = samples(target)
        val pairs = actual.flatMapIndexed { i, stroke -> expected.mapIndexed { j, template ->
            val forward = distance(stroke, template)
            val reverse = distance(stroke, template.asReversed())
            Pairing(i, j, minOf(forward, reverse), reverse + 0.035f < forward)
        } }.sortedBy { it.distance }
        val used = mutableSetOf<Int>()
        val paired = mutableMapOf<Int, Pairing>()
        for (pair in pairs) {
            if (pair.template !in paired && used.add(pair.drawn)) paired[pair.template] = pair
        }
        val matching = paired.values.filter { it.distance <= MATCH_DISTANCE }.map { it.template }.toSet()
        val mean = paired.values.map { it.distance }.average().toFloat()
        val issue = when {
            drawing.size < model.size -> HandwritingIssue.Missing
            drawing.size > model.size -> HandwritingIssue.Extra
            matching.size < target.size -> {
                val locallySimilar = paired.values.count {
                    distance(normalize(listOf(actual[it.drawn])).single(),
                        normalize(listOf(expected[it.template])).single().let { points ->
                            if (it.reversed) points.asReversed() else points
                        }) <= MATCH_DISTANCE
                }
                if (locallySimilar >= target.size * 3 / 4 && locallySimilar > 0) HandwritingIssue.Layout else HandwritingIssue.Shape
            }
            !sameLayout(actual, expected, paired, components) -> HandwritingIssue.Layout
            paired.values.any { it.reversed } || paired.values.any { pair ->
                // Independent neighbours can be written in either order.
                val prior = paired[pair.template - 1]
                prior != null && prior.drawn > pair.drawn && pair.template !in StrokeMatcher.possibleNextStrokeIndices(
                    listOf(prior.template, pair.template), model)
            } -> HandwritingIssue.Order
            else -> null
        }
        return HandwritingCheck(issue, matching, mean)
    }

    private data class Pairing(val drawn: Int, val template: Int, val distance: Float, val reversed: Boolean)

    private fun sameLayout(actual: List<List<StrokePoint>>, expected: List<List<StrokePoint>>,
        paired: Map<Int, Pairing>, components: List<Int?>): Boolean {
        val groups = components.indices.filter { components[it] != null && it in paired }.groupBy { components[it] }
        fun center(points: List<StrokePoint>) = StrokePoint(
            (points.minOf { it.x } + points.maxOf { it.x }) / 2,
            (points.minOf { it.y } + points.maxOf { it.y }) / 2,
        )
        val centers = groups.values.map { group ->
            center(group.flatMap { actual[paired.getValue(it).drawn] }) to center(group.flatMap { expected[it] })
        }
        for (i in centers.indices) for (j in 0 until i) {
            val (written, model) = centers[i]
            val (otherWritten, otherModel) = centers[j]
            val dx = (written.x - otherWritten.x) - (model.x - otherModel.x)
            val dy = (written.y - otherWritten.y) - (model.y - otherModel.y)
            if (hypot(dx, dy) > 0.19f) return false
        }
        return true
    }

    fun closerAlternative(drawing: List<List<StrokePoint>>, attempt: HandwritingCheck, models: List<HanziCharacterData>): String? {
        if (drawing.isEmpty()) return null
        return models.mapNotNull { model ->
            val result = check(drawing, model.medians)
            if (result.issue == null && result.distance <= 0.075f && result.distance * 1.5f + 0.01f < attempt.distance)
                model.character to result.distance else null
        }.minByOrNull { it.second }?.first
    }

    private fun distance(a: List<StrokePoint>, b: List<StrokePoint>): Float =
        a.zip(b) { x, y -> hypot(x.x - y.x, x.y - y.y) }.average().toFloat()

    private fun normalize(strokes: List<List<StrokePoint>>): List<List<StrokePoint>> {
        val points = strokes.flatten()
        val l = points.minOf { it.x }
        val r = points.maxOf { it.x }
        val t = points.minOf { it.y }
        val b = points.maxOf { it.y }
        val scale = maxOf(r - l, b - t, 0.12f)
        return strokes.map { stroke -> stroke.map { StrokePoint((it.x - (l + r) / 2) / scale, (it.y - (t + b) / 2) / scale) } }
    }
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
    shownStrokes: Set<Int> = emptySet(), guideColors: Map<Int, Color> = emptyMap()) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.clip(RoundedCornerShape(18.dp)).background(colors.surfaceVariant)
        .semantics { contentDescription = "Поле для самостоятельного письма" }
        .capturePenStrokes(ink, enabled, { enabled }, { point, _ -> ink.begin(point) },
            { point, _ -> ink.append(point) }, ink::finish, ink::cancel)) {
        drawWritingGrid(colors.outlineVariant)
        shownStrokes.forEach { index -> guide?.strokeShapes?.getOrNull(index)?.let {
            drawNormalizedShape(it, guideColors[index] ?: colors.onSurfaceVariant.copy(alpha = 0.22f))
        } }
        ink.strokes.forEach { drawSmoothStrokePath(it, colors.onSurface, size.minDimension * 0.025f) }
        if (ink.active.isNotEmpty()) drawSmoothStrokePath(ink.active, colors.onSurface, size.minDimension * 0.025f)
    }
}
