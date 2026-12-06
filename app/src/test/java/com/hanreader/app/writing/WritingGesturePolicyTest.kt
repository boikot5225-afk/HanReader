package com.hanreader.app.writing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingGesturePolicyTest {
    @Test
    fun oneStationaryPointerRevealsNextStroke() {
        assertEquals(
            WritingPressAction.RevealNextStroke,
            WritingGesturePolicy.classifyPress(
                pointerCount = 1,
                travelledDistancePx = 2f,
                canvasSizePx = 420f,
            ),
        )
    }

    @Test
    fun twoPointersRevealWholeCharacter() {
        assertEquals(
            WritingPressAction.RevealWholeCharacter,
            WritingGesturePolicy.classifyPress(
                pointerCount = 2,
                travelledDistancePx = 0f,
                canvasSizePx = 420f,
            ),
        )
    }

    @Test
    fun movingPointerIsNotARevealGesture() {
        assertEquals(
            WritingPressAction.None,
            WritingGesturePolicy.classifyPress(
                pointerCount = 1,
                travelledDistancePx = 18f,
                canvasSizePx = 420f,
            ),
        )
    }

    @Test
    fun upwardStrokeErasesWhileWriting() {
        assertTrue(
            WritingGesturePolicy.isSwipeUp(
                startX = 230f,
                startY = 360f,
                endX = 180f,
                endY = 180f,
                canvasSizePx = 420f,
                writingEnabled = true,
            ),
        )
    }

    @Test
    fun shortUpwardMovementDoesNotEraseWhileWriting() {
        assertFalse(
            WritingGesturePolicy.isSwipeUp(
                startX = 230f,
                startY = 360f,
                endX = 220f,
                endY = 310f,
                canvasSizePx = 420f,
                writingEnabled = true,
            ),
        )
    }

    @Test
    fun completedCanvasUsesLenientSwipeThreshold() {
        assertTrue(
            WritingGesturePolicy.isSwipeUp(
                startX = 210f,
                startY = 300f,
                endX = 190f,
                endY = 230f,
                canvasSizePx = 420f,
                writingEnabled = false,
            ),
        )
    }
}
