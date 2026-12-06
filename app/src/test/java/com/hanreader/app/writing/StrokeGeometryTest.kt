package com.hanreader.app.writing

import org.junit.Assert.assertEquals
import org.junit.Test

class StrokeGeometryTest {
    private val corner = listOf(StrokePoint(0f, 0f), StrokePoint(1f, 0f), StrokePoint(1f, 1f))

    @Test
    fun partialStopsInsideTheSegmentByLength() {
        val half = StrokeGeometry.partial(corner, 0.25f)
        assertEquals(2, half.size)
        assertEquals(0.5f, half.last().x, 1e-4f)
        assertEquals(0f, half.last().y, 1e-4f)

        val threeQuarters = StrokeGeometry.partial(corner, 0.75f)
        assertEquals(3, threeQuarters.size)
        assertEquals(1f, threeQuarters.last().x, 1e-4f)
        assertEquals(0.5f, threeQuarters.last().y, 1e-4f)
    }

    @Test
    fun partialClampsToTheEnds() {
        assertEquals(listOf(corner.first()), StrokeGeometry.partial(corner, 0f))
        assertEquals(corner, StrokeGeometry.partial(corner, 1f))
    }
}
