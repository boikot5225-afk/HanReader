package com.hanreader.app.writing

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal enum class WritingPressAction {
    None,
    RevealNextStroke,
    RevealWholeCharacter,
}

/** Pure gesture rules matching the writing canvas behavior used by Skritter. */
internal object WritingGesturePolicy {
    const val PRESS_DELAY_MS = 300L

    fun stationaryThreshold(canvasSizePx: Float): Float = max(canvasSizePx / 70f, 4f)

    fun classifyPress(
        pointerCount: Int,
        travelledDistancePx: Float,
        canvasSizePx: Float,
    ): WritingPressAction = when {
        pointerCount > 1 -> WritingPressAction.RevealWholeCharacter
        pointerCount == 1 && travelledDistancePx < stationaryThreshold(canvasSizePx) ->
            WritingPressAction.RevealNextStroke
        else -> WritingPressAction.None
    }

    fun isSwipeUp(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        canvasSizePx: Float,
        writingEnabled: Boolean,
    ): Boolean {
        val dx = endX - startX
        val dy = endY - startY
        val distance = hypot(dx, dy)
        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return if (writingEnabled) {
            val minimum = min(canvasSizePx / 3.5f, 110f)
            distance > minimum && angle < -70f && angle > -150f
        } else {
            distance > 60f && angle < -30f && angle > -150f
        }
    }
}
