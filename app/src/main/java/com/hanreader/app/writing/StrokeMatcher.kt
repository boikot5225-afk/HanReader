package com.hanreader.app.writing

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A point normalized to the writing square, where both axes range from 0 to 1. */
data class StrokePoint(
    val x: Float,
    val y: Float,
)

enum class StrokeIssue {
    Correct,
    TooShort,
    WrongOrder,
    WrongDirection,
    WrongPosition,
    WrongShape,
    DataUnavailable,
}

data class StrokeEvaluation(
    val issue: StrokeIssue,
    val score: Float = Float.POSITIVE_INFINITY,
    val expectedStrokeIndex: Int = 0,
    val matchedStrokeIndex: Int? = null,
) {
    val isCorrect: Boolean
        get() = issue == StrokeIssue.Correct
}

/**
 * Stroke recognition tuned to the same interaction rules as Skritter's writing canvas.
 *
 * The user's squig is simplified into corners, then compared by initial angle,
 * center position, corner count and relative length. A correct squig is not kept:
 * the UI replaces it with the canonical filled stroke and eases that stroke into place.
 */
object StrokeMatcher {
    private const val MAX_ANGLE_DEGREES = 60f
    private const val MAX_CENTER_DISTANCE = 0.30f
    private const val MIN_LENGTH_RATIO = 0.50f
    private const val MAX_LENGTH_RATIO = 2.00f
    private const val LINE_MIN_LENGTH_RATIO = MIN_LENGTH_RATIO / 2f
    private const val LINE_MAX_LENGTH_RATIO = MAX_LENGTH_RATIO * 2f
    private const val MIN_INPUT_LENGTH = 0.012f
    private const val ORDER_LOOKAHEAD = 6
    private const val INDEPENDENT_BOUNDS_MARGIN = 0.025f

    /** Original compatibility entry point used by existing callers and tests. */
    fun evaluate(
        userPoints: List<StrokePoint>,
        expectedStrokeIndex: Int,
        medians: List<List<StrokePoint>>,
    ): StrokeEvaluation = evaluate(
        userPoints = userPoints,
        expectedStrokeIndex = expectedStrokeIndex,
        medians = medians,
        allowedStrokeIndices = listOf(expectedStrokeIndex),
        remainingStrokeIndices = medians.indices.filter { it >= expectedStrokeIndex },
    )

    /** Evaluate against every currently valid next stroke, including safe order variants. */
    fun evaluate(
        userPoints: List<StrokePoint>,
        expectedStrokeIndex: Int,
        medians: List<List<StrokePoint>>,
        allowedStrokeIndices: List<Int>,
        remainingStrokeIndices: List<Int>,
    ): StrokeEvaluation {
        if (medians.isEmpty() || expectedStrokeIndex !in medians.indices) {
            return StrokeEvaluation(
                issue = StrokeIssue.DataUnavailable,
                expectedStrokeIndex = expectedStrokeIndex,
            )
        }

        val user = clean(userPoints)
        if (user.size < 2 || pathLength(user) < MIN_INPUT_LENGTH) {
            return StrokeEvaluation(
                issue = StrokeIssue.TooShort,
                expectedStrokeIndex = expectedStrokeIndex,
            )
        }

        val allowed = allowedStrokeIndices
            .distinct()
            .filter { it in medians.indices }
            .ifEmpty { listOf(expectedStrokeIndex) }

        val accepted = allowed
            .mapNotNull { index -> candidate(user, medians[index], index) }
            .filter { it.acceptable }
            .minByOrNull { it.penalty }

        if (accepted != null) {
            return StrokeEvaluation(
                issue = StrokeIssue.Correct,
                score = accepted.penalty,
                expectedStrokeIndex = expectedStrokeIndex,
                matchedStrokeIndex = accepted.index,
            )
        }

        val later = remainingStrokeIndices
            .distinct()
            .filter { it in medians.indices && it !in allowed }
            .take(ORDER_LOOKAHEAD)
            .mapNotNull { index -> candidate(user, medians[index], index) }
            .filter { it.acceptable }
            .minByOrNull { it.penalty }

        if (later != null) {
            return StrokeEvaluation(
                issue = StrokeIssue.WrongOrder,
                score = later.penalty,
                expectedStrokeIndex = expectedStrokeIndex,
                matchedStrokeIndex = later.index,
            )
        }

        val expected = candidate(user, medians[expectedStrokeIndex], expectedStrokeIndex)
            ?: return StrokeEvaluation(
                issue = StrokeIssue.DataUnavailable,
                expectedStrokeIndex = expectedStrokeIndex,
            )

        val issue = when {
            expected.lengthRatio < expected.minimumLengthRatio -> StrokeIssue.TooShort
            expected.angleDifference > MAX_ANGLE_DEGREES -> StrokeIssue.WrongDirection
            expected.centerDistance > MAX_CENTER_DISTANCE -> StrokeIssue.WrongPosition
            else -> StrokeIssue.WrongShape
        }

        return StrokeEvaluation(
            issue = issue,
            score = expected.penalty,
            expectedStrokeIndex = expectedStrokeIndex,
        )
    }

