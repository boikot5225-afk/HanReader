package com.hanreader.app.ja

import com.atilika.kuromoji.ipadic.Tokenizer
import com.hanreader.app.ai.AiContext
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.reader.ChapterContent
import com.hanreader.app.reader.ReaderBlock
import com.hanreader.app.reader.Ruby
import com.hanreader.app.zh.TokenKind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the generated production dictionary with the real tokenizer. */
class JaEngineTest {
    companion object {
        val engine by lazy { JaEngine(JaDictionary.read(File("src/main/assets/ja/dict.tsv").inputStream(), File("src/main/assets/ja/jlpt.tsv").inputStream()), Tokenizer()) }
    }

    private val sentence = "彼女に食べさせられたケーキは美味しくなかった。昨日は雨が降っていた。"

    @Test fun aVerbKeepsItsEndingsAndFuriganaStandsOverItsKanjiOnly() {
        val tokens = engine.chapter(listOf(sentence), TextOptions())(sentence).tokens
        assertEquals(sentence, tokens.joinToString("") { it.text })
        val eaten = tokens.single { it.text == "食べさせられた" }
        assertEquals(TokenKind.HAN, eaten.kind)
        assertEquals("食べる", eaten.pinyin)
        assertEquals(listOf(Ruby(0, 1, "た")), eaten.ruby)
        assertTrue(eaten.defined)
        assertEquals("美味しい", tokens.single { it.text == "美味しくなかった" }.pinyin)
        assertEquals(TokenKind.PUNCT, tokens.first { it.text == "。" }.kind)
        // Kana alone has no line above it, and never shows the dictionary key instead.
        assertEquals(emptyList<Ruby>(), tokens.single { it.text == "ケーキ" }.ruby)
    }

    @Test fun theCardGivesTheDictionaryWordAndExplainsTheEndings() {
        val tokens = engine.tokens(sentence)
        val i = tokens.indexOfFirst { it.text == "食べさせられた" }
        val first = engine.cardAnalyses(tokens, sentence, i, i).first()
        assertEquals("食べる", first.entry.lemma)
        assertEquals("たべる", first.entry.pronunciation)
        assertTrue(first.entry.ru.first(), first.entry.ru.first().startsWith("есть"))
        assertEquals("побудительный залог: заставить, позволить (-させる) · страдательный залог или возможность (-られる) · прошедшее время (-た)", first.grammar)
        assertEquals("идти (о дожде, снеге)", engine.glossShort("降っていた"))
        assertEquals("降る", engine.lemma("降っていた"))
    }

    @Test fun kanaWordsTakeTheirUsualSenseAndWordsHaveJlptLevels() {
        // いる written in kana: 居る «быть, находиться», not 要る «быть нужным».
        assertTrue(engine.glossShort("いる")!!, engine.glossShort("いる")!!.startsWith("быть"))
        val levels = engine.levels
        assertEquals("JLPT N5", levels.label(levels.of("食べる")))
        assertEquals(6, levels.estimate("駅前広場"))
        assertTrue("食べる" in levels.knownAt(1) && "居る" in levels.knownAt(1))
        assertTrue(levels.knownAt(1).size < levels.knownAt(5).size)
    }

    @Test fun aContextCheckSendsWordsWithReadingsButNotParticles() {
        val tokens = engine.tokens(sentence)
        val chapter = ChapterContent(0, "Test", listOf(ReaderBlock.Text(sentence, false, tokens)), 0, sentence.length)
        val fragment = AiContext.build(1, chapter, 0, "c.xhtml", engine, emptyMap(), "ANY", includeMissing = true)!!
        val originals = fragment.terms.map { it.original }
        assertTrue(originals.toString(), "は" !in originals && "が" !in originals && "に" !in originals)
        val eaten = fragment.terms.single { it.original == "食べさせられた" }
        assertEquals("食べる", eaten.lemma)
        assertEquals("たべる", eaten.reading)
        assertEquals("たべさせられた", eaten.surfaceReading)
        assertTrue(eaten.checkFurigana)
        assertEquals("ja-JP", fragment.language)
        // A word chosen by hand is checked even when it is a particle.
        val ha = tokens.first { it.text == "は" }
        assertEquals(listOf("は"), AiContext.build(1, chapter, 0, "c.xhtml", engine, emptyMap(), "ANY",
            range = ha.start until ha.end)!!.terms.map { it.original })
    }

    @Test fun aMachineTranslatedMeaningIsMarked() {
        val d = JaDictionary.read("ほげ\tほげ|ほげ|сущ.|1|заглушка|placeholder|5|ai\tほげ|ほげ|сущ.|0|пример|example\n".byteInputStream())
        assertEquals(listOf(true, false), d.entries("ほげ").map { it.machineRussian })
        assertEquals(5, d.entries("ほげ").first().jlpt)
    }

    @Test fun furiganaSplitsBetweenKanjiRuns() {
        assertEquals(listOf(JaRuby(0, 1, "と"), JaRuby(2, 3, "け")), JaText.furigana("取り消す", "とりけす"))
        assertEquals(listOf(JaRuby(0, 2, "ひとびと")), JaText.furigana("人々", "ひとびと"))
        assertEquals(emptyList<JaRuby>(), JaText.furigana("ケーキ", "けーき"))
        assertEquals("とりけす", JaText.checkedReading("取り消す", "トリケス"))
        assertEquals(null, JaText.checkedReading("取り消す", "とりけした"))
        assertEquals(null, JaText.checkedReading("人気", "hitoke"))
    }
}
