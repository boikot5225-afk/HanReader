package com.hanreader.app.reader

import com.hanreader.app.en.EnBookContextAuditTest
import com.hanreader.app.epub.TxtBook
import org.junit.Assert.*
import org.junit.Test

class ChapterRecallTest {
    private fun chapter(text: String, shown: String = text) = ChapterContent(
        0, "", listOf(ReaderBlock.Text(text, false, emptyList(), shown)), 0, text.length
    )

    private fun group(text: String, target: String, meaning: String = "ответ"): MeaningGroup {
        val start = text.lastIndexOf(target)
        return MeaningGroup(meaning, "", MeaningSource.CONTEXT, 1, 0, start, start + target.length, text)
    }

    private fun word(name: String, tapped: Boolean = false, phrase: Boolean = false): ReviewWord {
        val item = SummaryItem(name, name, phrase, 2, false, tapped, 0, 0)
        val answer = group(name, name)
        return ReviewWord(item, listOf(answer), recallPrompt(chapter(name), answer))
    }

    @Test fun exactOccurrenceCanBeLaterInTheSameSentence() {
        val text = "I saw a saw."
        val p = recallPrompt(chapter(text), group(text, "saw", "пила"))!!
        assertEquals(8..10, p.focus)
        assertEquals("пила", p.answer)
        assertEquals("saw", p.shown)
    }

    @Test fun japaneseReadingBelongsToTheSelectedFormAndNeverToALongerPhrase() {
        val text = "昨日は雨が降っていた。"
        val tokens = com.hanreader.app.ja.JaEngineTest.engine.tokens(text)
        val token = tokens.single { it.text == "昨日" }
        assertFalse(token.jaReading.isNullOrBlank())
        val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
        val exact = group(text, token.text, "вчера")
        assertEquals(token.jaReading, recallPrompt(chapter, exact)!!.reading)
        assertEquals("", recallPrompt(chapter, group(text, "昨日は雨"))!!.reading)
    }

    @Test fun keepsDisplayedScriptAndPronunciationOfThisMeaning() {
        val text = "看着银行。"
        val shown = "看著銀行。"
        val p = recallPrompt(chapter(text, shown), group(text, "银行", "банк").copy(reading = "yín háng"))!!
        assertEquals("銀行", p.shown)
        assertEquals(shown, p.sentence)
        assertEquals("yín háng", p.reading)
    }

    @Test fun clippingAndRepeatedTextDoNotMoveTheSelectedWord() {
        val line = "  " + "🚪".repeat(96) + " puerta y otra puerta " + "🚪".repeat(96)
        val g = group(line, "puerta")
        val excerpt = ChapterBuilder.sentence(line, g.start, g.end)
        val p = recallPrompt(chapter(line), g.copy(sentence = excerpt))!!
        assertEquals("puerta", p.shown)
        assertEquals(excerpt.lastIndexOf("puerta"), p.focus.first)
        assertEquals(excerpt, p.sentence)
        assertEquals(p.sentence, String(p.sentence.toByteArray()))
    }

    @Test fun mismatchedOrUncertainAnswersDoNotBecomePractice() {
        val line = "A bank. It was closed."
        val g = group(line, "bank")
        val b = chapter(line)
        for (bad in listOf(g.copy(source = MeaningSource.PROPOSED), g.copy(meaning = "   "),
                g.copy(sentence = "It was closed."), g.copy(end = 42), g.copy(start = -1),
                g.copy(start = g.end), g.copy(sentence = "…"), g.copy(block = 77))) {
            assertNull(recallPrompt(b, bad))
        }
        assertNull(recallPrompt(chapter(line, "short"), g))
        assertNull(ChapterRecall.start(listOf(word("unknown").copy(prompt = null)), emptyMap()))
    }

    @Test fun phraseUsesTheChosenPlaceAndManualTranslationFromTheSummary() {
        val engine = EnBookContextAuditTest.engine
        val line = "She took the map and spread it out flat."
        val book = ChapterBuilder.build(TxtBook(line.toByteArray(), "test"), 0, engine)
        val items = ChapterSummary.items(book, engine, null, 3, { _, _ -> false }, { _, _ -> false }, emptySet())
        val phrase = items.single { it.key == "spread out" }
        val place = phrase.places.single()
        val own = mapOf(ContextMeanings.here(1, 0, place.block, line.indexOf("spread")) to "развернуть карту")
        val groups = ChapterMeanings(1, book, engine, own, emptyList())
        val entry = reviewWords(book, listOf(phrase), groups).single()
        val cue = entry.prompt!!
        assertEquals("spread it out", cue.shown)
        assertEquals(MeaningSource.USER, cue.source)
        assertEquals("развернуть карту", cue.answer)
        assertEquals(entry.groups.first().meaning, cue.answer)
        assertEquals(entry.groups.first().sentence, cue.sentence)
    }

    @Test fun strongestMeaningUsesItsOwnSentenceInsteadOfFirstDictionaryOccurrence() {
        val engine = EnBookContextAuditTest.engine
        val line = "He entered the bank. We reached the bank of the river."
        val book = ChapterBuilder.build(TxtBook(line.toByteArray(), "test"), 0, engine)
        val items = ChapterSummary.items(book, engine, null, 3, { _, _ -> false }, { _, _ -> false }, emptySet())
        val bank = items.single { it.key == "bank" }
        val own = mapOf(ContextMeanings.here(1, 0, bank.block, line.lastIndexOf("bank")) to "берег")
        val groups = ChapterMeanings(1, book, engine, own, emptyList())
        val cue = reviewWords(book, listOf(bank), groups).single().prompt!!
        assertEquals("берег", cue.answer)
        assertEquals("We reached the bank of the river.", cue.sentence)
        assertEquals(cue.sentence.lastIndexOf("bank"), cue.focus.first)
    }

