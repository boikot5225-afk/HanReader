package com.hanreader.app.reader

/** Actions taken explicitly in the summary. Practice never produces any of these decisions. */
internal enum class SummaryDecision(val label: String) {
    KNOWN("Знаю"), NEEDS_HELP("Не знаю"), SAVED("Карточка создана"), EXISTING("Пример в существующей карточке")
}

/** The summary and the optional practice share the same answers for this chapter. */
internal data class ReviewWord(val item: SummaryItem, val groups: List<MeaningGroup>, val prompt: RecallPrompt?)

internal fun reviewWords(
    chapter: ChapterContent,
    items: List<SummaryItem>,
    meanings: ChapterMeanings?,
    tappedAt: Map<String, Pair<Int, Int>> = emptyMap()
): List<ReviewWord> = items.mapNotNull { item ->
    val block = chapter.blocks.getOrNull(item.block) as? ReaderBlock.Text ?: return@mapNotNull null
    val token = block.tokens.getOrNull(item.token) ?: return@mapNotNull null
    val places = item.places.ifEmpty { listOf(Place(item.block, item.token, token.start + item.shown.length)) }
    val groups = meanings?.groups(places).orEmpty()
    // Tapped words can be polysemous. A grouped result may represent a different sense or
    // a different example of the same sense. A stale coordinate must not silently switch examples.
    val tap = tappedAt[item.key]
    if (tap == null) return@mapNotNull ReviewWord(item, groups, groups.firstOrNull()?.let { recallPrompt(chapter, it) })
    val tappedBlock = chapter.blocks.getOrNull(tap.first) as? ReaderBlock.Text
    val exact = places.singleOrNull {
        it.block == tap.first && tappedBlock?.tokens?.getOrNull(it.token)?.start == tap.second
    } ?: return@mapNotNull ReviewWord(item, groups, null)
    val focus = meanings?.groups(listOf(exact))?.singleOrNull()
        ?: return@mapNotNull ReviewWord(item, groups, null)
    val prompt = recallPrompt(chapter, focus) ?: return@mapNotNull ReviewWord(item, groups, null)
    // Keep the full list and frequency, but use this example in the expanded row and on save too.
    val same = groups.firstOrNull { it.reading == focus.reading && it.meaning.lowercase() == focus.meaning.lowercase() }
        ?: return@mapNotNull ReviewWord(item, groups, null)
    val ordered = listOf(focus.copy(count = same.count)) + (groups - same)
    val selected = item.copy(shown = prompt.shown, tapped = true, block = exact.block, token = exact.token)
    ReviewWord(selected, ordered, prompt)
}

/** One exact occurrence. Showing another sense or reading would change the question. */
internal data class RecallPrompt(
    val sentence: String,
    val focus: IntRange,
    val answer: String,
    val reading: String,
    val source: MeaningSource
) {
    val shown get() = sentence.substring(focus)
}

internal fun recallPrompt(chapter: ChapterContent, group: MeaningGroup): RecallPrompt? {
    if (group.source == MeaningSource.PROPOSED || group.meaning.isBlank()) return null
    val block = chapter.blocks.getOrNull(group.block) as? ReaderBlock.Text ?: return null
    if (block.heading || group.start < 0 || group.end <= group.start || group.end > block.text.length ||
        block.shown.length != block.text.length) return null
    // ChapterBuilder may clip either edge and insert an ellipsis. Locate the sentence *covering*
    // this occurrence before switching to the displayed script, even for "I saw a saw".
    val quote = group.sentence.trim('…')
    if (quote.isBlank()) return null
    val at = block.text.indexOf(quote, maxOf(0, group.end - quote.length))
    if (at !in 0..group.start || at + quote.length < group.end) return null
    val prefix = group.sentence.indexOf(quote)
    val shown = group.sentence.replaceRange(prefix, prefix + quote.length, block.shown.substring(at, at + quote.length))
    val focus = (prefix + group.start - at) until (prefix + group.end - at)
    // Japanese stores the reading of the inflected form on the token. Never put
    // a dictionary key or the reading of just the first token over a whole phrase.
    val reading = group.reading.ifBlank {
        val token = block.tokens.getOrNull(block.tokens.binarySearchBy(group.start) { it.start })
        token?.takeIf { it.end == group.end }?.jaReading.orEmpty()
    }
    return RecallPrompt(shown, focus, group.meaning, reading, group.source)
}

/**
 * In-memory only. Revealing or skipping never changes cards or the reader's known words.
 * Delay a requested retry until after another prompt, once at most per original question.
 */
internal class ChapterRecall private constructor(
    private val queue: List<RecallPrompt>,
    private val originals: Int = queue.size,
    private val position: Int = 0,
    val revealed: Boolean = false
) {
    val current get() = queue[position]
    val retry get() = position >= originals
    val number get() = position + 1 - if (retry) originals else 0
    val total get() = if (retry) queue.size - originals else originals
    val last get() = position == queue.lastIndex
    val canRepeat get() = revealed && !retry && !last

    fun reveal() = ChapterRecall(queue, originals, position, revealed = true)

    fun next(repeat: Boolean = false): ChapterRecall? {
        if (last) return null
        val pending = if (repeat && canRepeat) queue + current else queue
        return ChapterRecall(pending, originals, position + 1)
    }

    companion object {
        private const val LIMIT = 5

        fun start(words: List<ReviewWord>, decisions: Map<String, SummaryDecision>): ChapterRecall? {
            val prompts = words.filter {
                it.prompt != null && decisions[it.item.key].let { d -> d == null || d == SummaryDecision.NEEDS_HELP }
            }.sortedWith(
                compareByDescending<ReviewWord> { decisions[it.item.key] == SummaryDecision.NEEDS_HELP }
                    .thenByDescending { it.item.tapped }
                    .thenByDescending { it.item.phrase }
                    .thenByDescending { it.prompt?.source?.contextual == true }
            ).distinctBy { it.item.key }.take(LIMIT).mapNotNull { it.prompt }
            return if (prompts.isEmpty()) null else ChapterRecall(prompts)
        }
    }
}
