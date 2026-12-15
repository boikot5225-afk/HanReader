package com.hanreader.app

/** The prompt and the expected inflected form belong to one particular example. */
internal data class SkillTask(
    val card: WordCard,
    val skill: WordPracticeSkill,
    val sentence: String? = null,
    val gap: String? = null,
    val answer: String = card.word,
    val exampleId: Long = 0
)

/** Extra tasks have their own clocks. They never consume a new word or move a reading/writing due date. */
internal object SkillPractice {
    val directions = listOf(WordPracticeSkill.Listening, WordPracticeSkill.Reverse, WordPracticeSkill.Cloze)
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
        val ranges = WritingExercise.occurrences(sentence, card.word, card.language)
        if (ranges.isEmpty() || ranges.zipWithNext().any { (a, b) -> a.last >= b.first }) return null
        val form = sentence.substring(ranges.first())
        // A single answer should fit every gap. Do not group unrelated Spanish stem matches.
        if (ranges.any { !sentence.substring(it).equals(form, ignoreCase = true) }) return null
        if (card.language.startsWith("es") && !form.equals(card.word, ignoreCase = true)) return null
        val masked = WritingExercise.cloze(sentence, card.word, card.language) ?: return null
        if (!masked.any(Char::isLetter) || masked.contains(card.word, ignoreCase = true) && card.word.length > 1) return null
        return SkillTask(card, WordPracticeSkill.Cloze, sentence, masked, form, row.id)
    }

    fun task(card: WordCard, skill: WordPracticeSkill, examples: List<CardExample>, lastId: Long = 0): SkillTask? {
        if (card.word.isBlank() || card.translation.isBlank()) return null
        if (skill == WordPracticeSkill.Reverse && WritingExercise.occurrences(card.translation, card.word, card.language).isNotEmpty())
            return null
        if (skill != WordPracticeSkill.Cloze) return SkillTask(card, skill)
        val rows = examples.filter { it.cardId == card.id }.ifEmpty {
            listOf(CardExample(cardId = card.id, example = card.example, exampleTranslation = card.exampleTranslation))
        }
        val start = rows.indexOfFirst { it.id == lastId } + 1
        for (i in rows.indices) cloze(card, rows[(start + i) % rows.size])?.let { return it }
        return null
    }

    fun manualQueue(cards: List<WordCard>, examples: List<CardExample>, skill: WordPracticeSkill): LongArray {
        val byCard = examples.groupBy { it.cardId }
        val valid = cards.filter { skill !in directions || task(it, skill, byCard[it.id].orEmpty()) != null }
        return valid.filter { it.introducedAt != 0L }.ifEmpty { valid }.shuffled()
            .map { it to (WordPractice.read(it.practiceResults)[skill]?.attempts ?: 0) }
            .sortedBy { it.second }.distinctBy { it.first.word }.take(5).map { it.first.id }.toLongArray()
    }

    private data class Option(val task: SkillTask, val weak: Boolean, val attempts: Int, val last: Long, val tie: Int)

    /** Choose one task for a gap between regular reviews. Weak skills get priority only once due. */
    fun choose(cards: List<WordCard>, examples: List<CardExample>, exclude: Set<String>, now: Long,
        audioReady: Boolean, turn: Int): SkillTask? {
        val byId = examples.groupBy { it.cardId }
        val options = sequence {
            for (card in cards) {
                if (card.word in exclude || card.introducedAt == 0L || card.successfulReviews < 2 ||
                    card.nextReviewAt <= now || card.word.length > 64) continue
                val history = CardHistory.read(card.practiceResults)
                if (history.any { now - it.time in 0 until 10 * MINUTE }) continue
                val recognition = history.firstOrNull { it.skill == ReviewMode.RECOGNITION.name }
                if (recognition?.correct == false) continue
                val counts = WordPractice.read(card.practiceResults)
                for ((index, skill) in directions.withIndex()) {
                    if (skill == WordPracticeSkill.Listening && !audioReady) continue
                    val rows = history.filter { it.skill == skill.name }
                    val last = rows.firstOrNull()
                    // Productive prompts are opt-in through manual practice or earned by reliable reading.
                    if (skill != WordPracticeSkill.Listening && card.successfulReviews < 3 && last == null) continue
                    if (last != null) {
                        val grade = last.grade ?: if (last.correct) RecallGrade.GOOD else RecallGrade.AGAIN
                        if (now - last.time < interval(rows.drop(1), grade)) continue
                    }
                    val next = task(card, skill, byId[card.id].orEmpty(), last?.exampleId ?: 0) ?: continue
                    yield(Option(next, last?.correct == false, counts[skill]?.attempts ?: 0,
                        last?.time ?: 0L, Math.floorMod(index - turn, directions.size)))
                }
            }
        }
        return options.minWithOrNull(compareByDescending<Option> { it.weak }.thenBy { it.attempts }
            .thenBy { it.last }.thenBy { it.tie }.thenBy { it.task.card.id })?.task
    }
}
