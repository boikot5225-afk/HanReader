package com.hanreader.app.reader

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class EncounterPolicyTest {
    private val dwell = WORD_ENCOUNTER_DWELL_MS
    private fun span(start: Int, end: Int) = WikiVisibleSpan(0, start, end)

    @Test fun rapidTurnsAndGapsDoNotAccumulateTime() {
        val window = EncounterWindow()
        assertNull(window.nextDelay(0))
        repeat(4) { i ->
            val start = dwell * i
            window.update(listOf(span(0, 15)), start)
            assertEquals(dwell, window.nextDelay(start))
            assertTrue(window.ready(start + dwell - 1).isEmpty())
            window.update(emptyList(), start + dwell - 1)
            assertTrue(window.ready(start + dwell).isEmpty())
            assertNull(window.nextDelay(start + dwell))
        }
    }

    @Test fun slowScrollKeepsOnlyContinuouslyVisibleCharacters() {
        val window = EncounterWindow()
        window.update(listOf(span(0, 20)), 0)
        window.update(listOf(span(5, 25)), dwell / 2)
        assertEquals(listOf(span(5, 20)), window.ready(dwell))
        assertEquals(dwell / 2, window.nextDelay(dwell))
        window.update(listOf(span(7, 10), span(14, 25)), dwell)
        assertEquals(listOf(span(7, 10), span(14, 25)), window.ready(dwell * 2))
        window.update(listOf(span(7, 25)), dwell * 2)
        assertEquals(listOf(span(7, 10), span(14, 25)), window.ready(dwell * 2))
        assertEquals(listOf(span(7, 25)), window.ready(dwell * 3))
        assertNull(window.nextDelay(dwell * 3))
    }

    @Test fun prefetchAndClippedLinesAreNotRead() {
        assertFalse(sufficientlyVisible(299f, 599f, 0f, 300f))
        assertFalse(sufficientlyVisible(-150f, 150f, 0f, 300f))
        assertFalse(sufficientlyVisible(-10f, 10f, 0f, 200f))
        assertTrue(sufficientlyVisible(-4f, 16f, 0f, 200f))
        assertTrue(sufficientlyVisible(16f, 280f, 0f, 300f))
        assertFalse(sufficientlyVisible(10f, 10f, 0f, 100f))
    }

    @Test fun windowMatchesPerCharacterReferenceAcrossChangingPages() {
        val random = Random(38)
        val window = EncounterWindow()
        val since = mutableMapOf<Pair<Int, Int>, Long>()
        var now = 0L
        repeat(500) {
            now += random.nextLong(0, dwell)
            val visible = List(random.nextInt(12)) {
                val start = random.nextInt(32)
                WikiVisibleSpan(random.nextInt(3), start, start + random.nextInt(18))
            }
            fun expand(spans: List<WikiVisibleSpan>) = spans.flatMap { s ->
                (s.start until s.end).map { i -> s.block to i }
            }.toSet()
            val current = expand(visible)
            since.keys.retainAll(current)
            current.forEach { key -> since.putIfAbsent(key, now) }
            window.update(visible, now)
            assertEquals(since.filterValues { now - it >= dwell }.keys, expand(window.ready(now)))
            assertEquals(since.values.map { it + dwell - now }.filter { it > 0 }.minOrNull(), window.nextDelay(now))
        }
    }
}