    /**
     * Skritter gets alternate next strokes from character variation data. The open
     * Hanzi source has one canonical order, so only clearly non-overlapping strokes
     * are inferred as safe alternatives.
     */
    fun possibleNextStrokeIndices(
        remainingStrokeIndices: List<Int>,
        medians: List<List<StrokePoint>>,
    ): List<Int> {
        val remaining = remainingStrokeIndices
            .distinct()
            .filter { it in medians.indices }
        if (remaining.isEmpty()) return emptyList()

        val result = mutableListOf(remaining.first())
        val limit = min(remaining.size, ORDER_LOOKAHEAD)
        for (position in 1 until limit) {
            val candidateIndex = remaining[position]
            val candidateBounds = bounds(medians[candidateIndex]) ?: continue
            val skippedAreIndependent = remaining
                .take(position)
                .all { skippedIndex ->
                    val skippedBounds = bounds(medians[skippedIndex]) ?: return@all false
                    !candidateBounds.intersects(
                        other = skippedBounds,
                        margin = INDEPENDENT_BOUNDS_MARGIN,
                    )
                }
            if (skippedAreIndependent) result += candidateIndex
        }
        return result
    }

    private data class Candidate(
        val index: Int,
        val penalty: Float,
        val angleDifference: Float,
        val centerDistance: Float,
        val cornerDifference: Int,
        val lengthRatio: Float,
        val minimumLengthRatio: Float,
        val maximumLengthRatio: Float,
        val resultCornerCount: Int,
        val expectedCornerCount: Int,
    ) {
        val acceptable: Boolean
            get() = angleDifference <= MAX_ANGLE_DEGREES &&
                centerDistance <= MAX_CENTER_DISTANCE &&
                resultCornerCount >= expectedCornerCount &&
                lengthRatio in minimumLengthRatio..maximumLengthRatio
    }

    private fun candidate(
        user: List<StrokePoint>,
        expected: List<StrokePoint>,
        index: Int,
    ): Candidate? {
        val userCorners = shortStraw(user)
        val expectedCorners = shortStraw(clean(expected))
        if (userCorners.size < 2 || expectedCorners.size < 2) return null

        val userBounds = bounds(user) ?: return null
        val expectedBounds = bounds(expected) ?: return null
        val userLength = pathLength(userCorners)
        val expectedLength = max(pathLength(expectedCorners), 0.001f)
        val line = expectedCorners.size == 2
        val minimumLengthRatio = if (line) LINE_MIN_LENGTH_RATIO else MIN_LENGTH_RATIO
        val maximumLengthRatio = if (line) LINE_MAX_LENGTH_RATIO else MAX_LENGTH_RATIO
        val angleDifference = abs(
            initialAngleDegrees(userCorners) - initialAngleDegrees(expectedCorners),
        )
        val centerDistance = distance(userBounds.center, expectedBounds.center)
        val cornerDifference = abs(userCorners.size - expectedCorners.size)
        val lengthRatio = userLength / expectedLength
        val penalty = angleDifference + centerDistance * 400f + cornerDifference * 100f

        return Candidate(
            index = index,
            penalty = penalty,
            angleDifference = angleDifference,
            centerDistance = centerDistance,
            cornerDifference = cornerDifference,
            lengthRatio = lengthRatio,
            minimumLengthRatio = minimumLengthRatio,
            maximumLengthRatio = maximumLengthRatio,
            resultCornerCount = userCorners.size,
            expectedCornerCount = expectedCorners.size,
        )
    }

    private data class StrokeBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val center: StrokePoint
            get() = StrokePoint(
                x = (left + right) / 2f,
                y = (top + bottom) / 2f,
            )

