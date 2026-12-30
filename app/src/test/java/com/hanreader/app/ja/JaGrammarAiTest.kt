package com.hanreader.app.ja

import com.atilika.kuromoji.ipadic.Tokenizer
import com.hanreader.app.ai.AiContext
import com.hanreader.app.reader.ChapterContent
import com.hanreader.app.reader.ReaderBlock
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Constructions cost nothing: no paid question about them, and the answers already paid for stay valid. */
class JaGrammarAiTest {
    private val before = JaEngine(JaDictionary.read(File("src/main/assets/ja/dict.tsv").inputStream(), File("src/main/assets/ja/jlpt.tsv").inputStream(),
        File("src/main/assets/ja/hints.tsv").inputStream()), Tokenizer())
    private val text = "先生に話すことができなかったので、早く帰ったほうがいいと思う。食べたばかりなのに、また食べなければならない。"

    private fun fragment(engine: JaEngine, range: IntRange? = null, nested: Boolean = false) = AiContext.build(7, ChapterContent(0, "",
        listOf(ReaderBlock.Text(text, false, engine.tokens(text))), 0, text.length), 0, "c.xhtml", engine, emptyMap(), "ANY",
        range = range, includeMissing = true, includeNested = nested)!!

    @Test fun theAnswersPaidForStayValidAndConstructionsAreNotAsked() {
        val old = fragment(before)
        val new = fragment(JaEngineTest.engine)
        assertEquals(old.contextHash, new.contextHash)
        val oldKeys = old.terms.associate { it.id to old.key(it, "deepseek-flash") }
        for (term in new.terms) assertEquals(term.original, oldKeys[term.id], new.key(term, "deepseek-flash"))
        assertTrue(new.terms.size < old.terms.size)
        val asked = new.terms.map { it.original }
        assertTrue("$asked", asked.containsAll(listOf("先生", "話す", "帰った", "食べた", "食べなければならない")))
        assertTrue("$asked", asked.none { "こと" in it || it == "ほうがいい" || it == "ので" || it == "ばかり" })
    }

    @Test fun theReaderMayStillAskAboutOne() {
        val token = JaEngineTest.engine.tokens(text).first { it.text == "ほうがいい" }
        assertEquals("ほうがいい", fragment(JaEngineTest.engine, token.start until token.end).terms.single().original)
        // The stored answer is found again among the nested terms.
        assertTrue(fragment(JaEngineTest.engine, nested = true).terms.any { it.original == "ほうがいい" })
    }

    /** 海へ 行った used to be 行う: the answer paid for then is found under 行く too, also below the furigana of the book. */
    @Test fun theAnswerAboutWentStaysValid() {
        val engine = JaEngineTest.engine
        val went = "私は、 北の 海へ 行った ことが ありません。"
        fun key(tokens: List<com.hanreader.app.reader.RToken>): Pair<String, String> {
            val f = AiContext.build(7, ChapterContent(0, "", listOf(ReaderBlock.Text(went, false, tokens)), 0, went.length), 0, "c.xhtml",
                engine, emptyMap(), "ANY", includeMissing = true)!!
            val term = f.terms.single { it.original == "行った" }
            return term.lemma to f.key(term, "deepseek-flash")
        }
        val now = engine.tokens(went)
        val old = now.map { if (it.text == "行った") it.copy(pinyin = "行う", jaReading = "おこなった", readBefore = null) else it }
        assertEquals("行く", key(now).first)
        assertEquals("行う", key(old).first)
        assertEquals(key(old).second, key(now).second)
        val ruby = listOf(com.hanreader.app.epub.EpubRuby(went.indexOf("行"), went.indexOf("行") + 1, "い"))
        val oldRuby = old.map { if (it.text == "行った") it.copy(jaReading = "いった", authorRuby = true) else it }
        val nowRuby = engine.withAuthorRuby(went, now, ruby)
        assertEquals("行く", key(nowRuby).first)
        assertEquals(key(oldRuby).second, key(nowRuby).second)
    }

    @Test fun cardsSavedAsHeldBecomeWent() {
        val engine = JaEngineTest.engine
        fun card(example: String, translation: String) = com.hanreader.app.WordCard(id = 5, language = "ja-JP", word = "行う", reading = "おこなう",
            translation = translation, example = example, exampleTranslation = "", successfulReviews = 3)
        val went = "私は、 北の 海へ 行った ことが ありません。"
        val fixed = JaCardRepair.fix(card(went, "ездить, побывать"), listOf(went), engine)!!
        assertEquals(listOf("行く", "いく", "ездить, побывать", 3), listOf(fixed.word, fixed.reading, fixed.translation, fixed.successfulReviews))
        val dictionary = JaCardRepair.fix(card(went, engine.cardTranslation("行う", "おこなう")!!), emptyList(), engine)!!
        assertEquals(engine.cardTranslation("行く", "いく"), dictionary.translation)
        // A whole article saved as the meaning becomes short; the reader's own text stays.
        val article = engine.dictionary.entries("乗る").first().russian.first()
        val ride = card("電車に乗る。", article).copy(word = "乗る", reading = "のる · гл.")
        assertEquals("садиться; ехать", JaCardRepair.shorten(ride, engine)!!.translation)
        assertEquals(3, JaCardRepair.shorten(ride, engine)!!.successfulReviews)
        assertNull(JaCardRepair.shorten(ride.copy(translation = "$article (моё)"), engine))
        assertNull(JaCardRepair.shorten(ride.copy(translation = "садиться в поезд, ехать на нём каждый день"), engine))
        assertNull(JaCardRepair.fix(card("会議を行った。", "проводить"), emptyList(), engine))
        assertNull(JaCardRepair.fix(card(went, "проводить"), listOf("会議を行った。"), engine))
        assertNull(JaCardRepair.fix(card("", "проводить"), emptyList(), engine))
    }
}
