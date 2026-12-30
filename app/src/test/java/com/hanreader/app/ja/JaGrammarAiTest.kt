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
}
