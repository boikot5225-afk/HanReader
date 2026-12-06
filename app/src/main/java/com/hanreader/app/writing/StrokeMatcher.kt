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
 * Match the ordered path of the pen. Near the model, allow small changes to the
 * curve. For writing from memory, also compare shape after translation and scaling.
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
    private const val MAX_SHAPE_DISTANCE = 0.22f
    private const val PATH_STEPS = 24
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
        tracing: Boolean = false,
    ): StrokeEvaluation {
        if (medians.isEmpty() || expectedStrokeIndex !in medians.indices) {
            return StrokeEvaluation(
                issue = StrokeIssue.DataUnavailable,
                expectedStrokeIndex = expectedStrokeIndex,
            )
        }

        val user = clean(userPoints)
        val inputLength = pathLength(user)
        if (inputLength < MIN_INPUT_LENGTH) {
            return StrokeEvaluation(
                issue = StrokeIssue.TooShort,
                expectedStrokeIndex = expectedStrokeIndex,
            )
        }

        val allowed = allowedStrokeIndices
            .distinct()
            .filter { it in medians.indices }
            .ifEmpty { listOf(expectedStrokeIndex) }
        val userPath = resampleBySpacing(user, inputLength / PATH_STEPS)
        val userCorners = corners(user)

        val next = allowed.mapNotNull { index ->
            candidate(userPath, userCorners, medians[index], index, tracing)
        }
        val accepted = next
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
            .mapNotNull { index -> candidate(userPath, userCorners, medians[index], index, tracing) }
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

        val expected = next.firstOrNull { it.index == expectedStrokeIndex }
            ?: candidate(userPath, userCorners, medians[expectedStrokeIndex], expectedStrokeIndex, tracing)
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
        // An adjacent independent stroke may commute; keep a distant radical in its own order.
        val limit = min(remaining.size, 2)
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
        val lengthRatio: Float,
        val minimumLengthRatio: Float,
        val acceptable: Boolean,
    )

    private fun candidate(
        userPath: List<StrokePoint>,
        userCorners: List<StrokePoint>,
        expected: List<StrokePoint>,
        index: Int,
        tracing: Boolean,
    ): Candidate? {
        val model = clean(expected)
        val expectedCorners = corners(model)
        if (userCorners.size < 2 || expectedCorners.size < 2) return null

        val userBounds = bounds(userPath) ?: return null
        val expectedBounds = bounds(model) ?: return null
        val userLength = pathLength(userCorners)
        val expectedLength = max(pathLength(expectedCorners), 0.001f)
        val line = expectedCorners.size == 2
        val minimumLengthRatio = if (line) LINE_MIN_LENGTH_RATIO else MIN_LENGTH_RATIO
        val maximumLengthRatio = if (line) LINE_MAX_LENGTH_RATIO else MAX_LENGTH_RATIO
        val userDirection = if (line) listOf(userPath.first(), userPath.last()) else userCorners
        val angleDelta = abs(initialAngleDegrees(userDirection) - initialAngleDegrees(expectedCorners))
        val angleDifference = min(angleDelta, 360f - angleDelta)
        val centerDistance = distance(userBounds.center, expectedBounds.center)
        val lengthRatio = userLength / expectedLength
        val diagonal = boundingDiagonal(model)
        val directionMatches = distance(userPath.first(), model.first()) + distance(userPath.last(), model.last()) <
            distance(userPath.first(), model.last()) + distance(userPath.last(), model.first())
        val modelPath = resampleBySpacing(model, pathLength(model) / PATH_STEPS)
        val pathDistance = orderedPathDistance(userPath, modelPath)
        val traceTolerance = if (tracing) (diagonal * 0.26f).coerceIn(0.026f, 0.085f)
            else (diagonal * 0.12f).coerceIn(0.016f, 0.052f)
        // Some model dots are shorter than the minimum detectable touch gesture.
        val longestTrace = max(expectedLength * 1.7f, MIN_INPUT_LENGTH * 3f)
        val followsModelPath = directionMatches && lengthRatio >= 0.57f &&
            userLength <= longestTrace && pathDistance <= traceTolerance

        val shapeDistance = if (tracing || followsModelPath) 0f
            else orderedPathDistance(normalizedPath(userPath), normalizedPath(modelPath))
        val straightness = if (line) distance(userPath.first(), userPath.last()) / userLength else 1f
        val matchesFromMemory = !tracing && angleDifference <= MAX_ANGLE_DEGREES &&
            centerDistance <= MAX_CENTER_DISTANCE && straightness >= 0.90f &&
            shapeDistance <= MAX_SHAPE_DISTANCE && lengthRatio in minimumLengthRatio..maximumLengthRatio
        val penalty = if (followsModelPath) pathDistance * 100f
            else 10f + angleDifference + centerDistance * 400f + shapeDistance * 100f

        return Candidate(
            index = index,
            penalty = penalty,
            angleDifference = angleDifference,
            centerDistance = centerDistance,
            lengthRatio = lengthRatio,
            minimumLengthRatio = minimumLengthRatio,
            acceptable = followsModelPath || matchesFromMemory,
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

    /** Ignore small jitters and end caps while keeping deliberate turns and hooks. */
    private fun corners(points: List<StrokePoint>): List<StrokePoint> {
        if (points.size <= 2) return points
        val tolerance = max(boundingDiagonal(points) * 0.052f, 0.006f)
        return buildList {
            add(points.first())
            val segments = ArrayDeque<Pair<Int, Int>>()
            segments.addLast(0 to points.lastIndex)
            while (segments.isNotEmpty()) {
                val (first, last) = segments.removeLast()
                var distance = tolerance
                var corner = first
                for (i in first + 1 until last) {
                    val deviation = distanceToSegment(points[i], points[first], points[last])
                    if (deviation > distance) {
                        distance = deviation
                        corner = i
                    }
                }
                if (corner == first) add(points[last])
                else {
                    segments.addLast(corner to last)
                    segments.addLast(first to corner)
                }
            }
        }
    }

    private fun distanceToSegment(point: StrokePoint, start: StrokePoint, end: StrokePoint): Float {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared <= 0.000001f) return distance(point, start)
        val position = (((point.x - start.x) * dx + (point.y - start.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        return hypot(point.x - start.x - position * dx, point.y - start.y - position * dy)
    }

    private fun normalizedPath(points: List<StrokePoint>): List<StrokePoint> {
        val center = bounds(points)!!.center
        val scale = boundingDiagonal(points).coerceAtLeast(0.001f)
        return points.map { point ->
            StrokePoint((point.x - center.x) / scale, (point.y - center.y) / scale)
        }
    }

    /** Discrete Fréchet distance. Every part of both paths must match in drawing order. */
    private fun orderedPathDistance(user: List<StrokePoint>, model: List<StrokePoint>): Float {
        var previous = FloatArray(model.size + 1) { Float.POSITIVE_INFINITY }
        var current = previous.copyOf()
        previous[0] = 0f
        for (point in user) {
            current[0] = Float.POSITIVE_INFINITY
            for (column in model.indices) {
                val bestPrefix = minOf(previous[column], previous[column + 1], current[column])
                current[column + 1] = max(bestPrefix, distance(point, model[column]))
            }
            val row = previous
            previous = current
            current = row
        }
        return previous.last()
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
