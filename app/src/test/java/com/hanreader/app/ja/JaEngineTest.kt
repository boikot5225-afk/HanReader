package com.hanreader.app.ja

import com.atilika.kuromoji.ipadic.Tokenizer
import com.hanreader.app.ai.AiContext
import com.hanreader.app.epub.EpubRuby
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.reader.ContextMeanings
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

    @Test fun firstOfMonthAndDurationKeepTheirOwnReadingsAndCards() {
        val line = "四月一日から一日中休む。一日だけ。"
        val tokens = engine.tokens(line)
        assertEquals(line, tokens.joinToString("") { it.display })
        val date = tokens.first { it.text == "一日" }
        assertEquals("ついたち", date.jaReading)
        assertEquals(listOf(Ruby(0, 2, "ついたち")), date.ruby)
        assertTrue(engine.glossShort(date)!!.contains("первое"))
        val i = tokens.indexOf(date)
        assertEquals("ついたち", engine.cardAnalyses(tokens, line, i, i).first().entry.pronunciation)
        val whole = tokens.single { it.text == "一日中" }
        assertEquals("いちにちじゅう", whole.jaReading)
        assertTrue(engine.glossShort(whole)!!.contains("день"))
        assertEquals("いちにち", tokens.last { it.text == "一日" }.jaReading)
        assertEquals("ついたち", engine.tokens("4月一日に行く。").first { it.text == "一日" }.jaReading)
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

    @Test fun particlesStayBareSetPhrasesAndTheCopulaJoinTheirWords() {
        val text = "「何もない町だよ」「それはいいことじゃないですか」「まあね」時計を見ると、九時十分だった。その時、白い傘を持った女の人が"
        val words = engine.tokens(text).filter { it.kind == TokenKind.HAN }
        assertEquals(listOf("何も", "ない", "町だ", "よ", "それ", "は", "いい", "ことじゃないです", "か", "まあ", "ね", "時計", "を", "見る", "と",
            "九", "時", "十", "分だった", "その時", "白い", "傘", "を", "持った", "女の人", "が"), words.map { it.text })
        assertEquals("町", words.single { it.text == "町だ" }.pinyin)
        // Particles: no hint, no underline, not counted as words to learn; the card still opens.
        for (p in listOf("よ", "は", "か", "ね", "を", "と", "が")) assertTrue(p, engine.isName(p) && !engine.studyable(p))
        assertTrue(!engine.isName("町だ") && engine.studyable("町"))
        assertEquals("нет", engine.glossShort("ない"))
        assertEquals("ну, что ж", engine.glossShort("まあ"))
        assertEquals("женщина", engine.glossShort("女の人"))
        // Minutes in 九時十分だった, a share in isolation. Reading a page must not change an isolated lookup.
        val minute = words.single { it.text == "分だった" }
        assertTrue(engine.glossShort(minute)!!, engine.glossShort(minute)!!.startsWith("минута"))
        assertTrue(engine.glossShort("分だった")!!.startsWith("часть"))
        assertEquals("не является — вежливо (じゃないです)", JaText.grammar(engine.wordOf("ことじゃないです")))
        // じゃ in kana: the conjunction «ну», not 邪 «зло».
        assertTrue(engine.cardTranslation("じゃ", null)!!, !engine.cardTranslation("じゃ", null)!!.contains("зло"))
    }

    @Test fun dictionaryAndCardsRespectExplicitReadingsAcrossLookups() {
        for ((word, readings) in listOf(
            "一日" to listOf("ついたち", "いちにち"),
            "生" to listOf("なま", "き"),
            "上" to listOf("かみ", "うえ")
        )) {
            val isolated = engine.wordOf(word)
            val glosses = readings.map { kana ->
                val entry = engine.dictionary.entries(word).first { it.reading == kana }
                assertEquals(entry.russian.take(2).joinToString("; "), engine.cardTranslation(word, kana))
                engine.glossShort(word, kana)
            }
            assertTrue(glosses.toString(), glosses.none { it.isNullOrBlank() } && glosses.distinct().size == 2)
            assertEquals(isolated, engine.wordOf(word))
        }
        assertEquals(engine.cardTranslation("一日", "ついたち"), engine.cardTranslation("一日", "ツイタチ"))
        assertEquals(engine.cardTranslation("開く", "ひらく"), engine.cardTranslation("開いた", "ひらいた"))
    }

    @Test fun twoAuthorReadingsShareALemmaButNotAHintOrCardSense() {
        val paragraph = "一日。一日。"
        val tokens = engine.withAuthorRuby(paragraph, engine.tokens(paragraph),
            listOf(EpubRuby(0, 2, "ついたち"), EpubRuby(3, 5, "いちにち")))
        val words = tokens.filter { it.text == "一日" }
        assertEquals(2, words.size)
        val hints = words.associate { it.glossKey to requireNotNull(engine.glossShort(it)) }.toMutableMap()
        assertEquals(2, hints.values.distinct().size)
        for (t in words.reversed()) {
            assertEquals("一日", t.pinyin)
            val i = tokens.indexOf(t)
            val first = engine.cardAnalyses(tokens, paragraph, i, i).first().entry
            assertEquals(t.jaReading, first.pronunciation)
            assertEquals(engine.glossShort("一日", t.jaReading), hints[t.glossKey])
        }
        val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(paragraph, false, tokens)), 0, paragraph.length)
        ContextMeanings.addTo(hints, chapter, emptyMap(), mapOf("一日" to "свой перевод"), engine, setOf("一日"))
        for (t in words) assertEquals("свой перевод", hints[t.glossKey])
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
