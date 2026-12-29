package com.hanreader.app.writing

import org.junit.Assert.*
import org.junit.Test

class HanziRepairTest {
    private val graph = HanziComponents.read(sequenceOf(
        "妈\t⿰女马\t女\t0,0,0,1,1,1\t女|马",
        "过\t⿺辶寸\t辶\t1,1,1,0,0,0\t",
    ))
    private val all = (0..5).toList()
    private val right = listOf(3, 4, 5)

    @Test fun aMissingComponentAndAPartialStrokeUseOnlyTheAffectedArea() {
        val miss = HandwritingCheck(HandwritingIssue.Missing, setOf(0, 1, 2))
        val whole = miss.repair("妈", graph["妈"], all) as HanziRepair.Draw
        assertEquals(right, whole.strokes)
        assertTrue("马" in whole.instruction)
        val local = HandwritingCheck(HandwritingIssue.Shape, setOf(0, 2))
            .repair("过", graph["过"], right) as HanziRepair.Draw
        assertEquals(listOf(4), local.strokes)
        assertTrue("辶" in local.instruction)
        assertTrue(local.guide)
    }

    @Test fun proportionsRespectTheCurrentSlotAndTheDirectionOfTheCorrection() {
        val shifted = HandwritingCheck(HandwritingIssue.Layout, drift = LayoutDrift(1, 0, .4f, -.04f, 1f))
        val draw = shifted.repair("妈", graph["妈"], all) as HanziRepair.Draw
        assertEquals(right, draw.strokes)
        assertTrue("влево" in draw.instruction)
        val small = HandwritingCheck(null, remarks = listOf(HandwritingIssue.Layout),
            drift = LayoutDrift(0, null, 0f, 0f, .6f))
        val local = small.repair("妈", graph["妈"], right) as HanziRepair.Draw
        assertEquals(right, local.strokes)
        assertTrue("Увеличь" in local.instruction)
    }

    @Test fun directionAndOrderLocateDifferentStrokesWithoutChangingTheGrade() {
        val left = listOf(StrokePoint(.15f, .1f), StrokePoint(.15f, .9f))
        val across = listOf(StrokePoint(.4f, .5f), StrokePoint(.9f, .5f))
        val down = listOf(StrokePoint(.65f, .2f), StrokePoint(.65f, .8f))
        val slot = listOf(1, 2)
        val model = listOf(left, across, down)
        val reversed = WholeHanziMatcher.checkPart(listOf(across, down.reversed()), model, slot)
        assertTrue(reversed.passed)
        assertEquals(TechniqueFocus(1), reversed.technique)
        val one = reversed.repair("什", null, slot) as HanziRepair.Draw
        assertEquals(listOf(2), one.strokes)
        assertTrue("№3" in one.instruction)
        assertEquals(one, reversed.judged(true).repair("什", null, slot))
        val swapped = WholeHanziMatcher.checkPart(listOf(down, across), model, slot)
        assertEquals(TechniqueFocus(0, 1), swapped.technique)
        assertEquals(slot, (swapped.repair("什", null, slot) as HanziRepair.Draw).strokes)
        val independent = WholeHanziMatcher.check(listOf(across, left), listOf(left, across))
        assertTrue(independent.judged(true).passed)
        assertNull(independent.repair("什", null, slot))
    }

    @Test fun unclassifiedInkNeverClaimsAParticularStrokeWasWrong() {
        for (issue in listOf(HandwritingIssue.Shape, HandwritingIssue.Extra)) {
            val result = HandwritingCheck(issue)
            val draw = result.repair("妈", graph["妈"], right) as HanziRepair.Draw
            assertEquals(right, draw.strokes)
            assertTrue(draw.guide)
            assertTrue("Оценка пропущена" in draw.instruction)
            assertTrue("уверенно" in draw.feedback(result))
        }
        val counted = HandwritingCheck(HandwritingIssue.Extra, extra = StrokeCount(4, 3))
        val draw = counted.repair("妈", graph["妈"], right) as HanziRepair.Draw
        assertTrue("нужно 3, у тебя 4" in draw.feedback(counted))
        assertNull(HandwritingCheck(null).repair("妈", graph["妈"], all))
        assertNull(HandwritingCheck(HandwritingIssue.Missing, guideOnly = true).repair("妈", graph["妈"], all))
    }

    @Test fun theConfusionSelectsTheTwoActualSignsAndNeverInventsAThird() {
        val result = HandwritingCheck(HandwritingIssue.Confusion)
        for ((a, b) in listOf("晴" to "情", "情" to "晴", "末" to "未", "土" to "士", "清" to "请")) {
            val choice = result.repair(a, null, all, b) as HanziRepair.Choose
            assertEquals(a, choice.target.sign)
            assertEquals(b, choice.alternative.sign)
            assertFalse(a in choice.target.gap || b in choice.target.gap)
            assertEquals(1, choice.target.gap.count { it == '□' })
        }
        val noExample = result.repair("刀", null, listOf(0, 1), "力", setOf(1, 2)) as HanziRepair.Draw
        assertEquals(listOf(1), noExample.strokes)
    }
}
