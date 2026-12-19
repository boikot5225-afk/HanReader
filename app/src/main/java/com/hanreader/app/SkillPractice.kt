package com.hanreader.app

import com.hanreader.app.en.EnglishPractice

/** The prompt and the expected inflected form belong to one particular example. */
internal data class SkillTask(
    val card: WordCard,
    val skill: WordPracticeSkill,
    val sentence: String? = null,
    val gap: String? = null,
    val answer: String = card.word,
    val exampleId: Long = 0,
    val phrase: String? = null,
    val phraseMeaning: String? = null
)

/** Extra tasks have their own clocks. They never consume a new word or move a reading/writing due date. */
internal object SkillPractice {
    val directions = listOf(WordPracticeSkill.Listening, WordPracticeSkill.Reverse, WordPracticeSkill.Cloze, WordPracticeSkill.Collocation)
    const val EVERY = 3
    const val MAX_PER_SESSION = 5
    private const val MINUTE = 60_000L
    private const val DAY = 1440 * MINUTE
    private val days = listOf(1, 3, 7, 14, 30, 60)

    fun interval(history: List<CardAnswer>, grade: RecallGrade): Long {
        val streak = history.takeWhile { it.correct }.size
        return when (grade) {
            RecallGrade.AGAIN -> 10 * MINUTE
            RecallGrade.HELPED -> if (streak == 0) 30 * MINUTE else DAY
            RecallGrade.GOOD -> days[streak.coerceAtMost(days.lastIndex)] * DAY
            RecallGrade.EASY -> days[(streak + 1).coerceAtMost(days.lastIndex)] * DAY
        }
    }

    fun rate(value: String, skill: WordPracticeSkill, grade: RecallGrade, hints: Int, now: Long, exampleId: Long): String {
        val actual = grade.withHints(hints)
        val independent = actual == RecallGrade.GOOD || actual == RecallGrade.EASY
        val results = WordPractice.grade(value, skill, independent)
        return CardHistory.add(results, CardAnswer(now, skill.name, independent, grade = actual,
            hints = hints, exampleId = exampleId))
    }

    private fun cloze(card: WordCard, row: CardExample): SkillTask? {
        val sentence = row.example
        if (sentence.length !in 2..1500) return null
        val prompt = WritingExercise.prompt(sentence, card.word, card.language) ?: return null
        val form = prompt.forms.first()
        // Every occurrence must expect the same answer, including both parts of a split verb.
        if (prompt.forms.any { !it.equals(form, ignoreCase = true) }) return null
        if (card.language.startsWith("es") && !form.equals(card.word, ignoreCase = true)) return null
        val masked = prompt.text
        if (!masked.any(Char::isLetter) || masked.contains(card.word, ignoreCase = true) && card.word.length > 1) return null
        return SkillTask(card, WordPracticeSkill.Cloze, sentence, masked, form, row.id)
    }

    fun task(card: WordCard, skill: WordPracticeSkill, examples: List<CardExample>, lastId: Long = 0): SkillTask? {
        if (card.word.isBlank() || card.translation.isBlank()) return null
        if (skill == WordPracticeSkill.Reverse &&
            (card.language.startsWith("en") && ' ' in card.word && card.translation.contains(card.word, ignoreCase = true) ||
                WritingExercise.occurrences(card.translation, card.word, card.language).isNotEmpty()))
            return null
        if (skill == WordPracticeSkill.Collocation) return EnglishPractice.task(card, examples)
        val reverse = skill == WordPracticeSkill.Reverse && card.language.startsWith("en")
        if (!reverse && skill != WordPracticeSkill.Cloze) return SkillTask(card, skill)
        val rows = examples.filter { it.cardId == card.id }.ifEmpty {
            listOf(CardExample(cardId = card.id, example = card.example, exampleTranslation = card.exampleTranslation))
        }
        val start = rows.indexOfFirst { it.id == lastId } + 1
        for (i in rows.indices) cloze(card, rows[(start + i) % rows.size])?.let {
            return if (reverse) it.copy(skill = skill, answer = card.word) else it
        }
        return if (reverse) SkillTask(card, skill) else null
    }

