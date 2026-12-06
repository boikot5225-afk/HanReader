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
    private const val MAX_SHAPE_DISTANCE = 0.24f
    private const val PATH_STEPS = 32
    private const val DOT_LENGTH = 0.04f
    /** Average distance from the model line, in pad widths: about a fingertip on a phone. */
    private const val TRACE_TOLERANCE = 0.055f
    private const val FREE_TRACE_TOLERANCE = 0.045f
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

        val next = allowed.mapNotNull { index ->
            candidate(userPath, medians[index], index, tracing)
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
            .mapNotNull { index -> candidate(userPath, medians[index], index, tracing) }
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
            ?: candidate(userPath, medians[expectedStrokeIndex], expectedStrokeIndex, tracing)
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
        expected: List<StrokePoint>,
        index: Int,
        tracing: Boolean,
    ): Candidate? {
        val model = clean(expected)
        if (userPath.size < 2 || model.isEmpty()) return null
        val modelLength = pathLength(model)
        val modelPath = if (model.size < 2) listOf(model.first(), model.first())
            else resampleBySpacing(model, max(modelLength, 0.001f) / PATH_STEPS)
        val userBounds = bounds(userPath) ?: return null
        val expectedBounds = bounds(modelPath) ?: return null
        val userLength = pathLength(userPath)
        val expectedLength = max(modelLength, 0.001f)
        val line = corners(model).size <= 2
        val minimumLengthRatio = if (line) LINE_MIN_LENGTH_RATIO else MIN_LENGTH_RATIO
        val maximumLengthRatio = if (line) LINE_MAX_LENGTH_RATIO else MAX_LENGTH_RATIO
        val angleDelta = abs(headingDegrees(userPath, line) - headingDegrees(modelPath, line))
        val angleDifference = min(angleDelta, 360f - angleDelta)
        val centerDistance = distance(userBounds.center, expectedBounds.center)
        val lengthRatio = userLength / expectedLength
        val startDistance = distance(userPath.first(), modelPath.first())
        val endDistance = distance(userPath.last(), modelPath.last())
        // A model dot can be shorter than a touch: its direction is not checked.
        val directionMatches = modelLength < DOT_LENGTH || startDistance + endDistance <
            distance(userPath.first(), modelPath.last()) + distance(userPath.last(), modelPath.first())

        // Tracing: on average the pen stays near the model line and covers all of it.
        // Averages, not the farthest point: one wobble or a slipped end does not spoil a stroke.
        val tolerance = if (tracing) TRACE_TOLERANCE else FREE_TRACE_TOLERANCE
        // A slipped end is forgiven, a stroke left unfinished is not.
        val endSlip = min(tolerance * 2.5f, max(expectedLength * 0.3f, tolerance * 1.3f))
        val near = distancesToPath(userPath, modelPath)
        val covered = distancesToPath(modelPath, userPath)
        val followsModelPath = directionMatches &&
            near.average() <= tolerance && covered.average() <= tolerance &&
            percentile(near, 0.9f) <= tolerance * 2f && percentile(covered, 0.9f) <= tolerance * 2f &&
            startDistance <= endSlip && endDistance <= endSlip &&
            userLength <= max(expectedLength * 2.2f, DOT_LENGTH * 4f)

        // From memory: the same shape anywhere near its place, at a somewhat different size.
        val userShape = normalizedPath(smooth(userPath))
        val modelShape = normalizedPath(modelPath)
        val shapeDistance = if (followsModelPath) 0f else orderedPathDistance(userShape, modelShape)
        val matchesFromMemory = directionMatches && angleDifference <= MAX_ANGLE_DEGREES &&
            centerDistance <= MAX_CENTER_DISTANCE && shapeDistance <= MAX_SHAPE_DISTANCE &&
            lengthRatio in minimumLengthRatio..maximumLengthRatio
        val penalty = if (followsModelPath) (near.average() + covered.average()).toFloat() * 100f
            else 10f + angleDifference + centerDistance * 400f + shapeDistance * 100f

        return Candidate(
            index = index,
            penalty = penalty,
            angleDifference = angleDifference,
            centerDistance = centerDistance,
            lengthRatio = lengthRatio,
            minimumLengthRatio = minimumLengthRatio,
            // With the model on the pad, a stroke elsewhere is the wrong stroke, not a free copy.
            acceptable = followsModelPath || !tracing && matchesFromMemory,
        )
    }

    /** Distance from each point of [points] to the polyline [path]. */
    private fun distancesToPath(points: List<StrokePoint>, path: List<StrokePoint>): FloatArray =
        FloatArray(points.size) { i ->
            val point = points[i]
            if (path.size < 2) distance(point, path.first())
            else (0 until path.lastIndex).minOf { distanceToSegment(point, path[it], path[it + 1]) }
        }

    private fun FloatArray.average(): Float = if (isEmpty()) 0f else sum() / size

    private fun percentile(values: FloatArray, fraction: Float): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sortedArray()
        return sorted[((sorted.size - 1) * fraction).toInt()]
    }

    /** Evens out finger jitter before the shape is compared. */
    private fun smooth(points: List<StrokePoint>): List<StrokePoint> {
        if (points.size < 3) return points
        return points.mapIndexed { i, point ->
            if (i == 0 || i == points.lastIndex) point
            else StrokePoint(
                (points[i - 1].x + point.x * 2f + points[i + 1].x) / 4f,
                (points[i - 1].y + point.y * 2f + points[i + 1].y) / 4f,
            )
        }
    }

    /**
     * Where the stroke heads: the chord of a line, the first quarter of a bent stroke.
     * A quarter rather than the first segment, so a jittery touchdown does not turn it.
     */
    private fun headingDegrees(path: List<StrokePoint>, line: Boolean): Float {
        val first = path.first()
        val target = if (line) path.last() else {
            val quarter = pathLength(path) / 4f
            var walked = 0f
            var found = path.last()
            for (i in 1 until path.size) {
                walked += distance(path[i - 1], path[i])
                if (walked >= quarter) { found = path[i]; break }
            }
            found
        }
        return Math.toDegrees(
            kotlin.math.atan2((target.y - first.y).toDouble(), (target.x - first.x).toDouble()),
        ).toFloat()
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
