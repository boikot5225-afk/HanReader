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

    @Test fun anglesOnEitherSideOfTheLeftwardAxisAgree() {
        val almostLeft = lineAtAngle(.5f, .5f, 179f, .5f)
        val otherSideOfLeft = lineAtAngle(.5f, .5f, -179f, .5f)
        assertEquals(StrokeIssue.Correct, StrokeMatcher.evaluate(otherSideOfLeft, 0, listOf(almostLeft)).issue)
    }

    @Test fun acceptsRoundedSecondStrokeOfGuDespiteEntryJitter() {
        val model = listOf(240 to 707, 265 to 699, 347 to 725, 375 to 712, 389 to 695,
            394 to 155, 389 to 115, 371 to 86, 254 to 129).map { (x, y) -> StrokePoint(x / 1024f, (900 - y) / 1024f) }
        val drawn = listOf(StrokePoint(.235f, .195f), StrokePoint(.228f, .186f), StrokePoint(.303f, .180f),
            StrokePoint(.371f, .171f), StrokePoint(.393f, .198f), StrokePoint(.399f, .73f),
            StrokePoint(.389f, .789f), StrokePoint(.349f, .780f), StrokePoint(.269f, .756f))
        assertEquals(StrokeIssue.Correct, StrokeMatcher.evaluate(drawn, 0, listOf(model)).issue)
        assertTrue(StrokeMatcher.evaluate(drawn.reversed(), 0, listOf(model)).issue != StrokeIssue.Correct)
        assertTrue(StrokeMatcher.evaluate(drawn.take(6), 0, listOf(model)).issue != StrokeIssue.Correct)
    }

    @Test fun independentRadicalDoesNotSkipStrokesOfTheCurrentRadical() {
        val leftHorizontal = horizontal.map { it.copy(x = it.x * .45f) }
        val nextLeft = leftHorizontal.map { it.copy(y = .68f) }
        val rightVertical = vertical.map { it.copy(x = .78f) }
        assertTrue(2 !in StrokeMatcher.possibleNextStrokeIndices(listOf(0, 1, 2), listOf(leftHorizontal, nextLeft, rightVertical)))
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
    fun acceptsADrawableTraceForAModelShorterThanATouchGesture() {
        val model = listOf(StrokePoint(.232f, .189f), StrokePoint(.229f, .190f))
        val swipe = listOf(StrokePoint(.244f, .185f), StrokePoint(.217f, .194f))
        assertEquals(
            StrokeIssue.Correct,
            StrokeMatcher.evaluate(swipe, 0, listOf(model), listOf(0), listOf(0), tracing = true).issue,
        )
        assertEquals(
            StrokeIssue.TooShort,
            StrokeMatcher.evaluate(model, 0, listOf(model), listOf(0), listOf(0), tracing = true).issue,
        )
    }

    @Test
    fun tracingForgivesAFingertipBesideAShortStroke() {
        val model = listOf(StrokePoint(0.45f, 0.30f), StrokePoint(0.55f, 0.30f))
        val traced = listOf(StrokePoint(0.44f, 0.33f), StrokePoint(0.50f, 0.335f), StrokePoint(0.56f, 0.33f))
        assertEquals(
            StrokeIssue.Correct,
            StrokeMatcher.evaluate(traced, 0, listOf(model), listOf(0), listOf(0), tracing = true).issue,
        )
        assertTrue(StrokeMatcher.evaluate(traced.reversed(), 0, listOf(model), listOf(0), listOf(0), tracing = true).issue != StrokeIssue.Correct)
    }

    @Test
    fun acceptsANaturallyBowedLineFromMemory() {
        val bowed = (0..12).map { k ->
            val t = k / 12f
            StrokePoint(0.2f + 0.6f * t, 0.4f - 0.64f * t * (1f - t))
        }
        assertEquals(StrokeIssue.Correct, StrokeMatcher.evaluate(bowed, 0, listOf(horizontal)).issue)
    }

    @Test
    fun tracingRejectsAStrokeLeftHalfDone() {
        val half = listOf(StrokePoint(0.2f, 0.4f), StrokePoint(0.32f, 0.4f), StrokePoint(0.45f, 0.4f))
        assertTrue(
            StrokeMatcher.evaluate(half, 0, listOf(horizontal), listOf(0), listOf(0), tracing = true).issue != StrokeIssue.Correct,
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