    @Test fun aTapSelectsTheExactMeaningAndExampleInTheListAndPractice() {
        val engine = EnBookContextAuditTest.engine
        val text = "He entered the bank. We reached the bank. They sat on the bank."
        val chapter = ChapterBuilder.build(TxtBook(text.toByteArray(), "test"), 0, engine)
        val item = ChapterSummary.items(chapter, engine, null, 3, { _, _ -> false }, { _, _ -> false },
            setOf("bank")).single { it.key == "bank" }
        val block = chapter.blocks[item.block] as ReaderBlock.Text
        val places = item.places
        assertEquals(3, places.size)
        val overrides = places.mapIndexed { i, place ->
            val start = block.tokens[place.token].start
            ContextMeanings.here(1, 0, place.block, start) to if (i == 0) "банк" else "берег"
        }.toMap()
        val meanings = ChapterMeanings(1, chapter, engine, overrides, emptyList())
        fun clicked(start: Int) = reviewWords(chapter, listOf(item), meanings, mapOf("bank" to (item.block to start))).single()
        val first = clicked(text.indexOf("bank"))
        assertEquals("банк", first.prompt!!.answer)
        assertEquals("банк", first.groups.first().meaning)
        val last = clicked(text.lastIndexOf("bank"))
        val cue = requireNotNull(last.prompt)
        assertEquals("берег", cue.answer)
        assertTrue(cue.sentence.contains("They sat"))
        assertEquals(places.last().token, last.item.token)
        assertEquals(2, last.groups.first().count)
        assertEquals("банк", last.groups.last().meaning)
        assertEquals(cue.sentence, last.groups.first().sentence)
        assertNull(clicked(text.indexOf("bank") + 1).prompt)
    }

    @Test fun aTapOnAParticlePractisesTheWholeVerbButNotItsPronoun() {
        val engine = EnBookContextAuditTest.engine
        val text = "She took the map and spread it out flat."
        val chapter = ChapterBuilder.build(TxtBook(text.toByteArray(), "test"), 0, engine)
        val tokens = (chapter.blocks.first() as ReaderBlock.Text).tokens
        val head = historyHeadIndex(tokens, tokens.indexOfFirst { it.text == "out" })
        assertEquals("spread", tokens[head].text)
        val pronoun = tokens.indexOfFirst { it.text == "it" }
        assertEquals(pronoun, historyHeadIndex(tokens, pronoun))
        val items = ChapterSummary.items(chapter, engine, null, 3, { _, _ -> false }, { _, _ -> false }, emptySet())
        val meanings = ChapterMeanings(1, chapter, engine, emptyMap(), emptyList())
        val taps = mapOf("spread out" to (0 to tokens[head].start))
        val session = ChapterRecall.start(reviewWords(chapter, items, meanings, taps), emptyMap())!!
        assertEquals("spread it out", session.current.shown)
    }

    @Test fun aLongChapterCannotCrowdATappedWordOutOfTheSummary() {
        val common = (0..20).map { i ->
            ChapterSummary.Candidate(word("common-$i").item.copy(count = 2000 + i, faded = true), true)
        }
        val rare = ChapterSummary.Candidate(word("rare").item, false)
        val chosen = ChapterSummary.items(common + rare, setOf("rare"))
        assertEquals("rare", chosen.first().key)
        assertTrue(chosen.first().tapped)
    }

    @Test fun prioritizesExplicitRequestsAndOrdersTappedPhrasesAheadOfFrequency() {
        val words = listOf(word("common"), word("two"), word("three"), word("four"), word("saved"),
            word("known"), word("phrase", phrase = true), word("tap", tapped = true), word("tap", tapped = true),
            word("express", tapped = true, phrase = true), word("help"))
        val decisions = mapOf("known" to SummaryDecision.KNOWN, "saved" to SummaryDecision.SAVED,
            "help" to SummaryDecision.NEEDS_HELP)
        var session = ChapterRecall.start(words, decisions)
        val seen = mutableListOf<String>()
        while (session != null) {
            seen += session.current.shown
            session = session.next()
        }
        assertEquals(listOf("help", "express", "tap", "phrase", "common"), seen)
        assertEquals(3, decisions.size)
        assertNull(ChapterRecall.start(listOf(word("known"), word("saved")), decisions))
    }

    @Test fun hiddenAnswersCanBeSkippedAndRetriesAreSpacedOnce() {
        val start = ChapterRecall.start(listOf(word("one"), word("two"), word("three")), emptyMap())!!
        assertFalse(start.revealed)
        assertFalse(start.canRepeat)
        val next = start.reveal().next(repeat = true)!!
        assertEquals("two", next.current.shown)
        val third = next.next(repeat = true)!! // A hidden answer cannot be queued.
        assertEquals("three", third.current.shown)
        assertEquals(3, third.number)
        assertEquals(3, third.total)
        val retry = third.reveal().next(repeat = true)!!
        assertEquals("one", retry.current.shown)
        assertTrue(retry.retry)
        assertEquals(1, retry.number)
        assertEquals(2, retry.total)
        assertFalse(retry.revealed)
        assertFalse(retry.reveal().canRepeat)
        val last = retry.reveal().next(repeat = true)!!
        assertEquals("three", last.current.shown)
        assertTrue(last.last)
        assertNull(last.next())
        assertFalse(start.revealed)
    }

    @Test fun singleWordCanNeverBecomeAnImmediateLoop() {
        val session = ChapterRecall.start(listOf(word("single")), emptyMap())!!
        assertFalse(session.reveal().canRepeat)
        assertNull(session.reveal().next(repeat = true))
        assertNull(session.next())
    }
}
