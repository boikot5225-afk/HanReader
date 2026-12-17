package com.hanreader.app.writing

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class WholeHanziGeometryTest {
    private val dir = File("src/main/assets/hanzi")
    private val rows = File(dir, "components.tsv").readLines().filterNot { it.startsWith('#') }
    private val graph = HanziComponents.read(rows.asSequence())

    private fun ZipFile.model(sign: String): List<List<StrokePoint>> {
        val entry = getEntry("characters/${sign.codePointAt(0).toString(16).uppercase()}.json")
        val strokes = getInputStream(entry).bufferedReader().use { JSONObject(it.readText()).getJSONArray("medians") }
        return List(strokes.length()) { i ->
            val points = strokes.getJSONArray(i)
            List(points.length()) { j ->
                val p = points.getJSONArray(j)
                StrokePoint(p.getDouble(0).toFloat() / 1024f, (900f - p.getDouble(1).toFloat()) / 1024f)
            }
        }
    }

    @Test fun veryShortMediansCountOnlyNearTheirTargetAndStillRequireMovement() {
        ZipFile(File(dir, "hanzi-strokes.zip")).use { archive ->
            for ((sign, index) in listOf("瀝" to 5, "黧" to 0)) {
                val model = archive.model(sign)
                val parts = graph[sign]!!.strokeComponents
                fun judge(stroke: List<StrokePoint>) = WholeHanziMatcher.check(
                    model.toMutableList().also { it[index] = stroke }, model, components = parts)
                val tiny = model[index]
                assertTrue(sign, judge(tiny).passed)
                assertEquals(HandwritingIssue.Missing, judge(listOf(tiny.first())).issue)
                assertEquals(HandwritingIssue.Missing, judge(listOf(tiny.first(), tiny.first())).issue)
                assertEquals(HandwritingIssue.Missing, judge(tiny.map { it.copy(x = it.x + .2f) }).issue)
                val target = parts.indices.filter { parts[it] == parts[index] }
                assertTrue(sign, WholeHanziMatcher.checkPart(target.map { model[it] }, model, target, parts).passed)
            }
            val plain = archive.model("一")
            val stray = listOf(StrokePoint(.5f, .5f), StrokePoint(.506f, .5f))
            assertFalse(WholeHanziMatcher.check(listOf(stray), plain).passed)
            assertTrue(WholeHanziMatcher.check(plain + listOf(stray), plain).passed)
        }
    }

    @Test fun threeStrokeWalkRequiresABendInTheComponentAndWholeSign() {
        var checked = 0
        ZipFile(File(dir, "hanzi-strokes.zip")).use { archive ->
            for (row in rows) {
                val entry = graph[row.substringBefore('\t')] ?: continue
                val bend = entry.walkBendIndex ?: continue
                val part = entry.parts.indexOfFirst { it.ids == "辶" }
                if (part < 0) continue
                val indices = entry.strokesFor(part)
                val model = archive.model(entry.sign)
                fun judge(stroke: List<StrokePoint>) = WholeHanziMatcher.checkPart(
                    indices.map { if (it == bend) stroke else model[it] }, model, indices, entry.strokeComponents, bend)
                val expected = model[bend]
                assertTrue(entry.sign, judge(expected).passed)
                val straight = listOf(expected.first(), expected.last())
                assertFalse(entry.sign, judge(straight).passed)
                val wrong = model.toMutableList().also { it[bend] = straight }
                assertFalse(entry.sign, WholeHanziMatcher.check(wrong, model,
                    components = entry.strokeComponents, walkBendIndex = bend).passed)
                assertFalse(entry.sign, judge(expected.reversed()).judged(strict = true).passed)
                checked++
            }
        }
        assertTrue(checked >= 130)
    }

    @Test fun smallDriftOfTheCompleteWalkIsAdviceButASeparateStrokeStillHasItsOwnSlot() {
        val model = ZipFile(File(dir, "hanzi-strokes.zip")).use { it.model("过") }
        val entry = graph["过"]!!
        val part = entry.strokesFor(0)
        fun judge(indices: List<Int>, offset: Float) = WholeHanziMatcher.checkPart(
            indices.map { i -> model[i].map { it.copy(y = it.y - offset) } },
            model, indices, entry.strokeComponents, entry.walkBendIndex)
        val result = judge(part, .14f)
        assertTrue(result.passed)
        assertTrue(HandwritingIssue.Layout in result.remarks)
        assertTrue(result.drift!!.dy < 0f)
        assertFalse(judge(part, .22f).passed)
        assertFalse(judge(listOf(part.last()), .14f).passed)
    }

    @Test fun roundedWalkKeepsItsShapeAcrossPlacementChangesAndFlagsReverseAsTechnique() {
        val model = ZipFile(File(dir, "hanzi-strokes.zip")).use { it.model("过") }
        val entry = graph["过"]!!
        val part = entry.strokesFor(0)
        fun line(vararg xy: Int) = xy.toList().chunked(2).map { (x, y) -> StrokePoint(x / 1000f, y / 1000f) }
        val walk = listOf(
            line(274, 270, 307, 305, 340, 348),
            line(218, 499, 275, 455, 301, 444, 251, 549, 224, 606, 218, 649,
                233, 688, 269, 732, 312, 758, 355, 771),
            line(176, 839, 211, 791, 277, 765, 344, 760, 438, 784, 531, 851,
                589, 878, 697, 878, 823, 858),
        )
        fun judge(drawing: List<List<StrokePoint>>) =
            WholeHanziMatcher.checkPart(drawing, model, part, entry.strokeComponents, entry.walkBendIndex)
        for (dx in -2..2) for (dy in -2..2) for (scale in listOf(.9f, 1f, 1.1f)) {
            val shifted = walk.map { stroke -> stroke.map { p ->
                StrokePoint((p.x - .5f) * scale + .5f + dx * .02f, (p.y - .55f) * scale + .55f + dy * .02f)
            } }
            assertTrue("shift ($dx,$dy) scale $scale", judge(shifted).judged(true).passed)
        }
        val reverse = judge(listOf(walk[0], walk[1].reversed(), walk[2]))
        assertTrue(reverse.passed)
        assertEquals(HandwritingIssue.Order, reverse.judged(true).issue)
        val missing = judge(listOf(model[part.first()], walk[1]))
        assertEquals(HandwritingIssue.Missing, missing.issue)
        assertEquals(setOf(0, 1), missing.matching)
    }
}
