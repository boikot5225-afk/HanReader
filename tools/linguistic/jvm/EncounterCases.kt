package com.hanreader.app.reader

import android.content.Context
import com.hanreader.app.en.EnEngine
import com.hanreader.app.es.EsEngine
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.TextOptions
import java.io.File
import kotlinx.coroutines.runBlocking

/** Drive a viewport with a monotonic clock. A new line must wait its own turn. */
internal fun encounterCases(args: Array<String>, expect: (String, Boolean) -> Unit) = runBlocking {
    val window = EncounterWindow()
    val dwell = WORD_ENCOUNTER_DWELL_MS
    val first = WikiVisibleSpan(0, 0, 30)
    val shifted = WikiVisibleSpan(0, 10, 40)
    window.update(listOf(first), 0)
    window.update(listOf(shifted), 500)
    expect("glimpse must not count", window.ready(700).isEmpty())
    expect("partial page cannot count", !sufficientlyVisible(0f, 100f, 50f, 200f))
    expect("slow scroll retains shared line only", window.ready(dwell) == listOf(first.copy(start = 10)))
    expect("newly visible line needs longer", window.nextDelay(dwell) == 500L)
    expect("both lines stable", window.ready(dwell + 500) == listOf(shifted))
    window.update(emptyList(), dwell + 600)
    window.update(listOf(first), dwell + 800)
    expect("leaving interrupts visibility", window.ready(dwell + 900).isEmpty())

    val context = Context(File(args[0]), File(args[1]))
    val source = EncounterSource("book:1", "Synthetic", 1L)
    fun chapter(engine: LanguageModule, text: String): ChapterContent {
        Languages.current = engine.info
        val line = engine.chapter(listOf(text), TextOptions())(text)
        return ChapterContent(0, "", listOf(ReaderBlock.Text(line.text, false, line.tokens)), 0, text.length)
    }
    val en = EnEngine.warmUp(context).await()
    val text = "She took the map and spread it out flat."
    val page = chapter(en, text)
    val full = WikiVisibleSpan(0, 0, text.length)
    val batch = WordHistory.batch(source, page, listOf(full, full), en, now = 100L, adaptive = true)
    val phrase = batch.words.single { it.lemma == "spread out" }
    val pronoun = batch.words.single { it.original == "it" }
    fun tap(value: String): String {
        val start = text.indexOf(value)
        return WordHistory.batch(source, page, listOf(WikiVisibleSpan(0, start, start + value.length)),
            en, now = 200L, selection = true, adaptive = true).words.single().id
    }
    expect("whole expression uses its head", tap("spread it out") == phrase.id)
    expect("particle points to expression", tap("out") == phrase.id)
    expect("object remains independent", tap("it") == pronoun.id && pronoun.id != phrase.id)
    expect("overlapping spans are deduplicated", batch.words.none { it.original == "out" } &&
        batch.words.distinctBy { it.start }.size == batch.words.size)
    val clipped = full.copy(start = phrase.start + 1, end = phrase.end)
    expect("partial word skipped", WordHistory.batch(source, page, listOf(clipped), en, adaptive = true).words.isEmpty())

    val audit = ReadingAudit()
    audit.checkGroup(en, listOf(text, "She took the map and spread it out flat."))
    val report = audit.report().trim().lines()
    val counts = report.first().split('\t').zip(report.last().split('\t')).toMap()
    expect("local reading report contains counters only", report.size == 2 &&
        counts.getValue("particles").toInt() > 0 && counts.getValue("questions").toInt() in 1..5 &&
        counts.values.all { it.toIntOrNull() != null })

    val es = EsEngine.warmUp(context).await()
    val line = "Hablo y hablamos."
    val spanish = chapter(es, line)
    val seen = WordHistory.batch(source, spanish, listOf(full.copy(end = line.length)), es, now = 100L,
        adaptive = true, withoutHint = { _, index -> index == 0 }).words.filter { it.lemma == "hablar" }
    expect("two forms, one lemma, two positions", seen.size == 2 && seen.first().id != seen.last().id)
    expect("hint visibility per position", seen.map { it.firstWithoutHint } == listOf(100L, null))

    val zh = ZhEngine.warmUp(context).await()
    val han = "犹豫"
    val word = WordHistory.batch(source, chapter(zh, han), listOf(full.copy(end = han.length)), zh,
        now = 100L, adaptive = true).words.single()
    expect("Chinese syllable spaces are not phrase delimiters", word.lemma == han)
}