        fun intersects(other: StrokeBounds, margin: Float): Boolean =
            left - margin <= other.right + margin &&
                right + margin >= other.left - margin &&
                top - margin <= other.bottom + margin &&
                bottom + margin >= other.top - margin
    }

    private fun bounds(points: List<StrokePoint>): StrokeBounds? {
        if (points.isEmpty()) return null
        return StrokeBounds(
            left = points.minOf { it.x },
            top = points.minOf { it.y },
            right = points.maxOf { it.x },
            bottom = points.maxOf { it.y },
        )
    }

    private fun initialAngleDegrees(points: List<StrokePoint>): Float {
        val first = points.first()
        val second = points.getOrElse(1) { points.last() }
        return Math.toDegrees(
            kotlin.math.atan2(
                (second.y - first.y).toDouble(),
                (second.x - first.x).toDouble(),
            ),
        ).toFloat()
    }

    /** ShortStraw corner finder, matching the simplification used by Skritter. */
    private fun shortStraw(rawPoints: List<StrokePoint>): List<StrokePoint> {
        val points = clean(rawPoints)
        if (points.size <= 2) return points
        val spacing = max(boundingDiagonal(points) / 40f, 0.001f)
        val resampled = resampleBySpacing(points, spacing)
        if (resampled.size <= 2) return resampled

        val window = 3
        val straws = FloatArray(resampled.size) { Float.POSITIVE_INFINITY }
        for (index in window until resampled.size - window) {
            straws[index] = distance(resampled[index - window], resampled[index + window])
        }
        val usable = straws
            .filterIndexed { index, value ->
                index >= window && index < resampled.size - window && value.isFinite()
            }
            .sorted()
        if (usable.isEmpty()) return listOf(resampled.first(), resampled.last())

        val median = if (usable.size % 2 == 0) {
            val middle = usable.size / 2
            (usable[middle - 1] + usable[middle]) / 2f
        } else {
            usable[usable.size / 2]
        }
        val threshold = median * 0.95f
        val corners = mutableListOf(0)
        var index = window
        while (index < resampled.size - window) {
            if (straws[index] < threshold) {
                var localMinimum = Float.POSITIVE_INFINITY
                var localMinimumIndex = index
                while (index < straws.size && straws[index] < threshold) {
                    if (straws[index] < localMinimum) {
                        localMinimum = straws[index]
                        localMinimumIndex = index
                    }
                    index += 1
                }
                corners += localMinimumIndex
            }
            index += 1
        }
        corners += resampled.lastIndex
        postProcessCorners(resampled, corners, straws)
        return corners.distinct().map(resampled::get)
    }

    private fun postProcessCorners(
        points: List<StrokePoint>,
        corners: MutableList<Int>,
        straws: FloatArray,
    ) {
        var changed = true
        while (changed) {
            changed = false
            var index = 1
            while (index < corners.size) {
                val first = corners[index - 1]
                val second = corners[index]
                if (!isLine(points, first, second)) {
                    val quarter = (second - first) / 4
                    var minimum = Float.POSITIVE_INFINITY
                    var minimumIndex = first
                    for (candidate in first + quarter until second - quarter) {
                        if (candidate in straws.indices && straws[candidate] < minimum) {
                            minimum = straws[candidate]
                            minimumIndex = candidate
                        }
                    }
                    if (
                        minimumIndex > first &&
                        minimumIndex < second &&
                        minimumIndex !in corners
                    ) {
                        corners.add(index, minimumIndex)
                        changed = true
                        index += 1
                    }
                }
                index += 1
            }
        }

        var index = 1
        while (index < corners.lastIndex) {
            if (isLine(points, corners[index - 1], corners[index + 1])) {
                corners.removeAt(index)
            } else {
                index += 1
            }
        }
    }

    private fun isLine(points: List<StrokePoint>, first: Int, second: Int): Boolean {
        val direct = distance(points[first], points[second])
        var path = 0f
        for (index in first until second) {
            path += distance(points[index], points[index + 1])
        }
        return path <= 0.0001f || direct / path > 0.80f
    }

    private fun resampleBySpacing(
        points: List<StrokePoint>,
        spacing: Float,
    ): List<StrokePoint> {
        if (points.size < 2) return points
        val result = mutableListOf(points.first())
        var previous = points.first()
        var carried = 0f

        for (sourceIndex in 1 until points.size) {
            val segmentEnd = points[sourceIndex]
            var segmentStart = previous
            var segmentLength = distance(segmentStart, segmentEnd)
            if (segmentLength <= 0.00001f) {
                previous = segmentEnd
                continue
            }

            while (carried + segmentLength >= spacing) {
                val ratio = (spacing - carried) / segmentLength
                val point = StrokePoint(
                    x = segmentStart.x + (segmentEnd.x - segmentStart.x) * ratio,
                    y = segmentStart.y + (segmentEnd.y - segmentStart.y) * ratio,
                )
                result += point
                segmentStart = point
                segmentLength = distance(segmentStart, segmentEnd)
                carried = 0f
                if (segmentLength <= 0.00001f) break
            }
            carried += segmentLength
            previous = segmentEnd
        }

        if (result.last() != points.last()) result += points.last()
        return result
    }

    private fun clean(points: List<StrokePoint>): List<StrokePoint> {
        if (points.isEmpty()) return emptyList()
        val result = ArrayList<StrokePoint>(points.size)
        points.forEach { point ->
            val clamped = StrokePoint(
                x = point.x.coerceIn(-0.15f, 1.15f),
                y = point.y.coerceIn(-0.15f, 1.15f),
            )
            if (result.isEmpty() || distance(result.last(), clamped) >= 0.002f) {
                result += clamped
            }
        }
        return result
    }

    private fun pathLength(points: List<StrokePoint>): Float = points
        .zipWithNext(::distance)
        .sum()

    private fun boundingDiagonal(points: List<StrokePoint>): Float {
        val bounds = bounds(points) ?: return 0f
        return hypot(bounds.right - bounds.left, bounds.bottom - bounds.top)
    }

    private fun distance(first: StrokePoint, second: StrokePoint): Float =
        hypot(first.x - second.x, first.y - second.y)
}
