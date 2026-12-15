package com.hanreader.app.writing

import com.hanreader.app.WordCard
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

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
        assertTrue(data.phoneticFamily("胡", emptySet()).map { it.sign }.containsAll(listOf("糊", "蝴", "葫", "湖")))
        assertEquals(HanziComponentRoles("讠", "青"), data["请"]?.roles)
        assertEquals("晴", data.phoneticFamily("青", setOf("晴")).first().sign)
        assertEquals(HanziStructure.ThreeAcross, data["街"]?.structure)
        assertNull(data["思"]?.roles)
        assertTrue(data["备"]?.chiseFallback == true || data["临"]?.chiseFallback == true)
        assertTrue(data["临"]!!.strokeComponents.all { it == null })
    }

    @Test fun componentDrillsHaveDrawableAnswersAndUnambiguousTargets() {
        val planner = HanziDrills(data, setOf("清"))
        val recovery = planner.components("情").first { it.type == HanziDrillType.MissingPart && it.part == 1 }
        assertEquals("忄 + □", recovery.clue)
        assertEquals(listOf("情"), recovery.answer)
        assertTrue(recovery.inPlace)
        assertEquals("青 + 氵 → ?", planner.components("清").single { it.type == HanziDrillType.Add }.clue)
        assertTrue(planner.components("情").none { it.type == HanziDrillType.Layout })
        assertTrue(planner.components("请").any { it.type == HanziDrillType.Replace && it.clue == "清   氵 → 讠" })
        assertTrue(planner.positions("情").size == 2)
        assertEquals(listOf("末", "未", "朱"), planner.contrast("末").map { it.subject })
    }

    @Test fun aLocatedOmissionTargetsTheComponentAndPlainPracticeKeepsOnlyRecall() {
        val planner = HanziDrills(data, setOf("请"))
        val now = 86_400_000L
        val card = card(1, "请问").copy(introducedAt = 1, example = "请问你是谁？")
        val profile = HanziProfile(goal = HanziGoal.Write).record(HanziSkill.Memory, HandwritingIssue.Missing,
            "青", null, 1, stroke = 8)
        val correction = planner.corrections("请", profile.correction!!, listOf(card), setOf("请")).single()
        assertEquals(HanziDrillType.MissingPart, correction.type)
        assertEquals(1, correction.part)
        val ungrouped = planner.corrections("手", profile.correction.copy(component = null, stroke = 1),
            emptyList(), setOf("手")).single()
        assertEquals(HanziDrillType.MissingStroke, ungrouped.type)
        assertEquals(1, ungrouped.stroke)
        assertEquals(HanziSkill.Structure, correction.type.skill)
        assertNull(correction.card)

        val profiles = mapOf("请" to profile)
        val adaptive = planner.writingSession(listOf(card), profiles, listOf(card), now)
        val plain = planner.writingSession(listOf(card), profiles, listOf(card), now, mode = HanziPracticeMode.Plain)
        assertTrue(adaptive.any { it.type == HanziDrillType.MissingPart })
        assertTrue(adaptive.none { it.type == HanziDrillType.SentenceUse })
        val known = profile.record(HanziSkill.Memory, null, null, null, now)
        assertTrue(planner.writingSession(listOf(card), mapOf("请" to known), listOf(card), now)
            .any { it.type == HanziDrillType.SentenceUse })
        assertEquals(listOf(HanziDrillType.SavedWord, HanziDrillType.Memory), plain.map { it.type })
    }

    @Test fun retainedRecallUsesElapsedTimeAndKeepsThePracticeModesSeparate() {
        val day = 86_400_000L
        val adaptive = HanziPracticeMode.Adaptive
        val plain = HanziPracticeMode.Plain
        val history = HanziPracticeHistory().expose(day, adaptive)
            .check(day + 1, adaptive, true, 1500, lapse = false, advanced = false)
            .check(2 * day + 1, adaptive, true, 1200, lapse = false, advanced = true)
            .check(9 * day + 1, adaptive, false, 1000, lapse = true, advanced = false)
            .hint(10 * day, adaptive)
            .check(40 * day, plain, true, 900, lapse = false, advanced = false)
            .check(70 * day, plain, true, 700, lapse = false, advanced = false)
        assertEquals(history, HanziPracticeHistory.decode(history.encode()))
        assertEquals(HanziPracticeHistory(), HanziPracticeHistory.decode(null))
        assertEquals(mapOf(HanziRetentionGap.Day to RecallCount(1, 1), HanziRetentionGap.Week to RecallCount(1, 0)),
            history.modes.getValue(adaptive).retention)
        assertEquals(mapOf(HanziRetentionGap.Month to RecallCount(1, 1)), history.modes.getValue(plain).retention)
        assertEquals(1, history.modes.getValue(adaptive).hints)
        assertEquals(1, history.modes.getValue(adaptive).lapses)
    }

    @Test fun duePracticeSeparatesGoalsAndSkills() {
        val now = 1_000_000_000L
        val planner = HanziDrills(data, emptySet())
        val writing = HanziProfile(goal = HanziGoal.Write).record(HanziSkill.Memory, HandwritingIssue.Missing, "青", null, now - 700_000)
        val knowOnly = HanziProfile(goal = HanziGoal.Recognize, recognized = true)
        val tasks = planner.daily(mapOf("请" to writing, "未" to knowOnly), emptyList(), now)
        assertEquals(HanziDrill(HanziDrillType.Memory, "请"), tasks.first())
        val correction = planner.corrections("请", writing.correction!!, emptyList(), setOf("请")).single()
        assertEquals(HanziDrillType.MissingPart, correction.type)
        assertEquals(1, correction.part)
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
        assertEquals(HanziDrillType.Study, queue.first().type)
        val firstCard = queue.first { it.card != null }
        assertEquals(cards.first(), firstCard.card)
        assertEquals(listOf(1L, 2L, 4L), queue.mapNotNull { it.card?.id })
        assertEquals(listOf("请", "问"), firstCard.answer)
        assertEquals(setOf(1), firstCard.given)
        assertEquals(listOf(0), firstCard.required)
        assertTrue(queue.any { it.card == null && it.subject == "雨" })
        assertTrue(queue.any { it.card == null && it.subject == "情" })
        assertTrue(queue.none { it.card == null && it.subject == "问" })
        assertTrue(queue.first { it.card?.id == 4L }.answer.isEmpty())
        assertEquals(setOf("请", "问", "清", "楚", "心", "情", "第", "课", "雨"), savedSignOrder(cards, profiles).toSet())
    }

    @Test fun firstEncounterTeachesBeforeTestingAndWordsLoseSupportGradually() {
        val planner = HanziDrills(data, emptySet())
        val word = card(1, "手杖").copy(reading = "shǒuzhàng", translation = "трость", example = "老人拄着手杖慢慢地走。")
        val known = HanziProfile().record(HanziSkill.Memory, null, null, null, 5L)
        val steps = planner.writingSession(listOf(word), mapOf("手" to known), listOf(word), 10L)
        assertEquals(HanziDrillType.Study, steps.first().type)
        assertEquals("杖", steps.first().subject)
        val gap = steps.first { it.wordLevel == WordLevel.Sign }
        assertEquals("手□ · shǒuzhàng · трость", gap.clue)
        assertEquals(listOf("杖"), gap.answer)
        assertNull(gap.card)
        assertEquals(setOf("杖"), steps.first { it.card != null }.prerequisites)
        val signs = mapOf("手" to known, "杖" to known)
        fun prompt(count: Int, example: String = word.example): HanziDrill {
            val reviewed = word.copy(writingSuccessfulReviews = count, example = example)
            return planner.writingSession(listOf(reviewed), signs, listOf(reviewed), 10L).first { it.card != null }
        }
        assertEquals(WordLevel.Reading, prompt(0).wordLevel)
        assertEquals(WordLevel.Context, prompt(1).wordLevel)
        assertEquals("老人拄着____慢慢地走。", prompt(1).clue)
        assertEquals(WordLevel.Meaning, prompt(2).wordLevel)
        assertEquals(WordLevel.Meaning, prompt(1, "手杖。").wordLevel)
    }

    @Test fun confusedRightPartGetsItsOwnConstructionAndLocalPractice() {
        val planner = HanziDrills(data, setOf("拆", "折"))
        val compare = planner.compare("拆", "折")!!
        assertEquals(1, compare.part)
        assertTrue(compare.contrast!!.difference!!.contains("точк"))
        assertEquals(setOf(7), compare.contrast.marks["拆"])
        val profile = HanziProfile().record(HanziSkill.Memory, HandwritingIssue.Missing, "扌", null, 10L)
            .record(HanziSkill.Memory, HandwritingIssue.Confusion, "斥", "折", 20L)
        assertEquals("斥", profile.weakPart())
        val task = planner.intensiveSteps("拆", profile).last()
        val puzzle = requireNotNull(task.construction)
        assertEquals(listOf(1), puzzle.toFill)
        assertTrue("斤" in puzzle.choices && "斥" in puzzle.choices)
        val practice = planner.afterConstruction(task)
        assertTrue(practice.inPlace)
        assertEquals(1, practice.part)
        assertTrue(planner.mnemonic("拆")!!.contains("斥"))
        val shape = HandwritingCheck(HandwritingIssue.Shape, (0..6).toSet())
        assertEquals(1, shape.affectedPart(data["拆"]))
        assertNull(shape.copy(matching = setOf(0, 1, 3)).affectedPart(data["拆"]))
    }

    @Test fun forgottenSignsReenterLearningAfterIndependentSuccesses() {
        var profile = HanziProfile(goal = HanziGoal.Write)
        assertEquals(LearningStage.New, profile.stage)
        profile = profile.recordHint(HanziSkill.Memory, 1)
        assertEquals(LearningStage.Learning, profile.stage)
        profile = profile.record(HanziSkill.Memory, null, null, null, 2)
        assertEquals(LearningStage.Consolidating, profile.stage)
        repeat(2) { profile = profile.record(HanziSkill.Memory, null, null, null, profile.skill(HanziSkill.Memory).due) }
        assertEquals(LearningStage.Mastered, profile.stage)
        profile = profile.record(HanziSkill.Memory, HandwritingIssue.Recall, null, null, profile.skill(HanziSkill.Memory).due)
        assertEquals(LearningStage.Learning, profile.stage)
        val tasks = HanziDrills(data, emptySet()).daily(mapOf("眼" to profile), emptyList(), profile.skill(HanziSkill.Memory).due)
        assertEquals(HanziDrillType.Study, tasks.first().type)
        assertTrue(tasks[1].intensive)
        val recoveredAt = profile.skill(HanziSkill.Memory).due - 500_000L
        val recovered = profile.record(HanziSkill.Memory, null, null, null, recoveredAt)
        assertEquals(recoveredAt + 86_400_000L, recovered.skill(HanziSkill.Memory).due)
    }

    @Test fun aWordMistakeBringsTheSpecificComponentThenTheOriginalCardWithoutASecondRating() {
        val planner = HanziDrills(data, setOf("请", "问", "清"))
        val cards = listOf(card(1, "请问"), card(2, "走路"), card(3, "你好"))
        val due = planner.writingSession(cards, emptyMap(), cards, 5L).filter { it.card != null }
        val mistake = HanziMistake(HandwritingIssue.Confusion, HanziSkill.Memory, null, "清", 6L)
        val correction = planner.corrections("请", mistake, cards, setOf("请")).single()
        assertEquals(HanziDrillType.Compare, correction.type)
        assertEquals(listOf("请", "清"), correction.contrast?.signs)
        assertEquals(listOf("请"), correction.answer)
        val componentExercise = planner.afterComparison(correction)
        assertEquals(HanziDrillType.MissingPart, componentExercise.type)
        assertEquals(0, componentExercise.part)
        assertTrue(componentExercise.inPlace)
        assertEquals("请", componentExercise.subject)
        assertNull(correction.card)
        val next = scheduleHanziRetry(due.drop(1) + correction, due.first(), needsPractice = true,
            difficult = false, practice = listOf(correction))
        assertTrue(next.indexOf(correction) < next.indexOfFirst { it.recheck })
        assertEquals(due.first().card, next.last().card)
        assertTrue(next.last().recheck)
        assertEquals(1, next.count { it == correction })
        assertTrue(scheduleHanziRetry(emptyList(), next.last(), needsPractice = true, difficult = false).isEmpty())
    }

    @Test fun aRecordedConfusionNarrowsTheGroupAndKeepsTheRecallSeparate() {
        val trainer = HanziDrills(data, setOf("朱"))
        val mistake = HanziMistake(HandwritingIssue.Confusion, HanziSkill.Memory, null, "末", 6L)
        val comparison = trainer.corrections("未", mistake, emptyList(), setOf("未", "朱")).single()
        assertEquals(listOf("未", "末"), comparison.contrast?.signs)
        assertEquals(mapOf("未" to setOf(0, 1), "末" to setOf(0, 1)), comparison.contrast?.marks)
        assertTrue(trainer.corrections("未", mistake, emptyList(), setOf("朱")).isEmpty())
        val recall = trainer.afterComparison(comparison)
        assertEquals(HanziDrillType.Memory, recall.type)
        assertEquals("未", recall.subject)
        assertTrue(recall.modelWasShown)
        val later = scheduleHanziRetry(listOf(HanziDrill(HanziDrillType.Memory, "朱")), recall,
            needsPractice = true, difficult = false).last()
        assertTrue(later.recheck)
        assertFalse(later.modelWasShown)

        val japanese = HanziDrills(kanji, emptySet(), script = WritingScript.JAPANESE)
        assertEquals(listOf("シ", "ツ"), japanese.compare("シ", "ツ")?.contrast?.signs)
        assertNull(japanese.compare("シ", "X"))
    }

    @Test fun comparisonPairsEachCommonStrokeOnlyOnce() {
        val stroke = listOf(StrokePoint(.2f, .4f), StrokePoint(.8f, .4f))
        val (extra, missing) = pairContrastMarks(listOf(stroke, stroke), listOf(stroke))
        assertEquals(1, extra.size)
        assertTrue(missing.isEmpty())
        assertEquals(emptySet<Int>() to emptySet<Int>(), pairContrastMarks(listOf(stroke), listOf(stroke)))
    }

    @Test fun helpFollowsAvailableLevelsAndPointsAtTheConfirmedMissingStroke() {
        val check = HandwritingCheck(HandwritingIssue.Missing, matching = setOf(0, 1, 3), missingComponent = 1)
        var level: HanziHintLevel? = null
        val hints = generateSequence {
            nextHanziHint(level, "⿰", "Вода", "青" to setOf(2, 3), 4, check)?.also { level = it.level }
        }.take(6).toList()
        assertEquals(HanziHintLevel.entries, hints.map { it.level })
        assertEquals(setOf(2, 3), hints[2].strokes)
        assertEquals(setOf(2), hints[3].strokes)
        assertEquals(setOf(0, 1, 2, 3), hints[4].strokes)
        assertEquals(HanziHintLevel.Stroke, nextHanziHint(null, null, null, null, 2, null)?.level)
    }

    @Test fun hintsBringReviewForwardWithoutIncreasingIndependentSuccesses() {
        val profile = HanziProfile().record(HanziSkill.Memory, null, null, null, 1000)
        val helped = profile.recordHint(HanziSkill.Memory, 2000).recordHint(HanziSkill.Memory, 2200)
        assertEquals(2, helped.hintsUsed)
        assertEquals(profile.recent, helped.recent)
        assertEquals(profile.skill(HanziSkill.Memory).successes, helped.skill(HanziSkill.Memory).successes)
        assertEquals(profile.skill(HanziSkill.Memory).attempts, helped.skill(HanziSkill.Memory).attempts)
        assertEquals(602_000L, helped.skill(HanziSkill.Memory).due)
    }

    @Test fun difficultRecallGetsEarlyLaterAndFinalChecksWithinTheSession() {
        val task = HanziDrill(HanziDrillType.Memory, "请")
        val others = "问清雨林左上树北东".map { HanziDrill(HanziDrillType.Memory, it.toString()) }
        val correction = HanziDrill(HanziDrillType.Study, task.subject)
        assertEquals(others, scheduleHanziRetry(others, task, needsPractice = false, difficult = true))
        val first = scheduleHanziRetry(others, task, needsPractice = true, difficult = true, practice = listOf(correction))
        assertEquals(correction, first[0])
        assertEquals(task.copy(retry = HanziRetry.Early), first[2])
        val second = scheduleHanziRetry(others, first[2], needsPractice = false, difficult = true)
        assertEquals(task.copy(retry = HanziRetry.Later), second[5])
        val last = scheduleHanziRetry(others, second[5], needsPractice = false, difficult = true)
        assertEquals(task.copy(retry = HanziRetry.End), last.last())
        assertEquals(others, scheduleHanziRetry(others, last.last(), needsPractice = true, difficult = true))
        val alreadyLearning = others.take(2).map { it.copy(retry = HanziRetry.Early) }
        assertEquals(alreadyLearning, scheduleHanziRetry(alreadyLearning, task, needsPractice = true, difficult = true))
    }

    @Test fun aDifficultBacklogDefersNewWordsAndSignsWhileKeepingDueCards() {
        val planner = HanziDrills(data, emptySet())
        val now = 1_000_000L
        val hard = HanziProfile(goal = HanziGoal.Write, hard = true)
            .record(HanziSkill.Memory, HandwritingIssue.Recall, null, null, 1L)
        val profiles = mapOf("请" to hard, "清" to hard, "雨" to HanziProfile(goal = HanziGoal.Write))
        val due = card(1, "请问").copy(introducedAt = 2)
        val fresh = card(2, "每次")
        val tasks = planner.writingSession(listOf(due, fresh), profiles, listOf(due, fresh), now)
        assertEquals(listOf(due), tasks.mapNotNull { it.card })
        assertTrue(tasks.none { it.subject == "雨" })
        assertTrue(tasks.any { it.subject == "清" })
    }

    @Test fun theSameCharacterInSeveralCardsDoesNotAdvanceSeveralIntervalsInOneSession() {
        val first = HanziProfile().record(HanziSkill.Memory, null, null, null, 1000)
        val soon = first.record(HanziSkill.Memory, null, null, null, 1100)
        assertEquals(1, soon.skill(HanziSkill.Memory).successes)
        assertEquals(2, soon.skill(HanziSkill.Memory).attempts)
        assertEquals(first.skill(HanziSkill.Memory).due, soon.skill(HanziSkill.Memory).due)
        assertEquals(0, soon.skill(HanziSkill.Dictation).attempts)
    }

    private val kanji by lazy { File("src/main/assets/ja/kanji-components.tsv").useLines { HanziComponents.read(it, emptyMap()) } }

    @Test fun japaneseWordsAskTheKanjiAndGiveTheOkurigana() {
        assertEquals(listOf("食", "べ", "る") to setOf(1, 2), WritingScript.JAPANESE.wordAnswer("食べる"))
        assertEquals(listOf("ひ", "ら", "が", "な") to emptySet<Int>(), WritingScript.JAPANESE.wordAnswer("ひらがな"))
        assertNull(WritingScript.JAPANESE.wordAnswer("Tシャツ"))
        assertNull(WritingScript.CHINESE.wordAnswer("食べる"))
        val card = WordCard(id = 1, language = "ja-JP", word = "食べる", reading = "たべる", translation = "есть",
            example = "毎日パンを食べる。", exampleTranslation = "")
        val planner = HanziDrills(kanji, setOf("食"), script = WritingScript.JAPANESE)
        val task = planner.writingSession(listOf(card), emptyMap(), listOf(card), 0L).first { it.card != null }
        assertEquals("食", task.subject)
        assertEquals(listOf("食", "べ", "る"), task.answer)
        assertEquals(listOf(0), task.required)
        val dictation = planner.dictation(listOf(card)).associateBy { it.type }
        assertEquals("食べる", dictation[HanziDrillType.WordAudio]?.audio)
        assertEquals("毎日パンを＿＿。", dictation[HanziDrillType.ContextAudio]?.clue)
        val sentence = dictation.getValue(HanziDrillType.SentenceAudio)
        assertEquals(listOf("毎", "日", "パ", "ン", "を", "食", "べ", "る"), sentence.answer)
        assertEquals(listOf(0, 1, 5), sentence.required)
    }

    @Test fun aKanaWordIsWrittenInKana() {
        val card = WordCard(id = 2, language = "ja-JP", word = "ありがとう", reading = "", translation = "спасибо",
            example = "", exampleTranslation = "")
        val task = HanziDrills(kanji, emptySet(), script = WritingScript.JAPANESE)
            .writingSession(listOf(card), emptyMap(), listOf(card), 0L).single()
        assertEquals("ありがとう".map(Char::toString), task.answer)
        assertTrue(task.given.isEmpty())
    }

    @Test fun kanjiDataHasDecompositionsReadingsAndExamples() {
        assertEquals(HanziStructure.LeftRight, kanji["清"]?.structure)
        assertEquals(listOf("氵", "青"), kanji["清"]?.parts?.map { it.ids })
        assertEquals("氵", kanji["清"]?.radical)
        val table = File("src/main/assets/ja/kanji.tsv").useLines { KanjiTable.read(it) }
        val water = table["水"]!!
        assertEquals(listOf("スイ"), water.on)
        assertEquals("вода", water.meaning)
        assertEquals(4, water.jlpt)
        assertTrue(water.examples.any { it.first == "水曜日" && it.second == "すいようび" })
        assertTrue(table["清"]!!.meaning.isNotBlank())
        val radicals = File("src/main/assets/ja/radicals.tsv").useLines { HanziRadicals.read(it) }
        assertTrue(radicals["氵"]!!.name.startsWith("さんずい"))
    }

    @Test fun constructorUsesVerifiedComponentsAndKeepsTheForgottenPartHidden() {
        val chinese = HanziDrills(data, setOf("肚", "清"))
        val neck = chinese.construct("脖")!!.construction!!
        assertEquals(HanziStructure.LeftRight, neck.structure)
        assertEquals(listOf("⺼", "孛"), neck.parts)
        assertEquals(listOf(1), neck.toFill)
        assertTrue("孛" in neck.choices)
        assertTrue("⺼" !in neck.choices)
        assertEquals(neck.choices.distinct(), neck.choices)
        assertTrue(neck.choices.size > 2)
        val leftMissing = chinese.construct("清", forgottenPart = "氵")!!.construction!!
        assertEquals(listOf(0), leftMissing.toFill)
        assertTrue("氵" in leftMissing.choices)

        val japanese = HanziDrills(kanji, emptySet(), script = WritingScript.JAPANESE)
        val kan = japanese.construct("漢")!!.construction!!
        assertEquals(listOf("氵", "𦰩"), kan.parts)
        assertTrue("𦰩" in kan.choices)
        assertNull(japanese.construct("一"))
        assertNull(japanese.construct("あ"))
        assertNull(chinese.construct("临"))
    }

    @Test fun constructorIsAutomaticForNewHardSignsAndRepeatedMistakesOnly() {
        val trainer = HanziDrills(data, emptySet())
        val now = 2_000_000L
        val profile = HanziProfile(goal = HanziGoal.Write)
        val hard = profile.copy(hard = true)
        val fresh = trainer.daily(mapOf("清" to hard, "明" to profile), emptyList(), now)
        assertEquals(listOf("清"), fresh.filter { it.type == HanziDrillType.Construct }.map { it.subject })
        val stable = hard.copy(skills = mapOf(HanziSkill.Memory to HanziSkillProgress(3, 3, now - 1)), recent = listOf(true))
        val review = trainer.daily(mapOf("清" to stable), emptyList(), now)
        assertEquals(HanziDrillType.Memory, review.first().type)
        assertTrue(review.none { it.type == HanziDrillType.Construct })

        val mistake = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory, "青", null, now)
        val once = profile.record(HanziSkill.Memory, mistake.issue, mistake.component, null, now - 1)
        assertEquals(HanziDrillType.MissingPart, trainer.corrections("清", mistake, emptyList(), setOf("清"), once).single().type)
        val twice = once.record(HanziSkill.Memory, mistake.issue, mistake.component, null, now)
        val correction = trainer.corrections("清", mistake, emptyList(), setOf("清"), twice).single()
        assertEquals(HanziDrillType.Construct, correction.type)
        assertEquals(listOf(1), correction.construction!!.toFill)
        val forgotten = mistake.copy(issue = HandwritingIssue.Recall, component = null)
        assertEquals(listOf(HanziDrillType.Study, HanziDrillType.Construct),
            trainer.corrections("清", forgotten, emptyList(), setOf("清"), twice).map { it.type })
    }

    @Test fun newlyMappedKanjiHaveExercisesForBothComponents() {
        val planner = HanziDrills(kanji, emptySet(), script = WritingScript.JAPANESE)
        assertEquals(listOf("氵", "𦰩"), kanji["漢"]?.parts?.map { it.ids })
        val firstComponentSizes = mapOf("漢" to 3, "難" to 10, "愛" to 4, "夢" to 10, "親" to 9, "新" to 9, "夏" to 7)
        firstComponentSizes.forEach { (sign, firstSize) ->
            val entry = kanji[sign]!!
            val strokeCount = medians(sign, WritingScript.JAPANESE).size
            assertEquals(sign, (0 until firstSize).toList(), entry.strokesFor(0))
            assertEquals(sign, (firstSize until strokeCount).toList(), entry.strokesFor(1))
            assertEquals(sign, listOf(0, 1), planner.components(sign).filter { it.inPlace }.map { it.part })
        }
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
        val reversed = WholeHanziMatcher.check(model.asReversed(), model)
        assertTrue(reversed.passed)
        assertEquals(listOf(HandwritingIssue.Order), reversed.remarks)
    }

    @Test fun aMissingStrokeSelectsItsActualComponentInChineseAndJapanese() {
        for ((script, graph) in listOf(WritingScript.CHINESE to data, WritingScript.JAPANESE to kanji)) {
            val sign = "清"
            val model = medians(sign, script)
            val entry = graph[sign]!!
            val planner = HanziDrills(graph, emptySet(), script = script)
            val transformed = model.map { stroke -> stroke.map { StrokePoint(it.x * .85f + .07f, it.y * .85f + .08f) } }
            assertTrue(WholeHanziMatcher.check(model, model, components = entry.strokeComponents).passed)
            for (part in entry.parts.indices) {
                val removed = entry.strokesFor(part).last()
                for (drawing in listOf(model, transformed)) {
                    val partial = drawing.filterIndexed { i, _ -> i != removed }
                    val result = WholeHanziMatcher.check(partial, model, components = entry.strokeComponents)
                    assertEquals("$script for part $part", HandwritingIssue.Missing, result.issue)
                    assertEquals("$script for part $part", model.indices.toSet() - removed, result.matching)
                    assertEquals("$script for part $part", part, result.missingComponent)
                    val mistake = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory,
                        entry.parts[result.missingComponent!!].ids, null, 0L)
                    assertEquals(part, planner.corrections(sign, mistake, emptyList(), setOf(sign)).single().part)
                }
            }
        }
    }

    @Test fun anAmbiguousOmissionDoesNotSelectAComponent() {
        fun horizontal(y: Float) = listOf(StrokePoint(.2f, y), StrokePoint(.8f, y))
        val model = listOf(horizontal(.375f), horizontal(.625f))
        val result = WholeHanziMatcher.check(listOf(horizontal(.5f)), model, components = listOf(0, 1))
        assertEquals(HandwritingIssue.Missing, result.issue)
        assertTrue(result.matching.isEmpty())
        assertNull(result.missingComponent)
        val planner = HanziDrills(data, emptySet())
        val mistake = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory, null, null, 0L)
        assertEquals(HanziDrill(HanziDrillType.Copy, "清"), planner.corrections("清", mistake, emptyList(), setOf("清")).single())
    }

    private fun medians(sign: String, script: WritingScript = WritingScript.CHINESE): List<List<StrokePoint>> =
        ZipFile("src/main/assets/${script.strokeAsset}").use { zip ->
            val entry = zip.getEntry("characters/${sign.codePointAt(0).toString(16).uppercase()}.json")
            val raw = JSONObject(zip.getInputStream(entry).bufferedReader().readText()).getJSONArray("medians")
            (0 until raw.length()).map { s ->
                val stroke = raw.getJSONArray(s)
                (0 until stroke.length()).map { p ->
                    val point = stroke.getJSONArray(p)
                    StrokePoint(point.getDouble(0).toFloat() / 1024f, (900f - point.getDouble(1).toFloat()) / 1024f)
                }
            }
        }

    @Test fun aWellWrittenSignWithLooseProportionsIsAccepted() {
        // Traced from a user's screenshot: 会 with 云 shifted and smaller, once rejected as «Верх — низ».
        val drawn = listOf(
            listOf(455 to 795, 365 to 895, 275 to 990), listOf(455 to 820, 610 to 925), listOf(375 to 1003, 540 to 970),
            listOf(355 to 1120, 420 to 1095, 555 to 1078), listOf(510 to 1095, 395 to 1245, 570 to 1180), listOf(565 to 1170, 690 to 1255),
        ).map { stroke -> stroke.map { (x, y) -> StrokePoint((x - 108) / 707f, (y - 650) / 707f) } }
        val result = WholeHanziMatcher.check(drawn, medians("会"), components = data["会"]!!.strokeComponents)
        assertTrue(result.passed)
        assertTrue(HandwritingIssue.Layout !in result.remarks)
    }

    @Test fun shortRoundedWalkBendIsAcceptedOnlyForTheWalkComponent() {
        val model = medians("过")
        val entry = data["过"]!!
        val part = entry.strokesFor(0)
        val bend = listOf(143 to 675, 151 to 667, 174 to 651, 188 to 645, 161 to 702, 149 to 733,
            146 to 756, 151 to 777, 162 to 795, 178 to 808, 194 to 815, 217 to 822)
            .map { (x, y) -> StrokePoint((x - 25) / 541f, (y - 405) / 541f) }
        val drawn = model.toMutableList().also { it[4] = bend }
        val own = part.map { drawn[it] }
        assertFalse(WholeHanziMatcher.checkPart(own, model, part).passed)
        assertTrue(WholeHanziMatcher.checkPart(own, model, part, entry.strokeComponents, entry.walkBendIndex).passed)
        assertTrue(WholeHanziMatcher.check(drawn, model, components = entry.strokeComponents,
            walkBendIndex = entry.walkBendIndex).passed)
        assertNull(data["会"]!!.walkBendIndex)
        assertEquals(5, data["近"]!!.walkBendIndex)
    }

    @Test fun roundedWalkFromMemoryAndInPlace() {
        fun verify(sign: String, left: Int, top: Int, side: Float, vararg points: Pair<Int, Int>) {
            val entry = data[sign]!!
            val model = medians(sign)
            val index = entry.walkBendIndex!!
            val part = entry.strokesFor(0)
            val drawing = model.toMutableList()
            drawing[index] = points.map { (x, y) -> StrokePoint((x - left) / side, (y - top) / side) }
            assertTrue(sign, WholeHanziMatcher.check(drawing, model, components = entry.strokeComponents,
                walkBendIndex = index).passed)
            assertTrue(sign, WholeHanziMatcher.checkPart(part.map { drawing[it] }, model, part,
                entry.strokeComponents, index).passed)
            drawing[index] = listOf(StrokePoint(.1f, .5f), StrokePoint(.34f, .5f))
            assertFalse(WholeHanziMatcher.check(drawing, model, components = entry.strokeComponents,
                walkBendIndex = index).passed)
        }
        verify("通", 14, 196, 293f, 63 to 367, 79 to 356, 61 to 409, 61 to 418, 68 to 422, 96 to 430)
        verify("通", 8, 123, 174f, 44 to 221, 54 to 217, 45 to 242, 45 to 250, 49 to 257, 62 to 265)
        verify("退", 14, 237, 293f, 84 to 362, 101 to 348, 81 to 395, 77 to 419, 82 to 430, 98 to 445, 130 to 462)
    }

    @Test fun manualDeferralStopsTheWholeSignAndItsDrillsForThisSessionOnly() {
        val session = HanziSession()
        session.defer("通")
        assertFalse(session.available(HanziDrill(HanziDrillType.Study, "通")))
        assertFalse(session.available(HanziDrill(HanziDrillType.PartAlone, "通", listOf("辶"))))
        assertTrue(session.available(HanziDrill(HanziDrillType.Memory, "退")))
        assertTrue(HanziSession().available(HanziDrill(HanziDrillType.Memory, "通")))
    }

    @Test fun aCompoundStrokeWithOtherProportionsIsStillTheSameStroke() {
        // From a user's screenshot: 卷 with the 𠃌 of 㔾 narrow and tall was rejected as «Не та черта».
        val model = medians("卷")
        val parts = data["卷"]!!.strokeComponents
        fun with(hook: List<Pair<Float, Float>>) = model.toMutableList().also { it[6] = hook.map { (x, y) -> StrokePoint(x, y) } }
        assertTrue(WholeHanziMatcher.check(with(listOf(.5f to .575f, .545f to .575f, .545f to .8f, .5f to .78f)), model, components = parts).passed)
        // A plain 竖 or 撇 in its place is another stroke.
        assertFalse(WholeHanziMatcher.check(with(listOf(.545f to .575f, .545f to .8f)), model, components = parts).passed)
        assertFalse(WholeHanziMatcher.check(with(listOf(.6f to .575f, .45f to .8f)), model, components = parts).passed)
    }

    @Test fun onlyTargetStrokesCountEvenWhenGuideWasTracedTwice() {
        val model = medians("通")
        val entry = data["通"]!!
        val target = entry.strokesFor(0)
        assertEquals("辶", entry.parts[0].ids)
        val needed = target.map { model[it] }
        val given = entry.strokesFor(1).map { model[it] }
        fun judge(strokes: List<List<StrokePoint>>) =
            WholeHanziMatcher.checkPart(strokes, model, target, entry.strokeComponents)
        assertTrue(judge(needed).passed)
        assertTrue(judge(given + given + needed).passed)
        assertFalse(judge(given).passed)
        assertTrue(judge(given).guideOnly)
        assertEquals(HandwritingIssue.Missing, judge(given.take(1) + needed.drop(1)).issue)
        assertFalse(judge(needed + listOf(needed.first())).passed)
    }

    @Test fun insideAnOverlayTheOmittedPartKeepsItsOwnStrokes() {
        val graph = data["两"]!!
        val region = graph.affectedRegion(setOf(0, 1, 2))!!
        assertEquals("从", region.ids)
        assertEquals(listOf(3, 4, 5, 6), region.strokes)
        assertNull(graph.affectedRegion(setOf(0)))
        val planner = HanziDrills(data, emptySet())
        val mistake = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory, "从", null, 1)
        assertEquals(region, planner.corrections("两", mistake, emptyList(), setOf("两")).single().region)
        assertTrue("从" in graph.reliableComponents())
        assertTrue(data["临"]!!.reliableComponents().isEmpty())
    }

    @Test fun reviewIntervalsAndEarlierAssistanceRequireEnoughEvidence() {
        val day = 86_400_000L
        fun profile(count: RecallCount) = HanziProfile(
            skills = mapOf(HanziSkill.Memory to HanziSkillProgress(3, 5, 7 * day)),
            practice = HanziPracticeHistory(modes = mapOf(HanziPracticeMode.Adaptive to
                HanziPracticeStats(retention = mapOf(HanziRetentionGap.Day to count)))))
        fun due(checks: Int, correct: Int) = profile(RecallCount(checks, correct)).adjustInterval(0).skill(HanziSkill.Memory).due
        assertEquals(7 * day, due(2, 0))
        assertEquals(5 * day, due(4, 1))
        assertEquals(8 * day, due(5, 5))
        val early = HanziProfile(learning = HanziLearning(memory = RecallCount(5, 1)))
        assertTrue(early.needsEarlierHelp())
        val session = HanziSession()
        val issue = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory, "黑", null, 1)
        assertEquals(Recovery.Target, session.miss("墨", issue, early.needsEarlierHelp()))
        assertEquals(Recovery.Relearn, session.miss("墨", issue, early.needsEarlierHelp()))
        assertEquals(Recovery.Defer, session.miss("墨", issue, early.needsEarlierHelp()))
    }

    @Test fun methodHistoryAffectsOnlyCompatibleDrills() {
        val planner = HanziDrills(data, emptySet())
        val counts = mapOf(HanziDrillType.Construct to RecallCount(6, 5),
            HanziDrillType.MissingPart to RecallCount(6, 1), HanziDrillType.Order to RecallCount(10, 10))
        val problem = HanziProfile().record(HanziSkill.Memory, HandwritingIssue.Missing, "青", null, 100)
        val miss = problem.correction!!
        fun decide(total: Map<HanziDrillType, RecallCount>, profile: HanziProfile = problem) =
            planner.corrections("清", miss, emptyList(), setOf("清"), profile, total).single().type
        assertEquals(HanziDrillType.MissingPart, decide(emptyMap()))
        assertEquals(HanziDrillType.Construct, decide(counts))
        val local = HanziLearning(methods = mapOf(HanziDrillType.Construct to RecallCount(2, 0),
            HanziDrillType.MissingPart to RecallCount(2, 2)))
        assertEquals(HanziDrillType.MissingPart, decide(counts, problem.copy(learning = local)))
        assertEquals(HanziDrillType.Construct, planner.recommend("清", problem, emptyMap(), counts).first().type)
    }

    @Test fun observationsSurviveRoundTripAndNoSameDayRetryCountsAsDelayed() {
        val day = 86_400_000L
        val study = HanziLearning().time(2300, true).taught(HanziDrillType.Construct)
            .taught(HanziDrillType.MissingPart).recall(false, day + 100, false)
            .recall(true, 300, false).time(1700, false).recall(true, 7 * day, true)
            .time(1500, false).recall(true, 30 * day, true)
        assertEquals(mapOf(HanziDrillType.MissingPart to RecallCount(1, 0)), study.methods)
        assertEquals(RecallCount(4, 3), study.memory)
        assertEquals(RecallCount(1, 0), study.byDay[1])
        assertEquals(RecallCount(1, 1), study.byDay[7])
        assertEquals(RecallCount(1, 1), study.byDay[30])
        assertEquals(4000L, study.masteredMillis)
        assertEquals(study, HanziLearning.decode(study.encode()))
        assertEquals(HanziLearning(), HanziLearning.decode(null))
        assertNull(HanziLearning().time(500, false).recall(true, day, true).masteredMillis)
    }

    @Test fun nestedShapesPreserveTheSmallestReliableRegion() {
        val graph = data["暴"]!!
        assertEquals(listOf("日", "共", "水"), graph.parts.map { it.ids })
        assertEquals((10..14).toList(), graph.strokesFor(2))
        val model = medians("暴")
        val check = WholeHanziMatcher.check(model.take(10), model, components = graph.strokeComponents)
        assertEquals(2, check.missingComponent)
        val planner = HanziDrills(data, emptySet())
        val puzzle = planner.construct("暴", "水")!!.copy(intensive = true)
        assertEquals(listOf(2), puzzle.construction!!.toFill)
        assertEquals(2, planner.afterConstruction(puzzle).part)
        val nested = planner.nestedStudy("墨", "黑") { false }
        assertEquals(listOf(HanziDrillType.Study, HanziDrillType.MissingPart), nested.map { it.type })
        assertEquals("黑", nested.last().subject)
        assertEquals("灬", data["黑"]!!.parts[nested.last().part!!].ids)
        assertTrue(planner.nestedStudy("墨", "黑") { it == "黑" }.isEmpty())
        assertNull(planner.mnemonic("临"))
        assertTrue(planner.mnemonic("墨")!!.contains("灬"))
    }

    @Test fun aWeakComponentInOneSignIsTargetedInAnother() {
        val planner = HanziDrills(data, emptySet())
        val card = card(10, "清")
        val progress = HanziPartProgress().record(false, "请", 1)
        fun queue(part: HanziPartProgress) = planner.writingSession(listOf(card), emptyMap(), listOf(card), 2,
            mapOf("青" to part))
        val focused = queue(progress).first { it.type == HanziDrillType.Construct }
        assertEquals(listOf(1), focused.construction!!.toFill)
        assertTrue(focused.intensive)
        assertEquals(1, planner.afterConstruction(focused).part)
        val learned = progress.record(true, "请", 2)
        assertFalse(queue(learned).first { it.type == HanziDrillType.Construct }.intensive)
    }

    @Test fun duplicatePartsRequirePositionEvidence() {
        val planner = HanziDrills(data, emptySet())
        assertNull(planner.targetedPart("羽", "习"))
        for (index in 0..1) {
            val stroke = data["羽"]!!.strokesFor(index).first()
            assertEquals(index, planner.targetedPart("羽", "习", stroke)?.part)
            val puzzle = planner.construct("羽", "习", stroke)!!.construction!!
            assertEquals(listOf(index), puzzle.toFill)
            assertEquals(1 - index, puzzle.given)
        }
    }

    @Test fun strictOrderDoesNotInvalidateShapeKnowledge() {
        val model = medians("羽")
        val drawing = model.map { it.reversed() }
        val normal = WholeHanziMatcher.check(drawing, model, components = data["羽"]!!.strokeComponents)
        assertTrue(normal.judged(false).passed)
        val strict = normal.judged(true)
        assertEquals(HandwritingIssue.Order, strict.issue)
        assertTrue(strict.correctForm)
        assertFalse(strict.passed)
        assertFalse(WholeHanziMatcher.check(model.drop(1), model).judged(true).correctForm)
    }

    @Test fun repeatedErrorsAreCappedAndSuccessResetsOnlyThatSign() {
        val session = HanziSession()
        val miss = HanziMistake(HandwritingIssue.Missing, HanziSkill.Memory, "辶", null, 123)
        assertEquals(Recovery.Feedback, session.miss("通", miss))
        assertEquals(Recovery.Target, session.miss("通", miss.copy(issue = HandwritingIssue.Shape)))
        assertEquals(Recovery.Relearn, session.miss("通", miss))
        assertEquals(Recovery.Defer, session.miss("通", miss))
        assertFalse(session.available(HanziDrill(HanziDrillType.SavedWord, "普", listOf("普", "通"))))
        assertFalse(session.available(HanziDrill(HanziDrillType.Memory, "通", retry = HanziRetry.End)))
        assertTrue(session.available(HanziDrill(HanziDrillType.Memory, "普")))
        session.written("墨", true)
        session.written("墨", false)
        session.written("墨", false)
        assertEquals(0, session.count(SessionRecall.Assisted))
        assertEquals(1, session.count(SessionRecall.Independent))
        assertEquals(1, session.count(SessionRecall.Deferred))
        session.miss("似", miss)
        session.written("似", false)
        assertEquals(Recovery.Feedback, session.miss("似", miss))
    }

    @Test fun requestForHelpAfterABreakCountsOnceForRetention() {
        val mode = HanziPracticeMode.Adaptive
        val now = 10L * 86_400_000
        val result = HanziPracticeHistory().expose(1L, mode).hint(now, mode).hint(now + 1, mode)
            .check(now + 2, mode, true, 50L, false, false)
        assertEquals(RecallCount(1, 0), result.modes.getValue(mode).retention[HanziRetentionGap.Week])
    }

    @Test fun aMissingComponentMayBeWrittenTogetherWithTheShownPart() {
        // From a user's screenshot: in 嘎 the user wrote 口 and also went over the shown 戛 — «Есть лишние черты».
        val model = medians("嘎")
        val components = data["嘎"]!!.strokeComponents
        val mouth = model.indices.filter { components[it] == 0 }
        val shifted = model.map { stroke -> stroke.map { it.copy(x = it.x + .02f, y = it.y - .015f) } }
        assertTrue(WholeHanziMatcher.checkPart(mouth.map { shifted[it] }, model, mouth, components).passed)
        assertTrue(WholeHanziMatcher.checkPart(shifted, model, mouth, components).passed)
        val small = shifted.map { stroke -> stroke.map { StrokePoint(it.x * .7f + .1f, it.y * .7f + .1f) } }
        assertTrue(WholeHanziMatcher.checkPart(small, model, mouth, components).passed)
        val scribble = listOf(StrokePoint(.1f, .9f), StrokePoint(.3f, .95f))
        assertEquals(HandwritingIssue.Extra, WholeHanziMatcher.checkPart(mouth.map { shifted[it] } + listOf(scribble), model, mouth, components).issue)
    }

    @Test fun swappedComponentsAndAnotherSignAreRejected() {
        val model = medians("明")
        val parts = data["明"]!!.strokeComponents
        fun middle(part: Int) = model.indices.filter { parts[it] == part }.flatMap { model[it] }.let { points ->
            (points.minOf { it.x } + points.maxOf { it.x }) / 2
        }
        val shift = middle(1) - middle(0)
        val swapped = model.mapIndexed { i, stroke -> stroke.map { it.copy(x = it.x + if (parts[i] == 0) shift else -shift) } }
        assertFalse(WholeHanziMatcher.check(swapped, model, components = parts).passed)
        assertFalse(WholeHanziMatcher.check(medians("旺"), model, components = parts).passed)
        // 朋 differs from 明 by one component only; the comparison with similar signs names it.
        val friend = medians("朋")
        val attempt = WholeHanziMatcher.check(friend, model, components = parts)
        assertTrue("朋" in data.similarCandidates("明", emptySet()))
        assertEquals("朋", WholeHanziMatcher.closerAlternative(friend, attempt, listOf(HanziCharacterData("朋", emptyList(), friend))))
        assertTrue(WholeHanziMatcher.check(model, model, components = parts).passed)
    }

    @Test fun strokesArePairedByTheCheapestOverallAssignment() {
        // Greedy row by row would take 0 → 0 (cost 1) and leave 1 → 1 (cost 10).
        val pairs = WholeHanziMatcher.assign(arrayOf(floatArrayOf(1f, 2f), floatArrayOf(2f, 10f)))
        assertArrayEquals(intArrayOf(1, 0), pairs)
    }

    @Test fun aRemarkKeepsTheSuccessAndOnlyARepeatedOneBecomesACorrection() {
        val first = HanziProfile().record(HanziSkill.Memory, null, "云", null, 1000, remark = HandwritingIssue.Layout)
        assertEquals(1, first.skill(HanziSkill.Memory).successes)
        assertTrue(first.mistakes.single().soft)
        assertNull(first.correction)
        val again = first.record(HanziSkill.Memory, null, "云", null, 90_000_000, remark = HandwritingIssue.Layout)
        assertEquals(HandwritingIssue.Layout, again.correction?.issue)
        assertEquals(2, again.skill(HanziSkill.Memory).successes)
        assertEquals(HanziGoal.Write, HanziProfile().toggleGoal(HanziGoal.Write).goal)
        assertNull(HanziProfile(goal = HanziGoal.Write).toggleGoal(HanziGoal.Write).goal)
    }

    @Test fun contrastMarksPointAtTheStrokesThatDiffer() {
        assertEquals(mapOf("免" to emptySet<Int>(), "兔" to setOf(7)), contrastMarks(mapOf("免" to medians("免"), "兔" to medians("兔"))))
        assertEquals(setOf(0, 2), contrastMarks(mapOf("土" to medians("土"), "士" to medians("士")))["土"])
        val signs = hanziContrasts.flatMap { it.signs }
        assertEquals(signs.size, signs.toSet().size)
    }

    private val radicals = File("src/main/assets/hanzi/radicals.tsv").useLines { HanziRadicals.read(it) }

    @Test fun everyRadicalOfTheComponentDataHasANameAndNumber() {
        val used = File("src/main/assets/hanzi/components.tsv").useLines { lines ->
            lines.filterNot { it.startsWith('#') }.mapNotNull { it.split('\t').getOrNull(2)?.takeIf(String::isNotBlank) }.toSet()
        }
        assertTrue(used.size > 150)
        assertEquals(emptyList<String>(), used.filter { radicals[it] == null }.sorted())
        assertEquals(HanziRadical("氵", 85, "вода (слева)"), radicals["氵"])
        assertEquals((1..214).toSet(), (1..214).filter { radicals.forms(it).isNotEmpty() }.toSet())
    }

    @Test fun aSignBecomesHardAfterRepeatedMissesOrALapseAndRecoversAfterAStreak() {
        val now = 1_000_000_000L
        var profile = HanziProfile()
        profile = profile.record(HanziSkill.Memory, HandwritingIssue.Missing, "青", null, now)
        assertFalse(profile.difficult)
        profile = profile.record(HanziSkill.Memory, null, null, null, now)
            .record(HanziSkill.Memory, HandwritingIssue.Recall, null, null, now)
        assertTrue(profile.difficult)
        assertEquals("青", profile.weakPart())
        // Structure exercises do not count as recall.
        assertEquals(3, profile.record(HanziSkill.Structure, HandwritingIssue.Missing, null, null, now).recent.size)
        repeat(3) { profile = profile.record(HanziSkill.Memory, null, null, null, now) }
        assertFalse(profile.difficult)
        assertTrue(profile.copy(hard = true).difficult)
        val confident = HanziProfile(skills = mapOf(HanziSkill.Memory to HanziSkillProgress(3, 3, now - 1)), recent = listOf(true, true, true))
        val forgotten = confident.record(HanziSkill.Memory, HandwritingIssue.Recall, null, null, now)
        assertEquals(1, forgotten.lapses)
        assertTrue(forgotten.difficult)
    }

    @Test fun aComponentKeepsTheSignsWhereItWasForgotten() {
        val now = 1_000_000_000L
        val part = HanziPartProgress().record(false, "请", now).record(false, "情", now)
        assertEquals(listOf("情", "请"), part.misses)
        assertTrue(part.weak(now))
        assertEquals(listOf("情"), part.written("请").misses)
        assertEquals(listOf("请"), part.record(true, "情", now).misses)
        assertFalse(HanziPartProgress().weak(now))
    }

    @Test fun aHardSignIsStudiedStepByStepFromItsWeakComponent() {
        val now = 1_000_000_000L
        val planner = HanziDrills(data, setOf("请", "清", "情"), radicals)
        val hard = HanziProfile(goal = HanziGoal.Write, hard = true)
            .record(HanziSkill.Memory, HandwritingIssue.Missing, "青", null, now - 700_000)
        val ladder = planner.ladder("请", hard, emptyMap(), now)
        assertEquals(listOf(HanziDrillType.Study, HanziDrillType.PartAlone, HanziDrillType.MissingPart, HanziDrillType.Copy),
            ladder.map { it.type })
        assertEquals(listOf("青"), ladder[1].answer)
        assertEquals(1, ladder[2].part)
        // A component that is already confident is practised in another sign instead of alone.
        val known = mapOf("青" to HanziPartProgress(HanziSkillProgress(3, 3, now + 86_400_000L)))
        val transfer = planner.ladder("请", hard, known, now)
        assertTrue(transfer.none { it.type == HanziDrillType.PartAlone })
        assertTrue(transfer[2].type == HanziDrillType.MissingPart && transfer[2].subject != "请")
        val daily = planner.daily(mapOf("请" to hard), emptyList(), now)
        assertEquals(HanziDrill(HanziDrillType.Study, "请"), daily.first())
        assertEquals(listOf(1), daily[1].construction?.toFill)
        assertTrue(daily[1].intensive)
        assertTrue(daily.none { it.type == HanziDrillType.Copy })
    }

    @Test fun radicalDrillsUseTheNameTheSignsAndTheCheckedMeaningComponent() {
        val planner = HanziDrills(data, setOf("湖", "清", "海"), radicals) { if (it == "湖") "hú · озеро" else "?" }
        val (water, signs) = planner.radicalsOf(listOf("湖", "清", "海", "请")).first()
        assertEquals("氵", water.form)
        assertEquals(setOf("湖", "清", "海"), signs.toSet())
        val fresh = planner.radical(water, signs, null)
        assertEquals(HanziDrillType.Radical, fresh.first().type)
        assertEquals(listOf("氵"), fresh.first().answer)
        assertTrue(fresh.first().clue.contains("вода"))
        assertTrue(signs.all { it in fresh.first().clue })
        val family = fresh.single { it.type == HanziDrillType.KeyFamily }
        assertEquals(3, family.answer.size)
        val learned = planner.radical(water, signs, HanziPartProgress(HanziSkillProgress(1, 1, 0)))
        assertEquals(HanziDrillType.KeyFamily, learned.first().type)
        val meaning = planner.meaningPart("湖")!!
        assertEquals(listOf("氵"), meaning.answer)
        assertTrue(meaning.clue.startsWith("湖 · hú · озеро"))
        assertNull(planner.meaningPart("思"))
        assertTrue(HanziDrillType.MeaningPart.component && !HanziDrillType.KeyFamily.component)
    }
}
