package com.hanreader.app.writing

import com.hanreader.app.WordCard
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class HanziStudyTest {
    private val data = File("src/main/assets/hanzi/components.tsv").useLines { lines ->
        val chise = File("src/main/assets/hanzi/chise-components.tsv").useLines { extra ->
            extra.filterNot { it.startsWith('#') }.map { row -> row.split('\t', limit = 2).let { it[0] to it[1] } }.toMap()
        }
        HanziComponents.read(lines, chise)
    }

    @Test fun graphicStrokeAssignmentsAndPhoneticRolesAreIndependent() {
        val lake = data["湖"]!!
        assertEquals(HanziStructure.LeftRight, lake.structure)
        assertEquals("氵", lake.radical)
        assertEquals(listOf("氵", "胡"), lake.parts.map { it.ids })
        assertEquals(listOf(0, 1, 2), lake.strokesFor(0))
        assertEquals((3..11).toList(), lake.strokesFor(1))
        assertEquals(HanziComponentRoles("氵", "胡"), lake.roles)
        assertEquals(setOf("糊", "蝴", "葫", "湖"), data.phoneticFamily("胡", emptySet()).map { it.sign }.toSet())
        assertEquals("晴", data.phoneticFamily("青", setOf("晴")).first().sign)
        assertEquals(HanziStructure.ThreeAcross, data["街"]?.structure)
        assertNull(data["思"]?.roles)
        assertTrue(data["备"]?.chiseFallback == true || data["临"]?.chiseFallback == true)
        assertTrue(data["临"]!!.strokeComponents.all { it == null })
    }

    @Test fun componentDrillsHaveDrawableAnswersAndUnambiguousTargets() {
        val planner = HanziDrills(data, setOf("清"))
        val recovery = planner.components("情").first { it.type == HanziDrillType.MissingPart && it.answer == listOf("青") }
        assertEquals("忄 + □", recovery.clue)
        assertTrue(planner.components("请").any { it.type == HanziDrillType.Replace && it.clue == "清   氵 → 讠" })
        assertTrue(planner.positions("情").size == 2)
        assertEquals(listOf("末", "未", "朱"), planner.contrast("末").map { it.subject })
    }

    @Test fun duePracticeSeparatesGoalsAndSkills() {
        val now = 1_000_000_000L
        val planner = HanziDrills(data, emptySet())
        val writing = HanziProfile(goal = HanziGoal.Write).record(HanziSkill.Memory, HandwritingIssue.Missing, "青", null, now - 700_000)
        val knowOnly = HanziProfile(goal = HanziGoal.Recognize, recognized = true)
        val tasks = planner.daily(mapOf("请" to writing, "未" to knowOnly), emptyList(), now)
        assertTrue(tasks.any { it.subject == "请" && it.answer == listOf("青") })
        assertTrue(tasks.none { it.subject == "未" })
        val success = writing.record(HanziSkill.Memory, null, null, null, now)
        assertTrue(success.skill(HanziSkill.Memory).due > now)
        assertEquals(0, success.skill(HanziSkill.Structure).attempts)
        assertEquals(1, success.mistakes.size)
    }

    @Test fun dictationUsesContextAndRequiresAllCharactersOfTheSentence() {
        val card = WordCard(language = "zh-CN", word = "会议", reading = "huì yì", translation = "собрание",
            example = "会议开始了。", exampleTranslation = "")
        val tasks = HanziDrills(data, emptySet()).dictation(listOf(card)).associateBy { it.type }
        assertEquals("会议", tasks[HanziDrillType.WordAudio]?.audio)
        assertEquals("＿＿开始了。", tasks[HanziDrillType.ContextAudio]?.clue)
        assertEquals(listOf("会", "议", "开", "始", "了"), tasks[HanziDrillType.SentenceAudio]?.answer)
    }

    @Test fun wholeSignMatcherUsesGlobalPlacementAndKeepsScaleVariation() {
        val model = listOf(
            listOf(StrokePoint(.2f, .32f), StrokePoint(.8f, .32f)),
            listOf(StrokePoint(.46f, .17f), StrokePoint(.46f, .81f)),
        )
        val small = model.map { stroke -> stroke.map { StrokePoint(it.x * .68f + .2f, it.y * .68f + .15f) } }
        assertNull(WholeHanziMatcher.check(small, model).issue)
        assertEquals(HandwritingIssue.Missing, WholeHanziMatcher.check(small.take(1), model).issue)
        val displaced = model[1].map { it.copy(x = it.x + .28f) }
        assertEquals(HandwritingIssue.Layout, WholeHanziMatcher.check(listOf(displaced), listOf(model[1]), anchored = true).issue)
        assertEquals(HandwritingIssue.Order, WholeHanziMatcher.check(model.asReversed(), model).issue)
    }
}
