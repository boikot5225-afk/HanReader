package com.hanreader.app.reader

import com.hanreader.app.CardAnswer
import com.hanreader.app.CardHistory
import com.hanreader.app.CardLearning
import com.hanreader.app.RecallGrade
import com.hanreader.app.ReviewMode
import com.hanreader.app.WordCard
import com.hanreader.app.WordPracticeSkill
import com.hanreader.app.zh.TokenKind
import java.time.LocalDate
import java.time.ZoneId

/** Exercise the app's policy with synthetic observations and real card grading/serialization. */
fun main(args: Array<String>) {
    var cases = 0
    fun expect(label: String, condition: Boolean) {
        check(condition) { "Adaptive reading regression: $label" }
        cases++
    }

    val word = "行"
    val token = RToken(word, "xíng", TokenKind.HAN, 0, 1, true)
    val fresh = WordFamiliarity(word, 0, 0, 0, 0)
    val familiar = WordFamiliarity(word, 12, 0, 4, 2)
    fun hidden(row: WordFamiliarity?) = (1..8).filter { adaptiveHide(row, it, false, false) }
    expect("no history", hidden(null).isEmpty())
    expect("fresh word gets help", !adaptiveHide(fresh, 1, false, false))
    expect("trials are reversible", hidden(fresh) == listOf(4, 8))
    expect("familiar words still receive feedback", hidden(familiar).size in 1..7)
    expect("positions across days matter", hidden(familiar.copy(unassistedDays = 1)).size < hidden(familiar).size)
    expect("frequent dictionary use", hidden(familiar.copy(lookups = 7)).isEmpty())
    expect("asking for help overrides mastery", !adaptiveHide(familiar, 1, true, true))

    val base = WordCard(language = "zh-CN", word = word, reading = token.pinyin, translation = "идти",
        example = "", exampleTranslation = "")
    val day = LocalDate.of(2025, 1, 2).atTime(12, 0).atZone(ZoneId.systemDefault())
    val first = day.toInstant().toEpochMilli()
    val second = day.plusDays(1).toInstant().toEpochMilli()
    fun WordCard.answer(time: Long, grade: RecallGrade = RecallGrade.GOOD, hints: Int = 0) =
        CardLearning.rate(this, CardLearning.plan(this, grade, hints, time), time, 0)
    fun WordCard.signals() = adaptiveCardSignals(listOf(this))
    val once = base.answer(first)
    val twice = once.answer(second)
    expect("unseen card", base.signals() == AdaptiveCardSignals())
    expect("one review cannot prove mastery", once.signals().meaning != true)
    expect("same-day repetition", once.answer(first + 1000).signals().meaning != true)
    expect("independent recognition on two dates", twice.signals() == AdaptiveCardSignals(meaning = true))
    expect("assisted success", twice.answer(second + 1000, hints = 1).signals().meaning == false)
    expect("lapse", twice.answer(second + 1000, RecallGrade.AGAIN).signals().meaning == false)
    expect("writing independent of recognition",
        CardHistory.rate(twice, false, second + 1000, ReviewMode.WRITING).signals() == twice.signals())
    val spoken = listOf(first, second).fold(base) { card, at ->
        card.copy(practiceResults = CardHistory.add(card.practiceResults,
            CardAnswer(at, WordPracticeSkill.Pronunciation.name, true)))
    }
    expect("pronunciation independent of meaning", spoken.signals() == AdaptiveCardSignals(pronunciation = true))
    expect("other sense", protectAdaptiveSense(token, listOf(twice), "ряд"))
    expect("same sense", !protectAdaptiveSense(token, listOf(twice), "идти"))
    expect("corrupt card history", base.copy(practiceResults = "broken").signals() == AdaptiveCardSignals())
    expect("another answer today preserves yesterday", twice.answer(second + 1000).signals().meaning == true)
    val miss = twice.answer(second + 1000, RecallGrade.AGAIN)
    expect("recovery needs a new day", miss.answer(second + 2000).answer(second + 3000).signals().meaning != true)

    val other = base.copy(reading = "háng", translation = "ряд")
    val cards = listOf(twice, other)
    expect("matching reading", adaptiveCardsForSense(token, cards, "идти", "zh-CN") == listOf(twice))
    expect("wrong language", adaptiveCardsForSense(token, cards, "идти", "ja-JP").isEmpty())
    expect("different reading", protectAdaptiveSense(token.copy(pinyin = "háng"), listOf(twice), "идти"))
    val sameSound = listOf(twice, base.copy(translation = "можно"))
    expect("ambiguous reading", adaptiveCardsForSense(token, sameSound, "идти", "zh-CN") == sameSound)
    val local = token.copy(contextMeaning = "идти")
    expect("explicit sense disambiguates", adaptiveCardsForSense(local, sameSound, "идти", "zh-CN") == listOf(twice))

    fun decide(cards: List<WordCard>, encounters: Long, pinned: Boolean = false, help: Boolean = false,
               revisiting: Boolean = false) =
        decideAdaptive(local, "идти", cards, adaptiveCardSignals(cards),
            Exposure(fresh.copy(encounters = encounters), 1, previouslySeen = revisiting),
            pinned, help, known = true, marked = false, knownReading = false, scoped = true)
    expect("new meaning retains help", !decide(emptyList(), 0).hide)
    expect("registered same-sense trial", decide(emptyList(), 3).hide)
    expect("a revisit cannot create a new trial", !decide(emptyList(), 3, revisiting = true).hide)
    expect("explicit pin", !decide(listOf(twice), 3, pinned = true).hide)
    expect("lookup overrides card", !decide(listOf(twice), 3, help = true).hide)
    expect("hide meaning only", decide(listOf(twice), 3) == AdaptiveDecision(true, false))
    expect("hide reading only", decide(listOf(spoken), 0) == AdaptiveDecision(false, true))

    val japanese = token.copy(text = "生", pinyin = "生", jaReading = "なま")
    val raw = base.copy(language = "ja-JP", word = "生", reading = "なま", translation = "сырой")
    expect("Japanese uses kana", compatibleReading(japanese, raw))
    expect("do not merge distinct furigana", !compatibleReading(japanese, raw.copy(reading = "せい")))

    encounterCases(args, ::expect)
    dictionaryCases(::expect)
    practiceCases(::expect)
    println("Passed $cases adaptive reading cases")
}
