package com.hanreader.app.reader

import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.TextOptions
import java.io.File

/** The report contains counters only. The source and the selected sentences stay local. */
internal class ReadingAudit {
    private var blocks = 0
    private var groups = 0
    private var entries = 0
    private var available = 0
    private var changedAnswer = 0
    private var changedExample = 0
    private var particles = 0
    private var questions = 0
    private var retries = 0

    fun checkGroup(engine: LanguageModule, lines: List<String>) {
        val prepare = engine.chapter(lines, TextOptions())
        val paragraphs = lines.map { line ->
            val parsed = prepare(line)
            ReaderBlock.Text(parsed.text, false, parsed.tokens, parsed.shown)
        }
        val chapter = ChapterContent(groups++, "", paragraphs, 0, lines.sumOf { it.length })
        blocks += lines.size
        val items = ChapterSummary.items(chapter, engine, null, 3, { _, _ -> false },
            { word, _ -> engine.isName(word) }, emptySet())
        val meanings = ChapterMeanings(1L, chapter, engine, emptyMap(), emptyList())
        val original = reviewWords(chapter, items, meanings)
        // Tap the last occurrence. For an expression start from its final token, as a reader might.
        val taps = items.associate { item ->
            val place = item.places.last()
            val tokens = paragraphs[place.block].tokens
            val tail = if (item.phrase) tokens.binarySearchBy(place.end) { it.end } else place.token
            check(tail >= place.token) { "Missing expression boundary in group $groups" }
            if (tail != place.token) particles++
            val head = historyHeadIndex(tokens, tail)
            check(head == place.token) { "Unresolved expression in group $groups" }
            item.key to (place.block to tokens[head].start)
        }
        val selected = reviewWords(chapter, items, meanings, taps)
        check(selected.size == items.size && original.size == items.size)
        entries += selected.size
        for ((i, word) in selected.withIndex()) {
            val place = items[i].places.last()
            val block = paragraphs[place.block]
            val token = block.tokens[place.token]
            val expected = meanings.at(place.block, token, place.end)
            if (expected.meaning.isBlank() || expected.source == MeaningSource.PROPOSED) {
                check(word.prompt == null)
                continue
            }
            val prompt = checkNotNull(word.prompt) { "Missing practice example in group $groups" }
            val sentence = ChapterBuilder.sentence(block.text, token.start, place.end, engine.info.sentenceEnd)
            val first = word.groups.first()
            check(word.item.block == place.block && word.item.token == place.token &&
                prompt.answer == expected.meaning.trim() && prompt.sentence == sentence &&
                prompt.shown == block.shown.substring(token.start, place.end) &&
                first.sentence == sentence && first.meaning == prompt.answer) {
                "Practice does not match selection in group $groups at entry $i"
            }
            available++
            if (original[i].prompt?.answer != prompt.answer) changedAnswer++
            if (original[i].prompt?.sentence != prompt.sentence) changedExample++
        }
        val stale = taps.mapValues { (_, at) -> at.first to -1 }
        check(reviewWords(chapter, items, meanings, stale).none { it.prompt != null })
        var session = ChapterRecall.start(selected, emptyMap()) ?: return
        val originals = mutableSetOf<RecallPrompt>()
        val repeated = mutableSetOf<RecallPrompt>()
        while (true) {
            check(!session.revealed)
            if (session.retry) {
                check(session.current in originals && repeated.add(session.current))
                retries++
            } else {
                check(originals.add(session.current) && originals.size <= 5)
                questions++
            }
            session = session.reveal().next(repeat = true) ?: break
        }
    }

    fun report(): String = "blocks\tgroups\tentries\tavailable\tchanged_answer\tchanged_example\tparticles\tquestions\tretries\n" +
        listOf(blocks, groups, entries, available, changedAnswer, changedExample, particles, questions, retries)
            .joinToString("\t", postfix = "\n")
}

internal fun auditReading(engine: LanguageModule, source: File, target: File) {
    val audit = ReadingAudit()
    source.useLines { lines ->
        lines.mapIndexed { index, line ->
            require(line.indexOf('\t') > 0) { "Expected section and text at line ${index + 1}" }
            line.substringAfter('\t')
        }.chunked(64).forEach { audit.checkGroup(engine, it) }
    }
    target.writeText(audit.report())
}
