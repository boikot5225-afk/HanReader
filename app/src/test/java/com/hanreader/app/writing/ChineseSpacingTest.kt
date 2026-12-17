package com.hanreader.app.writing

import com.hanreader.app.WordCard
import org.junit.Assert.*
import org.junit.Test

class ChineseSpacingTest {
    private val session = HanziSession()
    private val task = HanziDrill(HanziDrillType.Memory, "过")
    private val others = "问清雨林左上树北东".map { HanziDrill(HanziDrillType.Memory, it.toString()) }
    private val mistake = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory, "辶", null, 100L)
    private val part = HanziDrill(HanziDrillType.MissingPart, "过", part = 0)

    @Test fun oneSpacedCheckEvenWhenTheCorrectionUsesTheSameComponent() {
        assertEquals(Recovery.Target, session.chineseMiss("过", mistake, task, false))
        val first = session.planChineseRetry(others, task, true, true, listOf(part, task), setOf("过"))
        assertEquals(part, first.first())
        val rest = session.planChineseRetry(first.drop(1), part, false, true, listOf(task), emptySet())
        assertEquals(others.take(3), rest.take(3))
        assertEquals(task.copy(retry = HanziRetry.End, recoveryTargets = setOf("过")), rest[3])
        assertEquals(others, rest.filterNot { it.recheck })
        assertEquals(others, session.planChineseRetry(others, rest[3], false, true, emptyList(), emptySet()))
        assertEquals(others, session.planChineseRetry(others, task, true, false, listOf(part), setOf("过")))
    }

    @Test fun practiceEditIsNotAnIndependentMissAndASecondFailedCheckEndsTheCycle() {
        val answer = listOf("经", "过")
        val card = WordCard(1, "zh-CN", "经过", "jīng guò", "проходить", "", "")
        val word = HanziDrill(HanziDrillType.SavedWord, "经", answer, card = card)
        session.chineseMiss("过", mistake, word, false)
        assertEquals(Recovery.Feedback, session.chineseMiss("过", mistake, word, true))
        assertFalse(session.deferred("过"))
        val queue = session.planChineseRetry(others, word, true, false, emptyList(), setOf("过"))
        val check = queue.single { it.recheck }
        assertEquals(5, queue.indexOf(check))
        assertEquals(card, check.card)
        assertEquals(setOf("过"), check.recoveryTargets)
        assertEquals(Recovery.Defer, session.chineseMiss("过", mistake, check, false))
        val nested = HanziDrill(HanziDrillType.Study, "辶", parentSign = "过")
        assertEquals(others, session.planChineseRetry(others + listOf(nested, part, task, word),
            check, true, false, listOf(part), setOf("过")))
        assertEquals(1, session.count(SessionRecall.Deferred))
        assertTrue(session.available(HanziDrill(HanziDrillType.Memory, "经")))
        assertTrue(HanziSession().available(word))
    }

    @Test fun shortSessionAndConcurrentReviewsDoNotGenerateMoreWork() {
        val short = others.take(2)
        assertEquals(short, session.planChineseRetry(short, part, true, false, listOf(part), setOf("过")))
        val busy = others.mapIndexed { index, item -> if (index < 2) item.copy(retry = HanziRetry.End) else item }
        assertEquals(busy, session.planChineseRetry(busy, task, true, false, emptyList(), setOf("过")))
    }

    @Test fun correctingAPartAtTheEndDoesNotForceImmediateRecallOfTheWholeSign() {
        val queue = session.planChineseRetry(emptyList(), task, true, false, listOf(part), setOf("过"))
        assertEquals(listOf(part), queue)
        assertTrue(session.planChineseRetry(queue.drop(1), part, false, false, listOf(task), emptySet()).isEmpty())
        val nextSession = HanziSession()
        assertEquals(listOf(task), nextSession.planChineseRetry(emptyList(), part, false, false, listOf(task), emptySet()))
    }

    @Test fun aWordWaitingForItsPrerequisiteCannotReplaceOneOfTheThreeInterveningTasks() {
        val word = HanziDrill(HanziDrillType.SavedWord, "经", listOf("经", "过"), prerequisites = setOf("过"))
        val queue = session.planChineseRetry(listOf(word) + others.take(3), task, true, false, emptyList(), setOf("过"))
        assertEquals(others.take(3), queue.take(3))
        assertTrue(queue[3].recheck)
        assertEquals(word, queue.last())
    }

    @Test fun dictationAndHelpUseTheSameLimitButKeepTheirOwnPrompts() {
        val spoken = HanziDrill(HanziDrillType.WordAudio, "过", audio = "过")
        val queue = session.planChineseRetry(others, spoken, true, false, emptyList(), setOf("过"))
        assertEquals(spoken.copy(retry = HanziRetry.End, recoveryTargets = setOf("过")), queue[5])
        val retry = task.copy(modelWasShown = true)
        assertEquals(others, session.planChineseRetry(others, retry, true, true, emptyList(), emptySet()))
        assertEquals(0, session.count(SessionRecall.Independent))
    }

    @Test fun recoveryMovesOnlyTheFailedSignWithoutChangingTheFirstGrade() {
        val memory = HanziSkill.Memory
        val known = HanziProfile(skills = mapOf(memory to HanziSkillProgress(4, 5, 100)))
        val missed = known.record(memory, HandwritingIssue.Recall, null, null, 100L)
        val fixed = missed.afterRecovery(memory, 300L, HanziPracticeMode.Adaptive, target = true, recovered = true)
        assertEquals(missed.skill(memory).copy(due = 300L + 86_400_000L), fixed.skill(memory))
        assertEquals(missed.recent, fixed.recent)
        assertEquals(missed.lapses, fixed.lapses)
        assertFalse(fixed.practice.independent)
        val again = missed.afterRecovery(memory, 300L, HanziPracticeMode.Adaptive, target = true, recovered = false)
        assertEquals(missed.skills, again.skills)
        assertEquals(missed.mistakes, again.mistakes)
        assertEquals(known.skills, known.afterRecovery(memory, 300L, null, target = false, recovered = true).skills)
    }

    @Test fun nextDayStartsWithRecallBeforeShowingAnAnswerEvenAfterRestoringTheProfile() {
        val graph = java.io.File("src/main/assets/hanzi/components.tsv").useLines { HanziComponents.read(it) }
        val drills = HanziDrills(graph, setOf("过"))
        val skill = HanziSkill.Memory
        val mode = HanziPracticeMode.Adaptive
        val profile = HanziProfile(goal = HanziGoal.Write)
            .record(skill, HandwritingIssue.Recall, null, null, 100L)
            .afterRecovery(skill, 300L, mode, target = true, recovered = true)
        val restored = profile.copy(practice = HanziPracticeHistory.decode(profile.practice.encode()))
        val due = restored.skill(skill).due
        val profiles = mapOf("过" to restored)
        assertTrue(drills.daily(profiles, emptyList(), due - 1).none { "过" in it.answer })
        val first = drills.daily(profiles, emptyList(), due).first()
        assertEquals(HanziDrillType.Memory, first.type)
        assertEquals("过", first.subject)
        assertFalse(first.modelWasShown)
        assertFalse(restored.practice.hint(due, mode).recallBeforeModel)
        val clean = restored.practice.check(due, mode, true, 1000L, false, false)
        assertTrue(clean.independent)
        assertFalse(clean.recallBeforeModel)
        assertTrue(clean.afterWriting.isEmpty())
        val word = WordCard(1, "zh-CN", "过", "guò", "проходить", "", "")
        val current = drills.writingSession(listOf(word), profiles, listOf(word), due)
        assertEquals(HanziDrillType.SavedWord, current.first().type)
    }
}
