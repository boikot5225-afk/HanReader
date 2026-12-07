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

    @Test fun writingStartsFromDueSavedWordsAndIncludesCurrentCharacterGoals() {
        val now = 1_000_000_000L
        val cards = listOf(card(1, "请问"), card(2, "清楚"), card(3, "心情"), card(4, "第3课"))
        val profile = HanziProfile(goal = HanziGoal.Write)
        val readOnly = HanziProfile(goal = HanziGoal.Recognize).record(HanziSkill.Memory, HandwritingIssue.Recall, null, null, 2L)
        val learnedInCard = HanziProfile().record(HanziSkill.Memory, null, null, null, 3L)
        val profiles = mapOf("雨" to profile, "问" to readOnly, "情" to learnedInCard)
        val planner = HanziDrills(data, cards.flatMap { it.word.studySigns() }.toSet())
        val queue = planner.writingSession(cards.take(2) + cards.last(), profiles, cards, now)
        assertEquals(cards.first(), queue.first().card)
        assertEquals(listOf(1L, 2L, 4L), queue.mapNotNull { it.card?.id })
        assertEquals(listOf("请", "问"), queue.first().answer)
        assertTrue(queue.any { it.card == null && it.subject == "雨" })
        assertTrue(queue.any { it.card == null && it.subject == "情" })
        assertTrue(queue.none { it.card == null && it.subject == "问" })
        assertTrue(queue.first { it.card?.id == 4L }.answer.isEmpty())
        assertEquals(setOf("请", "问", "清", "楚", "心", "情", "第", "课", "雨"), savedSignOrder(cards, profiles).toSet())
    }

    @Test fun aWordMistakeBringsTheSpecificComponentThenTheOriginalCardWithoutASecondRating() {
        val planner = HanziDrills(data, setOf("请", "问", "清"))
        val cards = listOf(card(1, "请问"), card(2, "走路"), card(3, "你好"))
        val due = planner.writingSession(cards, emptyMap(), cards, 5L)
        val mistake = HanziMistake(HandwritingIssue.Confusion, HanziSkill.Memory, null, "清", 6L)
        val correction = planner.corrections("请", mistake, cards, setOf("请")).single()
        assertEquals(HanziDrillType.Replace, correction.type)
        assertEquals("清   氵 → 讠", correction.clue)
        assertNull(correction.card)
        val next = planner.afterWord(due.first(), due.drop(1) + correction, remembered = false, corrections = listOf(correction))
        assertTrue(next.indexOf(correction) < next.indexOfFirst { it.recheck })
        assertEquals(due.first().card, next.last().card)
        assertTrue(next.last().recheck)
        assertEquals(1, next.count { it == correction })
        assertTrue(planner.afterWord(next.last(), emptyList(), remembered = false, corrections = listOf(correction)).isEmpty())
    }

    @Test fun theSameCharacterInSeveralCardsDoesNotAdvanceSeveralIntervalsInOneSession() {
        val first = HanziProfile().record(HanziSkill.Memory, null, null, null, 1000)
        val soon = first.record(HanziSkill.Memory, null, null, null, 1100)
        assertEquals(1, soon.skill(HanziSkill.Memory).successes)
        assertEquals(2, soon.skill(HanziSkill.Memory).attempts)
        assertEquals(first.skill(HanziSkill.Memory).due, soon.skill(HanziSkill.Memory).due)
        assertEquals(0, soon.skill(HanziSkill.Dictation).attempts)
    }

    private fun card(id: Long, word: String) = WordCard(id = id, language = "zh-CN", word = word,
        reading = "", translation = "перевод", example = "请问。", exampleTranslation = "")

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
