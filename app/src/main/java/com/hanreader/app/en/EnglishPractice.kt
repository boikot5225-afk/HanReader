package com.hanreader.app.en

import com.hanreader.app.*
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.TokenKind

/** One gap in a saved expression. The reader provides the lemma and the original token offsets. */
internal object EnglishPractice {
    private val particles = setOf("in", "out", "up", "on", "off", "down", "to", "at", "for", "into",
        "about", "with", "of", "from", "after", "over", "through", "by", "away", "back", "against")
    private val articles = setOf("a", "an", "the")
    private val word = Regex("[a-zA-Z]+(?:['’-][a-zA-Z]+)*")
    private val blanks = Regex("[ \\t]+")
    private val glosses = mapOf(
        "take into account" to "принимать во внимание",
        "on account of" to "по причине",
        "account for" to "объяснять, составлять долю",
        "give an account of" to "описывать, излагать",
        "look forward to" to "с нетерпением ждать",
        "depend on" to "зависеть от",
        "rely on" to "полагаться на",
        "interested in" to "заинтересованный в",
        "responsible for" to "ответственный за",
        "afraid of" to "бояться",
        "pay attention to" to "обращать внимание на",
        "take care of" to "заботиться о",
        "make a decision" to "принимать решение",
        "make a mistake" to "допустить ошибку"
    )
    private val forms = mapOf("took" to "take", "taken" to "take", "takes" to "take", "taking" to "take",
        "gave" to "give", "given" to "give", "gives" to "give", "giving" to "give", "paid" to "pay",
        "made" to "make", "makes" to "make", "making" to "make", "accounts" to "account",
        "accounted" to "account", "accounting" to "account", "depends" to "depend", "depended" to "depend",
        "relies" to "rely", "relied" to "rely", "looking" to "look", "looked" to "look")
    private data class Frame(val lemma: String, val spans: List<IntRange>, val meaning: String?)

    private fun frames(text: String, key: String, engine: EnEngine?): List<Frame> = buildList {
        // Explicitly saved phrases and common frames missing from the local dictionary.
        val tokens = word.findAll(text).toList()
        val patterns = glosses.keys.filter { key == it || key in it.split(' ') }.toMutableSet()
        // A surface match would also accept "run out of the building" for a card
        // about depleted supplies. Require the engine's object check for this frame.
        if (' ' in key && key != "run out of" && key != "run out") patterns += key
        for (pattern in patterns) {
            val pieces = pattern.split(' ')
            if (pieces.size !in 2..6 || pieces.any { !word.matches(it) }) continue
            for (window in tokens.windowed(pieces.size)) {
                if (window.indices.any { i ->
                    val token = EnForms.key(window[i].value)
                    token != pieces[i] && !(i == 0 && forms[token] == pieces[i])
                }) continue
                if (window.zipWithNext().any { (a,b) -> !blanks.matches(text.substring(a.range.last + 1, b.range.first)) }) continue
                add(Frame(pattern, window.map { it.range }, glosses[pattern]))
            }
        }
        if (engine == null) return@buildList
        val parsed = engine.chapter(listOf(text), TextOptions())(text).tokens
        for ((i, token) in parsed.withIndex()) {
            val lemma = token.phraseLemma?.let(EnForms::key) ?: continue
            if (' ' !in token.pinyin || token.kind != TokenKind.HAN || ' ' !in lemma) continue
            val pieces = lemma.split(' ')
            if (key != lemma && key !in pieces && key != EnForms.key(token.text)) continue
            val range = engine.phraseAt(parsed, text, i)?.takeIf { it.first == i } ?: continue
            // In "look it up" the pronoun remains visible and is never a practice target.
            val spans = range.map { parsed[it] }.filter { it.phraseLemma == token.phraseLemma }
                .map { it.start until it.end }
            if (spans.size != pieces.size) continue
            val entry = engine.cardAnalyses(parsed, text, i, i).firstOrNull()?.entry
            add(Frame(lemma, spans, glosses[lemma] ?: entry?.contextMeaning ?: entry?.ru?.firstOrNull()
                ?: entry?.en?.firstOrNull()))
        }
    }

    fun task(card: WordCard, examples: List<CardExample>, engine: EnEngine? = EnEngine.ready()): SkillTask? {
        if (!card.language.startsWith("en")) return null
        val key = EnForms.key(card.word).replace(blanks, " ")
        if (key in articles || key in particles) return null
        val history = CardHistory.read(card.practiceResults).filter { it.skill == WordPracticeSkill.Collocation.name }
        val last = history.firstOrNull()
        val rows = (examples.filter { it.cardId == card.id } +
            CardExample(cardId = card.id, example = card.example, exampleTranslation = card.exampleTranslation))
            .distinctBy { it.example }.filter { it.example.length in 3..480 && "____" !in it.example }
        val previous = rows.indexOfFirst { it.id == last?.exampleId }
        val start = if (previous < 0) 0 else if (last?.correct == true) previous + 1 else previous
        for (offset in rows.indices) {
            val row = rows[(start + offset) % rows.size]
            val text = row.example
            val frame = frames(text, key, engine).maxByOrNull { it.spans.size } ?: continue
            val options = frame.spans.filter { EnForms.key(text.substring(it)) !in articles }
                .sortedByDescending { EnForms.key(text.substring(it)) in particles }
            if (options.isEmpty()) continue
            val successes = history.count { it.exampleId == row.id && it.correct }
            val range = options[successes % options.size]
            val answer = text.substring(range)
            val meaning = if (key == frame.lemma) card.translation else frame.meaning.orEmpty()
            return SkillTask(card, WordPracticeSkill.Collocation, text, text.replaceRange(range, "____"),
                answer, row.id, frame.lemma, meaning)
        }
        return null
    }

    fun hints(task: SkillTask): List<String> = buildList {
        val answer = task.answer
        val meaning = task.phraseMeaning ?: task.card.translation
        if (task.skill == WordPracticeSkill.Reverse) task.gap?.let { add(it) }
        else if (meaning.isNotBlank() && !meaning.contains(answer, ignoreCase = true)) add(meaning)
        for (level in listOf(1, 2, 4)) {
            val hint = partialGloss(answer, level)
            if (hint.contains('•') && hint !in this) add(hint)
        }
    }.take(CardLearning.MAX_HINTS)
}
