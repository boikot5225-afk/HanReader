package com.hanreader.app.diary

internal enum class DiaryMistakeKind(val label: String) {
    ARTICLES("Артикли"), TENSE("Времена глагола"), ASPECT("Вид и завершённость действия"),
    AGREEMENT("Согласование"), CASE("Падежи"), PREPOSITIONS("Предлоги"), PARTICLES("Частицы"),
    COUNTERS("Счётные слова"), WORD_ORDER("Порядок слов"), NEGATION("Отрицание"),
    PRONOUNS("Местоимения"), VERB_FORMS("Формы глагола"), WORD_CHOICE("Употребление слов и выражений"),
    SPELLING("Орфография"), PUNCTUATION("Пунктуация");

    companion object {
        fun parse(value: String) = entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
    }
}

internal data class DiaryMistakeSample(val before: String, val after: String)
internal data class DiaryMistakeTrend(val kind: DiaryMistakeKind, val entries: Int, val sample: DiaryMistakeSample)

/** A pattern repeats across different entries, even if the learner later fixed those drafts. */
internal fun diaryMistakeTrends(entries: List<DiaryEntry>): List<DiaryMistakeTrend> = entries
    .distinctBy { it.id }
    .flatMap { it.mistakes.entries }
    .groupBy({ it.key }, { it.value })
    .mapNotNull { (kind, examples) -> examples.takeIf { it.size >= 2 }?.let { DiaryMistakeTrend(kind, it.size, it.first()) } }
    .sortedWith(compareByDescending<DiaryMistakeTrend> { it.entries }.thenBy { it.kind.ordinal })
