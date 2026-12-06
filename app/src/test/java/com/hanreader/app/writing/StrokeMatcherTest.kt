package com.hanreader.app.writing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class StrokeMatcherTest {
    private val horizontal = listOf(
        StrokePoint(0.2f, 0.4f),
        StrokePoint(0.5f, 0.4f),
        StrokePoint(0.8f, 0.4f),
    )
    private val vertical = listOf(
        StrokePoint(0.5f, 0.2f),
        StrokePoint(0.5f, 0.5f),
        StrokePoint(0.5f, 0.8f),
    )

    @Test
    fun acceptsTolerantMatchForExpectedStroke() {
        val user = listOf(
            StrokePoint(0.18f, 0.42f),
            StrokePoint(0.49f, 0.39f),
            StrokePoint(0.82f, 0.41f),
        )
        assertEquals(
            StrokeIssue.Correct,
            StrokeMatcher.evaluate(user, 0, listOf(horizontal)).issue,
        )
    }

    @Test
    fun acceptsShortStraightLineUsingSkritterLineTolerance() {
        val user = listOf(
            StrokePoint(0.4f, 0.4f),
            StrokePoint(0.5f, 0.4f),
            StrokePoint(0.6f, 0.4f),
        )
        assertEquals(
            StrokeIssue.Correct,
            StrokeMatcher.evaluate(user, 0, listOf(horizontal)).issue,
        )
    }

    @Test
    fun rejectsReversedDirection() {
        assertEquals(
            StrokeIssue.WrongDirection,
            StrokeMatcher.evaluate(horizontal.reversed(), 0, listOf(horizontal)).issue,
        )
    }

    @Test
    fun rejectsAngleBeyondSixtyDegrees() {
        val user = lineAtAngle(centerX = 0.5f, centerY = 0.4f, degrees = 70f, length = 0.6f)
        assertEquals(
            StrokeIssue.WrongDirection,
            StrokeMatcher.evaluate(user, 0, listOf(horizontal)).issue,
        )
    }

    @Test
    fun identifiesLaterStrokeAsWrongOrder() {
        val evaluation = StrokeMatcher.evaluate(
            userPoints = vertical,
            expectedStrokeIndex = 0,
            medians = listOf(horizontal, vertical),
        )
        assertEquals(StrokeIssue.WrongOrder, evaluation.issue)
        assertEquals(1, evaluation.matchedStrokeIndex)
    }

    @Test
    fun acceptsAnExplicitlyAllowedAlternativeNextStroke() {
        val leftHorizontal = horizontal.map { it.copy(x = it.x * 0.45f) }
        val rightVertical = vertical.map { it.copy(x = 0.78f) }
        val evaluation = StrokeMatcher.evaluate(
            userPoints = rightVertical,
            expectedStrokeIndex = 0,
            medians = listOf(leftHorizontal, rightVertical),
            allowedStrokeIndices = listOf(0, 1),
            remainingStrokeIndices = listOf(0, 1),
        )
        assertEquals(StrokeIssue.Correct, evaluation.issue)
        assertEquals(1, evaluation.matchedStrokeIndex)
    }

    @Test
    fun infersOnlySpatiallyIndependentOrderAlternatives() {
        val leftHorizontal = horizontal.map { it.copy(x = it.x * 0.45f) }
        val rightVertical = vertical.map { it.copy(x = 0.78f) }
        assertEquals(
            listOf(0, 1),
            StrokeMatcher.possibleNextStrokeIndices(
                remainingStrokeIndices = listOf(0, 1),
                medians = listOf(leftHorizontal, rightVertical),
            ),
        )

        assertEquals(
            listOf(0),
            StrokeMatcher.possibleNextStrokeIndices(
                remainingStrokeIndices = listOf(0, 1),
                medians = listOf(horizontal, vertical),
            ),
        )
    }

    @Test
    fun rejectsStrokeInWrongPartOfSquare() {
        val shifted = horizontal.map { point -> point.copy(y = point.y + 0.42f) }
        assertEquals(
            StrokeIssue.WrongPosition,
            StrokeMatcher.evaluate(shifted, 0, listOf(horizontal)).issue,
        )
    }

    @Test
    fun rejectsMissingCorner() {
        val hook = listOf(
            StrokePoint(0.2f, 0.25f),
            StrokePoint(0.65f, 0.25f),
            StrokePoint(0.65f, 0.72f),
        )
        val straight = listOf(
            StrokePoint(0.25f, 0.25f),
            StrokePoint(0.45f, 0.45f),
            StrokePoint(0.65f, 0.7f),
        )
        assertEquals(
            StrokeIssue.WrongShape,
            StrokeMatcher.evaluate(straight, 0, listOf(hook)).issue,
        )
    }

    @Test
    fun rejectsTinyAccidentalStroke() {
        val tiny = listOf(StrokePoint(0.2f, 0.4f), StrokePoint(0.205f, 0.4f))
        assertEquals(
            StrokeIssue.TooShort,
            StrokeMatcher.evaluate(tiny, 0, listOf(horizontal)).issue,
        )
    }

    @Test
    fun returnsFinitePenaltyForRejectedNormalStroke() {
        val evaluation = StrokeMatcher.evaluate(
            vertical,
            expectedStrokeIndex = 0,
            medians = listOf(horizontal),
        )
        assertTrue(evaluation.score.isFinite())
    }

    private fun lineAtAngle(
        centerX: Float,
        centerY: Float,
        degrees: Float,
        length: Float,
    ): List<StrokePoint> {
        val radians = Math.toRadians(degrees.toDouble())
        val dx = (cos(radians) * length / 2f).toFloat()
        val dy = (sin(radians) * length / 2f).toFloat()
        return listOf(
            StrokePoint(centerX - dx, centerY - dy),
            StrokePoint(centerX, centerY),
            StrokePoint(centerX + dx, centerY + dy),
        )
    }
}
