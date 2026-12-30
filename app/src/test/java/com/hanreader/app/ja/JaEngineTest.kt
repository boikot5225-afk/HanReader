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
        val engine by lazy { JaEngine(JaDictionary.read(File("src/main/assets/ja/dict.tsv").inputStream(), File("src/main/assets/ja/jlpt.tsv").inputStream(),
            File("src/main/assets/ja/hints.tsv").inputStream(), File("src/main/assets/ja/grammar.tsv").inputStream()), Tokenizer()) }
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
            "九時", "十分だった", "その時", "白い", "傘", "を", "持った", "女の人", "が"), words.map { it.text })
        assertEquals("町", words.single { it.text == "町だ" }.pinyin)
        // Particles: no hint, no underline, not counted as words to learn; the card still opens.
        for (p in listOf("よ", "は", "か", "ね", "を", "と", "が")) assertTrue(p, engine.isName(p) && !engine.studyable(p))
        assertTrue(!engine.isName("町だ") && engine.studyable("町"))
        assertEquals("нет", engine.glossShort("ない"))
        assertEquals("ну, что ж", engine.glossShort("まあ"))
        assertEquals("женщина", engine.glossShort("女の人"))
        // Ten minutes in 九時十分だった, a share for 分 in isolation. Reading a page must not change an isolated lookup.
        val minute = words.single { it.text == "十分だった" }
        assertTrue(engine.glossShort(minute)!!, engine.glossShort(minute)!!.startsWith("десять минут"))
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
                assertTrue(engine.wholeMeaning(word, kana)!!.endsWith(entry.russian.joinToString("; ")))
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

    private fun words(text: String) = engine.tokens(text).filter { it.kind == TokenKind.HAN }
    private fun readings(text: String) = words(text).joinToString("") { it.jaReading.orEmpty() }

    @Test fun numbersAndCountersAreReadTogether() {
        for ((text, reading) in listOf("一人" to "ひとり", "二人" to "ふたり", "四人" to "よにん", "四時" to "よじ", "七時" to "しちじ", "九時" to "くじ",
            "一本" to "いっぽん", "二本" to "にほん", "三本" to "さんぼん", "六本" to "ろっぽん", "十本" to "じゅっぽん", "三匹" to "さんびき", "八匹" to "はっぴき",
            "一冊" to "いっさつ", "三階" to "さんがい", "三軒" to "さんげん", "四分" to "よんぷん", "九分" to "きゅうふん", "二日" to "ふつか", "三日" to "みっか",
            "八日" to "ようか", "十日" to "とおか", "二十日" to "はつか", "二十歳" to "はたち", "二十四日" to "にじゅうよっか", "四時間" to "よじかん",
            "三百円" to "さんびゃくえん", "六百円" to "ろっぴゃくえん", "三百本" to "さんびゃっぽん", "二十分" to "にじゅっぷん", "何人" to "なんにん", "何本" to "なんぼん"))
            assertEquals(text, reading, readings(text))
        // Arabic digits: みっか stands over the whole of 3日, ぼん over 本 only.
        val day = words("3日前に着いた。").first()
        assertEquals(listOf("3日", "三日"), listOf(day.text, day.pinyin))
        assertEquals(listOf(Ruby(0, 2, "みっか")), day.ruby)
        assertEquals(listOf(Ruby(0, 1, "ぼん")), words("鉛筆が3本ある。").single { it.text == "本" }.ruby)
        assertEquals("ついたち", words("4月1日に行く。").single { it.text == "1日" }.jaReading)
        // 本 counts long things after a number and is a book elsewhere.
        assertTrue(engine.glossShort(words("鉛筆が二本ある。").single { it.text == "本" })!!.contains("счёт"))
        assertEquals("книга", engine.glossShort(words("この本を読む。").single { it.text == "本" }))
        assertEquals("じゅっぷん", words("十分後に始まる。").first().jaReading)
        assertEquals("じゅうぶん", words("十分に休んだ。").first().jaReading)
    }

    @Test fun ordinaryWordsAreNotNames() {
        for (w in listOf("毎日", "社会", "出口", "森", "林", "池", "港", "スマホ", "アプリ")) assertTrue(w, !engine.isName(w) && engine.studyable(w))
        for (w in listOf("田中", "東京", "ハナ")) assertTrue(w, engine.isName(w))
        val forest = words("森さんは森に行った。").filter { it.text == "森" }
        assertEquals(listOf("имя (фамилия)", "лес"), forest.map { engine.glossShort(it)!!.replace("роща", "лес") })
    }

    @Test fun setPhrasesAreOneWordAndHisIsNotThat() {
        for ((text, phrase) in listOf("彼は来るかもしれません。" to "かもしれません", "すみません、駅はどこですか。" to "すみません", "行ってきます。" to "行ってきます",
            "お疲れ様でした。" to "お疲れ様でした")) {
            val token = words(text).single { it.text == phrase }
            assertTrue(phrase, token.defined && !engine.glossShort(token).isNullOrBlank())
        }
        assertEquals(listOf("彼", "の", "家"), words("彼の家").map { it.text })
        // The greeting stands alone; elsewhere it is the verb.
        assertEquals("いただきます", words("「いただきます」").single().pinyin)
        assertEquals("いただく", words("お茶をいただきます。").last().pinyin)
    }

    @Test fun neighboursChooseTheReading() {
        for ((text, reading) in listOf("雨が降りました。" to "あめがふりました", "階段を降りました。" to "かいだんをおりました", "窓が開いた。" to "まどがあいた",
            "本を開いた。" to "ほんをひらいた", "辛いカレー" to "からいかれー", "辛い生活" to "つらいせいかつ", "角を曲がる。" to "かどをまがる",
            "空の箱" to "からのはこ", "青い空" to "あおいそら", "入り口" to "いりぐち", "友達が来た。" to "ともだちがきた", "お金がない。" to "おかねがない",
            "何の話" to "なんのはなし", "お腹が空いた。" to "おなかがすいた", "帽子を被る。" to "ぼうしをかぶる",
            "何 の 話" to "なんのはなし", "辛い カレー" to "からいかれー", "角を 曲がる。" to "かどをまがる"))
            assertEquals(text, reading, readings(text))
    }

    /** 行った is both; a space before it, as in books for children, must not make «проводил» of «ездил». */
    @Test fun wentIsNotHeld() {
        fun verbs(s: String) = words(s).filter { it.text.startsWith("行っ") }
        for (s in listOf("私は、 北の 海へ 行った ことが ありません。", "海へ行ったことがありません。", "昨日、友だちと 行った。", "おじいさんは 山へ しばかりに 行って、おばあさんは 川へ 洗濯に 行った。", "宿題を して、 学校へ 行った。", "バスで 行った。", "パンを 持って 行った。", "去年 行った 海", "おばあさんは どこかへ 行って しまいました。", "まだ 行った ことが ない。", "前に 行った ことの ある 町", "あした行って返して来い。", "私が一人で行って談判する。"))
            for (t in verbs(s).also { assertTrue(s, it.isNotEmpty()) }) {
                assertEquals(s, "行く", t.pinyin)
                assertTrue(s, t.jaReading!!.startsWith("いっ"))
                assertEquals(s, "いく", engine.lemmaReading(t))
            }
        for (s in listOf("試合を行った。", "実験を 行った。", "調査は 先月 行った。", "入学式が 終わった 後、会議を 行った。", "政府が 行った 発表", "積極的に 行って いる。", "大学で 行った 実験", "集中して 行った。", "彼らは 儀式を 山で 行った。", "彼が行った研究"))
            for (t in verbs(s).also { assertTrue(s, it.isNotEmpty()) }) {
                assertEquals(s, "行う", t.pinyin)
                assertTrue(s, t.jaReading!!.startsWith("おこなっ"))
            }
        // Furigana of the book decides against any rule.
        val text = "政府が行った発表"
        val token = engine.withAuthorRuby(text, words(text), listOf(EpubRuby(3, 4, "い"))).single { it.text == "行った" }
        assertEquals("行く", token.pinyin)
    }

    /** The card says «садиться; ехать», the article of nine meanings waits under «Подробнее». */
    @Test fun theCardIsShortAndTheArticleIsListed() {
        fun entry(text: String, word: String): com.hanreader.app.lang.LexEntry {
            val t = words(text); val i = t.indexOfFirst { it.text == word }
            return engine.cardAnalyses(t, text, i, i).first().entry
        }
        val ride = entry("電車に乗りました。", "乗りました")
        assertEquals("садиться; ехать", ride.ru.first())
        assertTrue(ride.oneSense)
        assertTrue("${ride.ru}", ride.ru.size > 6 && "принимать участие" in ride.ru && "ехать (в чём-л., на чём-л.)" in ride.ru)
        assertEquals("садиться; ехать", engine.cardTranslation("乗る", "のる"))
        for ((word, short) in listOf("馬" to "лошадь, конь", "登山" to "восхождение на гору", "静止" to "покой, неподвижность", "売り出す" to "пускать в продажу"))
            assertEquals(short, engine.cardTranslation(word))
        // Every word of the lists: short, whole words, no signs and no labels.
        val bad = ArrayList<String>()
        for (word in engine.dictionary.jlpt.keys) {
            val e = engine.dictionary.entries(word).firstOrNull { it.russian.isNotEmpty() } ?: continue
            val s = JaGloss.brief(e.russian) ?: continue
            if (s.length > 48 || s.any(JaScript::isJapanese) || s.count { it == '(' } != s.count { it == ')' } || s.isBlank() || "-л." in s) bad += "$word: $s"
        }
        assertTrue("${bad.size} " + bad.take(20).joinToString("\n"), bad.isEmpty())
    }

    @Test fun hintsGiveTheUsualMeaning() {
        for ((word, gloss) in listOf("空" to "небо", "山" to "гора", "目" to "глаз", "待つ" to "ждать", "店" to "магазин, кафе", "電車" to "поезд, электричка",
            "ビール" to "пиво", "去年" to "прошлый год", "要る" to "быть нужным", "書ける" to "мочь писать", "泳げる" to "мочь плавать"))
            assertEquals(word, gloss, engine.glossShort(word))
        assertTrue(engine.cardTranslation("空", "そら")!!.startsWith("небо"))
        // No Japanese spelling instead of a meaning, whatever the level.
        val odd = engine.dictionary.jlpt.keys.filter { w -> engine.glossShort(w)?.any(JaScript::isJapanese) == true }
        assertEquals(emptyList<String>(), odd)
        assertTrue(engine.knownByParts("書ける", setOf("書く")) && !engine.knownByParts("書ける", setOf("読む")))
    }

    @Test fun commonEndingsAreExplained() {
        fun note(s: String) = JaText.grammar(engine.text.words(s).first())
        for (s in listOf("食べてください", "食べすぎた", "食べやすい", "食べちゃった", "食べてる", "食べながら", "食べてもらった", "食べなさい", "食べ始めた"))
            assertTrue(s, note(s).substringBefore(" · ").length > 8)
        for (s in listOf("行かなければならない", "行かなきゃ", "行かなくてはいけない")) assertTrue(s, "нужно" in note(s))
        assertEquals("отрицание (-ない) · условие (-ば)", note("行かなければ"))
        assertEquals("наверное, должно быть (-だろう)", note("行くだろう"))
    }

    @Test fun correctedHintsDoNotPayForStoredAnswersAgain() {
        // What 0.53.1 sent and keyed: the first dictionary sense and the tokenizer's reading.
        fun before(text: String, word: String) = engine.before(words(text).single { it.text == word }).let { listOf(it.base, it.lemmaReading, it.reading) }
        assertEquals(listOf("наизусть", "そら", "そら"), before("青い空", "空"))
        assertEquals(listOf("тяжёлый", "つらい", "つらい"), before("辛いカレー", "辛い"))
        assertEquals("книга", before("鉛筆が二本ある。", "本").first())
        val text = "辛いカレー"
        val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(text, false, engine.tokens(text))), 0, text.length)
        val fragment = AiContext.build(1, chapter, 0, "c.xhtml", engine, emptyMap(), "ANY", includeMissing = true)!!
        val term = fragment.terms.first()
        assertEquals("からい", term.reading)
        assertEquals(fragment.key(term.copy(base = "тяжёлый", reading = "つらい", surfaceReading = "つらい", before = null), "m"), fragment.key(term, "m"))
    }
}
