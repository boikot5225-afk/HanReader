package com.hanreader.app.writing

import com.hanreader.app.CardExample
import com.hanreader.app.WordCard
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ComponentTransferTest {
    private val data = File("src/main/assets/hanzi/components.tsv").useLines { HanziComponents.read(it) }
    private val planner = HanziDrills(data, setOf("通", "近", "这", "进"))
    private val known = HanziProfile(goal = HanziGoal.Write).record(HanziSkill.Memory, null, null, null, 100)
    private val profiles = mapOf("通" to known, "近" to known, "这" to known, "进" to HanziProfile())
    private val trouble = HanziPartProgress().record(false, "通", 1).record(false, "近", 2)

    @Test fun atomicPartsHaveStrokesButNoArtificialChildren() {
        for (part in listOf("扌", "忄", "氵", "辶")) {
            assertEquals(3, data[part]!!.strokeComponents.size)
            assertTrue(data[part]!!.reliableComponents().isEmpty())
            assertNull(planner.construct(part))
            assertTrue(planner.components(part).isEmpty())
            assertTrue(planner.nestedStudy("拆", part) { false }.isEmpty())
        }
        assertEquals("拆", planner.targetedPart("拆", "扌")?.subject)
        assertTrue(planner.nestedStudy("墨", "黑") { false }.any { it.subject == "黑" })
    }

    @Test fun transferChecksTwoSitesAndOnlyOneOtherKnownSign() {
        val cycle = planner.transferCycle("辶", trouble, profiles)
        assertEquals(listOf("辶"), cycle.first().answer)
        assertEquals(listOf("近", "通", "这"), cycle.drop(1).map { it.subject })
        assertTrue(cycle.drop(1).all { data[it.subject]!!.parts[it.part!!].ids == "辶" })
        val other = listOf("请", "青", "雨", "手").map { HanziDrill(HanziDrillType.Memory, it) }
        val queue = planner.spaceTransfer(other + cycle[1], cycle)
        assertEquals(listOf("近", "近", "请", "青", "通", "雨", "手", "这"), queue.map { it.subject })
        assertTrue(planner.transferCycle("辶", trouble.written("通"), profiles).isEmpty())
        assertTrue(planner.transferCycle("辶", trouble, profiles + ("这" to known.copy(goal = HanziGoal.Recognize)))
            .none { it.subject == "这" || it.subject == "进" })
    }

    @Test fun repairedSitesReturnForAnOvernightCheck() {
        val repaired = trouble.record(true, "通", 10).record(true, "近", 20)
        assertEquals(86400020L, repaired.progress.due)
        val queue = planner.daily(profiles, emptyList(), repaired.progress.due, mapOf("辶" to repaired))
        assertTrue(queue.first().inPlace)
        assertTrue(queue.first().subject in trouble.misses)
        val checked = repaired.record(true, queue.first().subject, repaired.progress.due)
        assertTrue(checked.transferSites.isEmpty())
        assertEquals(RecallCount(1, 1), checked.delayed[1])
    }

    @Test fun hardSignsDoNotBlockADueSharedComponent() {
        val hard = profiles.mapValues { it.value.copy(hard = true) }
        val tasks = planner.daily(hard, emptyList(), 100000000, mapOf("辶" to trouble))
        assertEquals(HanziDrillType.PartAlone, tasks.first().type)
        assertEquals(listOf("辶"), tasks.first().answer)
        assertTrue(tasks.any { it.inPlace && it.subject == "通" })
        assertTrue(tasks.any { it.inPlace && it.subject == "近" })
    }

    @Test fun assistedRecallCannotClearAMissOrInflateRetention() {
        val day = 86400000L
        val first = trouble.record(true, "通", 10)
        val assisted = first.record(true, "近", 10 + day, assisted = true)
        assertEquals(listOf("近"), assisted.misses)
        assertEquals(first.accuracy, assisted.accuracy)
        assertEquals(RecallCount(1, 0), assisted.delayed[1])
        val resolved = assisted.record(true, "近", 11 + day)
        assertTrue(resolved.misses.isEmpty())
        assertEquals(assisted.delayed, resolved.delayed)
        val week = resolved.record(true, "通", 11 + day * 8)
        assertEquals(RecallCount(1, 1), week.delayed[7])
        assertEquals(RecallCount(1, 0), week.record(false, "这", 11 + day * 38).delayed[30])
    }

    @Test fun earlyContextUsesShortSentenceAndLaterAllowsTheSource() {
        val long = "我们上完课以后常去学校附近的图书馆一起看书。"
        val card = WordCard(1, "zh-CN", "常", "cháng", "часто", long, "", writingSuccessfulReviews = 1)
        assertNull(planner.sentenceUse("常", card, HanziSentenceExamples(), known))
        val examples = HanziSentenceExamples(listOf(CardExample(1, 1, long, ""), CardExample(2, 1, "他经常来这里。", "")))
        val task = planner.sentenceUse("常", card, examples, known)!!
        assertEquals("他经□来这里。", task.sentence!!.masked)
        assertEquals(card, task.vocabulary)
        val later = known.record(HanziSkill.Memory, null, null, null, 100000000)
        assertEquals(long, planner.sentenceUse("常", card, HanziSentenceExamples(), later)?.sentence?.sentence)
        assertEquals(WordLevel.Reading, planner.writingSession(listOf(card), mapOf("常" to known), listOf(card), 100)
            .first { it.card != null }.wordLevel)
    }

    @Test fun onlyTheConfusedPairIsShown() {
        val pair = planner.compare("辩", "辨")!!.contrast!!
        assertEquals(listOf("辩", "辨"), pair.signs)
        assertFalse(pair.difference!!.contains("瓣"))
        assertEquals(setOf(7, 8), pair.marks["辩"])
        val uncertain = HanziMistake(HandwritingIssue.Confusion, HanziSkill.Memory, null, null, 1)
        assertTrue(planner.corrections("辩", uncertain, emptyList(), setOf("辩")).none { it.contrast != null })
    }
}
