package com.hanreader.app.writing

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipFile

/** From a user's screenshot: 共 asks for 廾 (3 strokes), the user wrote 井 and read «не удалось распознать». */
class WritingZonesTest {
    private fun medians(sign: String): List<List<StrokePoint>> =
        ZipFile("src/main/assets/hanzi/hanzi-strokes.zip").use { zip ->
            val json = zip.getInputStream(zip.getEntry("characters/%04X.json".format(sign[0].code))).bufferedReader().readText()
            val strokes: JSONArray = JSONObject(json).getJSONArray("medians")
            (0 until strokes.length()).map { i ->
                val stroke = strokes.getJSONArray(i)
                (0 until stroke.length()).map { j ->
                    val point = stroke.getJSONArray(j)
                    StrokePoint(point.getDouble(0).toFloat() / 1024f, (900f - point.getDouble(1).toFloat()) / 1024f)
                }
            }
        }

    private fun zones(sign: String, part: List<Int>) = medians(sign).let { model ->
        writingZones(part.map(model::get), model.filterIndexed { i, _ -> i !in part })
    }

    @Test
    fun anOrdinaryPartIsOneSolidRectangle() {
        assertEquals(listOf(WritingZone(1, 0, 4, 3)), zones("共", listOf(0, 1, 2)))
        assertEquals(1, zones("妈", listOf(0, 1, 2)).size)
    }

    @Test
    fun anEnclosingPartKeepsItsEdgesOnly() {
        val model = medians("通")
        val walk = (model.size - 3 until model.size).toList()
        val zones = zones("通", walk)
        assertTrue(zones.size > 3)
        assertTrue(zones.all { it.right - it.left == 1 && it.bottom - it.top == 1 })
        assertFalse(WritingZone(2, 2, 3, 3) in zones)
        // The part inside is an ordinary rectangle again.
        assertEquals(1, zones("通", model.indices - walk.toSet()).size)
    }

    @Test
    fun nothingToWriteHasNoZone() {
        assertEquals(emptyList<WritingZone>(), writingZones(emptyList(), medians("共")))
    }

    @Test
    fun anExtraStrokeIsCountedInsteadOfBlamingTheHandwriting() {
        val model = medians("共")
        val part = listOf(0, 1, 2)
        fun line(vararg xy: Int) = xy.toList().chunked(2).map { (x, y) -> StrokePoint((x - 45) / 990f, (y - 635) / 990f) }
        // Points of the screenshot, the pad is 990 px wide.
        val upper = line(330, 957, 420, 940, 500, 922, 590, 910, 693, 906)
        val lower = line(343, 1105, 430, 1080, 520, 1052, 600, 1040, 697, 1018)
        val left = line(392, 820, 412, 920, 430, 1000, 432, 1100, 425, 1170, 408, 1215)
        val right = line(567, 780, 580, 870, 588, 980, 588, 1075, 601, 1130)
        assertTrue(WholeHanziMatcher.checkPart(listOf(upper, left, right), model, part).passed)
        val result = WholeHanziMatcher.checkPart(listOf(upper, lower, left, right), model, part)
        assertEquals(HandwritingIssue.Extra, result.issue)
        assertTrue(result.unclassified)
        assertEquals("Лишняя черта: нужно 3, у тебя 4.", result.extra?.text)
        assertEquals("Лишние черты: нужно 3, у тебя 5.", StrokeCount(5, 3).text)
        assertNull(WholeHanziMatcher.checkPart(listOf(upper, left), model, part).extra)
    }

    @Test
    fun strokeCountsAgreeWithTheNumber() {
        assertEquals(listOf("1 черта", "3 черты", "5 черт", "11 черт", "21 черта", "22 черты"),
            listOf(1, 3, 5, 11, 21, 22).map(::strokesText))
    }
}
