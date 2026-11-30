package com.hanreader.app.ja

import com.atilika.kuromoji.ipadic.Tokenizer
import com.hanreader.app.lang.TextOptions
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

    @Test fun furiganaSplitsBetweenKanjiRuns() {
        assertEquals(listOf(JaRuby(0, 1, "と"), JaRuby(2, 3, "け")), JaText.furigana("取り消す", "とりけす"))
        assertEquals(listOf(JaRuby(0, 2, "ひとびと")), JaText.furigana("人々", "ひとびと"))
        assertEquals(emptyList<JaRuby>(), JaText.furigana("ケーキ", "けーき"))
    }
}
