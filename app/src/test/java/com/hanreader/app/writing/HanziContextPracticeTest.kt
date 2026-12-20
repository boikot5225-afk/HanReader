package com.hanreader.app.writing

import com.hanreader.app.CardExample
import com.hanreader.app.WordCard
import com.hanreader.app.WordSource
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class HanziContextPracticeTest {
    private val card = WordCard(8, "zh-CN", "心情", "xīnqíng", "настроение", "我心情很好。", "У меня отличное настроение.",
        introducedAt = 1, writingSuccessfulReviews = 1)
    private val at = 86_400_000L
    private val hour = 3_600_000L
    private val examples = HanziSentenceExamples()
    private val memory = HanziSkill.Memory
    private val planner = HanziDrills(graph, setOf("心", "清", "情", "晴", "妈"))
    private val first = planner.sentenceUse("情", card, examples)!!
    private val profile = HanziProfile(goal = HanziGoal.Write,
        practice = HanziPracticeHistory(lastExposure = at, independent = true).rememberContext(first))
        .record(memory, null, null, null, at)
    private val variant = "雨天会影响心情。"
    private val available = HanziSentenceExamples(
        listOf(CardExample(1, card.id, "我 心情很好！", ""), CardExample(2, card.id, variant, "Дождь влияет на настроение.")),
        listOf(WordSource(cardId = card.id, bookId = 2, bookTitle = "Проза", chapterIndex = 0,
            chapterTitle = "Начало", sentence = variant)))

    @Test fun eachDuplicateIsMaskedButOnlyOneSignIsRequested() {
        val mother = card.copy(word = "妈妈", reading = "māma", translation = "мама", example = "妈妈来了。")
        val task = planner.wordUse("妈", listOf(mother)).single()
        assertEquals("□□ · мама\nОдин знак для всех пропусков", task.clue)
        assertEquals(listOf("妈"), task.answer)
        assertNull(planner.sentenceUse("妈", mother, examples))
        assertEquals("心□ · настроение", planner.wordUse("情", listOf(card)).single().clue)
        val other = mother.copy(word = "妈妈的家", translation = "дом 妈妈", reading = "妈")
        for (gap in planner.writingSession(listOf(other), emptyMap(), listOf(other), at)
            .filter { it.type == HanziDrillType.WordUse }) {
            assertFalse(gap.clue, gap.subject in gap.clue)
        }
        val rare = card.copy(word = "𠀀𠀀", translation = "вариант 𠀀")
        assertFalse("𠀀" in planner.wordUse("𠀀", listOf(rare)).single().clue)
    }

    @Test fun noPrintedAnswerInAudioOrSavedWordPrompts() {
        val echo = card.copy(example = "用心听，心情会好。", translation = "心情 настроение")
        val tasks = planner.dictation(listOf(echo))
        val cloze = tasks.single { it.type == HanziDrillType.ContextAudio }
        assertEquals(echo.example, cloze.audio)
        assertTrue(tasks.none { "心" in it.clue || "情" in it.clue })
        val saved = planner.writingSession(listOf(echo), mapOf("心" to profile, "情" to profile), listOf(echo), at)
            .single { it.card != null }
        assertNotEquals(WordLevel.Context, saved.wordLevel)
        assertEquals("□□ настроение", saved.hideAnswers(echo.translation))
        val given = saved.copy(given = setOf(0))
        assertEquals("心□ настроение", given.hideAnswers(echo.translation))
    }

    @Test fun delayedChecksStartBeforeWordsAndUseAnotherSentenceInEitherMode() {
        val restored = profile.copy(practice = HanziPracticeHistory.decode(profile.practice.encode()))
        for (mode in HanziPracticeMode.entries) for (days in listOf(1, 7)) {
            val queue = planner.writingSession(listOf(card), mapOf("情" to restored), listOf(card),
                at + days * 24 * hour, sentences = available, mode = mode)
            val task = queue.first()
            assertEquals(HanziDrillType.SentenceUse, task.type)
            assertEquals(days, task.transferDay)
            assertEquals("雨天会影响心□。", task.sentence?.masked)
            assertEquals("Проза", task.sentence?.bookTitle)
            assertNull(task.audio)
            assertNull(task.card)
            assertEquals(1, queue.count { it.card == card })
            assertEquals(1, queue.count { it.transferDay != null })
            assertNull(task.copy(retry = HanziRetry.End).transferDay)
            assertNull(task.copy(modelWasShown = true).transferDay)
            val used = restored.practice.rememberContext(task)
            assertFalse(used.encode().toString().contains(variant))
            assertEquals(used.recentContexts, HanziPracticeHistory.decode(used.encode()).recentContexts)
            assertTrue(planner.daily(mapOf("情" to restored.copy(practice = used)), listOf(card),
                at + days * 24 * hour, sentences = available).none { it.transferDay != null })
        }
    }

    @Test fun checkpointsUseRealTimeAndRequireUnassistedHistoryAndAChangedContext() {
        fun delayed(hours: Int, state: HanziProfile = profile, samples: HanziSentenceExamples = available) =
            planner.daily(mapOf("情" to state), listOf(card), at + hours * hour, sentences = samples)
                .mapNotNull { it.transferDay }.singleOrNull()
        assertNull(delayed(19))
        assertNull(delayed(20)) // The first interval has not elapsed yet.
        assertEquals(1, delayed(20, profile.copy(skills = mapOf(memory to HanziSkillProgress(1, 1, at + 20 * hour)))))
        assertEquals(1, delayed(36))
        assertNull(delayed(37))
        assertNull(delayed(143))
        assertEquals(7, delayed(144))
        assertEquals(7, delayed(192))
        assertNull(delayed(193))
        assertNull(delayed(24, samples = examples))
        assertNull(delayed(24, samples = HanziSentenceExamples(listOf(CardExample(1, card.id, "我心情很好！", "")))))
        assertNull(delayed(24, profile.copy(goal = HanziGoal.Recognize)))
        assertNull(delayed(24, profile.copy(practice = profile.practice.expose(at, null))))
        assertNull(delayed(24, profile.copy(practice = profile.practice.hint(at, null))))
        assertNull(delayed(24, profile.copy(practice = profile.practice.copy(recallBeforeModel = true))))
    }

    @Test fun transferCanUseAnotherSentenceFromTheSameExampleWithoutReusingWholeTranslation() {
        val both = card.copy(example = card.example + variant)
        val task = planner.daily(mapOf("情" to profile), listOf(both), at + 24 * hour).first()
        assertEquals(1, task.transferDay)
        assertEquals(variant, task.sentence?.sentence)
        assertEquals(card.translation, task.sentence?.meaning)
        val saved = HanziDrill(HanziDrillType.SavedWord, "心", card.word.studySigns(), card = both, wordLevel = WordLevel.Context)
        assertEquals(2, HanziPracticeHistory().rememberContext(saved).recentContexts.size)
    }

    @Test fun aPreviousPromptCannotSupplyTheSecondTestAnswer() {
        val states = mapOf("心" to profile, "情" to profile)
        val tasks = planner.daily(states, listOf(card), at + 24 * hour, sentences = available)
        assertEquals(1, tasks.count { it.transferDay != null })
    }

    @Test fun meaningDictationUsesOneGapAndOneHandwrittenAnswerPerSentence() {
        val tasks = planner.meaningDictation("情", listOf(card), available, profile)
        assertEquals(2, tasks.size)
        assertEquals(variant, tasks.first().audio)
        assertEquals("Проза", tasks.first().sentence?.bookTitle)
        for (task in tasks) {
            assertEquals(HanziDrillType.ContextAudio, task.type)
            assertEquals(HanziSkill.Dictation, task.type.skill)
            assertEquals(listOf("情"), task.answer)
            assertEquals(task.sentence?.masked, task.clue)
            assertEquals(1, task.clue.count { it == '□' })
            assertTrue("情" in task.audio!!)
            assertFalse("情" in task.clue)
            assertNull(task.transferDay)
        }
        val states = mapOf("情" to profile, "心" to HanziProfile(goal = HanziGoal.Recognize))
        val auto = planner.daily(states, listOf(card), at + 2 * hour, sentences = available)
        assertTrue(auto.any { it.type == HanziDrillType.ContextAudio && it.sentence != null && it.answer == listOf("情") })
        assertTrue(planner.meaningDictation("心", listOf(card), available, states.getValue("心")).isEmpty())
        assertTrue(planner.meaningDictation("常", emptyList(), examples).isEmpty())
        for (sign in "晴情清睛请請猜".studySigns()) {
            val builtIn = planner.meaningDictation(sign, emptyList(), examples)
            assertTrue(sign, builtIn.isNotEmpty())
            assertTrue(builtIn.all { it.sentence!!.source == null && sign !in it.clue && sign in it.audio!! })
        }
    }

    @Test fun recognitionGoalsAlsoApplyWhenAllPositionsAreGivenInBothModes() {
        val read = HanziProfile(goal = HanziGoal.Recognize)
        val states = mapOf("心" to read, "情" to read)
        for (mode in HanziPracticeMode.entries) {
            assertTrue(planner.writingSession(listOf(card), states, listOf(card), at, mode = mode).isEmpty())
            val mixed = planner.writingSession(listOf(card), mapOf("心" to read), listOf(card), at, mode = mode)
                .single { it.card != null }
            assertEquals(listOf(1), mixed.required)
            assertEquals("情", mixed.subject)
        }
        assertTrue(planner.dictation(listOf(card), states).none { it.type == HanziDrillType.WordAudio })
        val japanese = card.copy(language = "ja", word = "食べる")
        assertTrue(japanese.recognitionOnly(WritingScript.JAPANESE, mapOf("食" to read)))
        assertFalse(japanese.copy(word = "ひらがな").recognitionOnly(WritingScript.JAPANESE, mapOf("食" to read)))
    }

    @Test fun manualMeaningPromptsMixHomophonesAndRespectRecognitionOnly() {
        val both = planner.contrastDictation("晴", emptyList(), examples, emptyMap())
        assertEquals(setOf("晴", "情"), both.map { it.subject }.toSet())
        assertTrue(both.all { it.subject !in it.clue && it.subject in it.audio!! })
        val read = HanziProfile(goal = HanziGoal.Recognize)
        val onlyWeather = planner.contrastDictation("晴", emptyList(), examples, mapOf("情" to read))
        assertEquals(setOf("晴"), onlyWeather.map { it.subject }.toSet())
        assertTrue(planner.contrastDictation("晴", emptyList(), examples, mapOf("晴" to read)).isEmpty())
        for (group in meaningContrasts) for (target in group.studySigns()) {
            val answers = planner.contrastDictation(target, emptyList(), examples, emptyMap())
            assertEquals(group, group.studySigns().toSet(), answers.map { it.subject }.toSet())
        }
    }

    @Test fun bookRoundCanUseLateWordsAndMultiplePhrasesWithoutAddingUnrelatedSamples() {
        val empty = List(130) { card.copy(id = -it.toLong(), example = "", exampleTranslation = "") }
        val read = HanziProfile(goal = HanziGoal.Recognize)
        val states = mapOf("心" to read, "情" to profile)
        val original = planner.meaningRound(empty, examples, states, fromBook = true)
        assertTrue(original.isEmpty())
        val book = planner.meaningRound(empty + card, available, states, fromBook = true, random = Random(3))
        assertEquals(2, book.size)
        assertEquals(variant, book.first().audio)
        assertTrue(book.all { it.vocabulary == card && it.subject == "情" })
        assertEquals(2, book.map { it.audio!!.writingContextId() }.distinct().size)
        val mixed = planner.meaningRound(emptyList(), examples, mapOf("情" to read), fromBook = false)
        assertTrue(mixed.any { it.subject == "晴" })
        assertTrue(mixed.none { it.subject == "情" })
        assertTrue(mixed.size <= 10)
    }

    private companion object {
        val graph = File("src/main/assets/hanzi/components.tsv").useLines { HanziComponents.read(it) }
    }
}