    fun manualQueue(cards: List<WordCard>, examples: List<CardExample>, skill: WordPracticeSkill): LongArray {
        val byCard = examples.groupBy { it.cardId }
        fun pick(pool: List<WordCard>): List<Long> {
            val ranked = pool.shuffled().map { card ->
                val weak = (skill == WordPracticeSkill.Collocation || skill == WordPracticeSkill.Pronunciation) &&
                    CardHistory.read(card.practiceResults).firstOrNull { it.skill == skill.name }?.correct == false
                card to if (weak) -1 else (WordPractice.read(card.practiceResults)[skill]?.attempts ?: 0)
            }.sortedBy { it.second }
            return ranked.asSequence().map { it.first }
                .filter { skill !in directions || task(it, skill, byCard[it.id].orEmpty()) != null }
                .distinctBy { it.word to if (skill == WordPracticeSkill.Pronunciation) it.reading else "" }
                .take(5).map { it.id }.toList()
        }
        val (introduced, fresh) = cards.partition { it.introducedAt != 0L }
        if (skill == WordPracticeSkill.Pronunciation) {
            // Always include unintroduced cards once earlier words have been practised.
            return pick(cards).toLongArray()
        }
        return pick(introduced).ifEmpty { pick(fresh) }.toLongArray()
    }

    private data class Option(val card: WordCard, val skill: WordPracticeSkill, val exampleId: Long, val weak: Boolean, val attempts: Int, val last: Long, val tie: Int)

    /** Choose one task for a gap between regular reviews. Weak skills get priority only once due. */
    fun choose(cards: List<WordCard>, examples: List<CardExample>, exclude: Set<String>, now: Long,
        audioReady: Boolean, turn: Int): SkillTask? {
        val byId = examples.groupBy { it.cardId }
        val options = sequence {
            for (card in cards) {
                if (card.word in exclude || card.introducedAt == 0L || card.successfulReviews < 2 ||
                    card.nextReviewAt <= now || card.word.length > 64) continue
                val history = CardHistory.read(card.practiceResults)
                if (history.any { it.skill != WordPracticeSkill.DelayedPronunciation.name && now - it.time in 0 until 10 * MINUTE }) continue
                val recognition = history.firstOrNull { it.skill == ReviewMode.RECOGNITION.name }
                if (recognition?.correct == false) continue
                val counts = WordPractice.read(card.practiceResults)
                val modes = if (card.language.startsWith("en")) directions else directions.dropLast(1)
                for ((index, skill) in modes.withIndex()) {
                    if (skill == WordPracticeSkill.Listening && !audioReady) continue
                    val rows = history.filter { it.skill == skill.name }
                    val last = rows.firstOrNull()
                    // Productive prompts are opt-in through manual practice or earned by reliable reading.
                    if (skill != WordPracticeSkill.Listening && card.successfulReviews < 3 && last == null) continue
                    if (last != null) {
                        val grade = last.grade ?: if (last.correct) RecallGrade.GOOD else RecallGrade.AGAIN
                        val base = interval(rows.drop(1), grade)
                        val gap = if (base < DAY) base else CardLearning.calibratedDays(
                            (base / DAY).toInt(), rows.drop(1), last.time) * DAY
                        if (now - last.time < gap) continue
                    }
                    yield(Option(card, skill, last?.exampleId ?: 0, last?.correct == false,
                        counts[skill]?.attempts ?: 0, last?.time ?: 0L, Math.floorMod(index - turn, modes.size)))
                }
            }
        }
        return options.sortedWith(compareByDescending<Option> { it.weak }.thenBy { it.attempts }
            .thenBy { it.last }.thenBy { it.tie }.thenBy { it.card.id })
            .firstNotNullOfOrNull { task(it.card, it.skill, byId[it.card.id].orEmpty(), it.exampleId) }
    }
}
