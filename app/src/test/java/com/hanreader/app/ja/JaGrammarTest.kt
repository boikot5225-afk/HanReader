package com.hanreader.app.ja

import com.hanreader.app.reader.RToken
import org.junit.Assert.*
import org.junit.Test

/** The constructions of ja/grammar.tsv with the production dictionary and tokenizer. */
class JaGrammarTest {
    private val engine = JaEngineTest.engine
    private val grammar get() = engine.dictionary.grammar
    private fun found(text: String): List<RToken> = engine.tokens(text).filter { JaGrammar.isKey(it.pinyin) }
    private fun lemmas(text: String) = found(text).map { it.pinyin }

    @Test fun everyConstructionIsFoundInItsOwnExample() {
        val missed = grammar.all.filterNot { p ->
            val here = lemmas(p.example)
            // The example of ～つもりだ stands for its negated form too.
            p.lemma in here || grammar.affirmative(p.lemma).let { it != null && it in here }
        }.map { "${it.lemma}: ${it.example} -> " + engine.tokens(it.example).joinToString("|") { t -> t.text } }
        assertTrue(missed.joinToString("\n"), missed.isEmpty())
    }

    @Test fun everyConstructionIsComplete() {
        assertTrue("${grammar.all.size}", grammar.all.size >= 80)
        for (p in grammar.all) {
            assertTrue(p.lemma, JaGrammar.isKey(p.lemma) && p.lemma.drop(1).all(JaScript::isJapanese))
            assertTrue(p.lemma, p.level in 1..5)
            for (ru in listOf(p.meaning, p.scheme, p.why, p.exampleRu)) assertTrue("${p.lemma} $ru", ru.isNotBlank())
            assertTrue(p.lemma, p.meaning.length <= 32 && p.why.length <= 170)
            assertEquals(p.lemma, p.meaning, engine.glossShort(p.lemma))
            assertEquals(p.lemma, engine.lemma(p.lemma))
            assertTrue(p.lemma, engine.studyable(p.lemma) && !engine.isName(p.lemma))
            assertNotNull(p.lemma, engine.cardTranslation(p.lemma))
        }
    }

    private fun check(text: String, vararg expected: String) = assertEquals(text, expected.toList(), found(text).map { it.text + "=" + it.pinyin })

    @Test fun aConstructionTakesInItsEndings() {
        check("泳ぐことができませんでした。", "ことができませんでした=～ことができない")
        check("日本に行ったことがありますか。", "ことがあります=～たことがある")
        check("そんな話は聞いたことがない。", "ことがない=～たことがない")
        check("行かないほうがよかった。", "ほうがよかった=～ほうがいい")
        check("ここに座ってはいけません。", "はいけません=～てはいけない")
        check("見ちゃだめだよ。", "だめだ=～てはいけない")
        check("気を付けないといけない。", "といけない=～なくてはいけない")
        check("入れてる訳ではない。", "訳ではない=～わけではない")
        check("負けるわけでもない。", "わけでもない=～わけではない")
        check("帰らなくてもいいです。", "もいいです=～てもいい")
        check("知らないわけじゃない。", "わけじゃない=～わけではない")
        check("行くつもりはなかった。", "つもりはなかった=～つもりはない")
        check("心配する必要はありません。", "必要はありません=～必要はない")
        check("彼は学生だそうです。", "そうです=～るそうだ")
        check("昨日来たばかりの人", "ばかり=～たばかり")
        check("逃げようとしたが、転んだ。", "とした=～うとする")
    }

    /** Books for children put a space between the words; the page of the reader's own book is the first line. */
    @Test fun aSpaceBetweenTheWordsDoesNotHideAConstruction() {
        check("私は、 北の 海へ 行った ことが ありません。", "ことが ありません=～たことがない")
        check("早く 帰った ほうが いい です。", "ほうが いい です=～ほうがいい")
        check("ここに　座っては　いけません。", "は　いけません=～てはいけない")
        check("宿題を しなければ なりません。", "なりません=～なければならない")
        check("雨が 降って いる ので、 出かけない。", "いる=～ている", "ので=～ので")
        check("まだ 食べて いません。", "いません=～ていない")
        check("明日は 雨が 降る そうだ。", "そうだ=～るそうだ")
        check("山へ 行く つもり です。", "つもり です=～つもりだ")
        // Not across a sentence, a line or a wider gap; without a space the endings stay a part of the verb.
        check("見て。 いるよ。"); check("見て\nいるよ。"); check("食べて　　いる"); check("猫は 庭に いる。")
        check("本を読んでいます。"); check("ここで待ってください。"); check("宿題をしなければなりません。")
        // «нужно» stands over なりません, not «если не» over しなければ as well.
        assertNull(engine.tokens("宿題を しなければ なりません。").first { it.text == "しなければ" }.glossPrefix)
        val text = "私は、 北の 海へ 行った ことが ありません。"
        assertEquals(text, engine.tokens(text).joinToString("") { it.text })
    }

    @Test fun theSameWordsWithAnotherMeaningAreLeftAlone() {
        for (text in listOf(
            "大事なことがある。", "右のほうがいい。", "この部屋はいい。", "雨が降りそうだ。", "美味しそうなケーキ",
            "住んでいるところだ。", "駅のところだった。", "持っていけない。", "まだ若いのでは。", "来るだろうと思う。", "優しくていい人だ。",
            "帰るように言った。", "部屋がくらい。", "わけを話した。", "銀座の通りに出た。", "先生のうちに行った。", "だけどいい人だ。",
            "けれど、来なかった。", "そうだ、行こう。", "作るのに時間がかかる。", "友達と思い出を話す。", "目の前に犬がいる。", "後について来た。", "ことによると来ない。", "句読をつけるのに骨が折れる。", "親切に連れて行ってくれた。"
        )) {
            assertEquals(text, emptyList<String>(), lemmas(text))
        }
    }

    @Test fun ordinaryWordsKeepTheirBoundaries() {
        for ((text, words) in mapOf(
            "寝たほうがいい。" to "寝た|ほうがいい|。", "日本語を話すことができる。" to "日本語|を|話す|ことができる|。",
            "彼は来ないかもしれない。" to "彼|は|来ない|かもしれない|。", "家族のために働く。" to "家族|のために|働く|。",
            "行かなければならない。" to "行かなければならない|。", "その時、何も言わなかった。" to "その時|、|何も|言わなかった|。"
        )) {
            val tokens = engine.tokens(text)
            assertEquals(text, words, tokens.joinToString("|") { it.text })
            assertEquals(text, tokens.joinToString("") { it.text })
            for ((a, b) in tokens.zipWithNext()) assertEquals(a.end, b.start)
        }
        assertEquals("いい", engine.tokens("この本はいい。").first { it.text == "いい" }.pinyin)
    }

    @Test fun aConstructionIsAWordToKnowAndAParticleIsNot() {
        val can = found("話すことができる。").single()
        assertEquals("мочь, уметь", engine.glossShort(can))
        assertEquals("не мочь", engine.glossShort(found("話すことができない。").single()))
        assertFalse(engine.isName(can.text))
        assertTrue(engine.isName("は"))
        assertTrue(engine.isName("が"))
        assertTrue(engine.knownByParts("ことができない", setOf("～ことができる")))
        assertFalse(engine.knownByParts("ことができる", setOf("こと", "できる")))
        val card = engine.cardAnalyses(engine.tokens("話すことができる。"), "話すことができる。", 1, 1).first()
        assertEquals("～ことができる", engine.cardLemma(listOf(card)))
        assertEquals("констр.", card.entry.pos)
        // Kanji inside it keeps its furigana.
        val need = found("調べる必要がある。").single()
        assertEquals("ひつようがある", need.jaReading)
        assertEquals("ひつよう", need.ruby!!.single().text)
    }

    @Test fun endingsThatTurnTheMeaningAreSaidOverTheWord() {
        fun prefix(text: String, word: String) = engine.tokens(text).first { it.text.startsWith(word) }.glossPrefix
        assertEquals("не", prefix("彼は来ない。", "来"))
        assertEquals("не", prefix("行きませんでした。", "行"))
        assertEquals("нужно", prefix("行かなければならない。", "行"))
        assertEquals("нужно", prefix("もう帰らなきゃ。", "帰"))
        assertEquals("нужно", prefix("帰らなければならん。", "帰"))
        assertEquals("нельзя", prefix("食っちゃならない。", "食"))
        assertNull(prefix("気を付けないといけない。", "付け"))
        assertEquals("хотеть", prefix("水が飲みたい。", "飲"))
        assertEquals("не хотеть", prefix("行きたくない。", "行"))
        assertEquals("если", prefix("安ければ買う。", "安"))
        assertEquals("если не", prefix("雨が降らなければ行く。", "降"))
        assertEquals("слишком", prefix("食べすぎた。", "食"))
        assertEquals("трудно", prefix("読みにくい字", "読"))
        assertEquals("не", prefix("彼は学生ではない。", "学生"))
        assertEquals("можно", prefix("もう帰っていいよ。", "帰"))
        assertEquals("хорошо, что", prefix("会えてよかった。", "会"))
        assertEquals("надо", prefix("どうすればいいですか。", "すれ"))
        assertEquals("=нет", prefix("お金がありません。", "あり"))
        assertNull(prefix("いいじゃない。", "いい"))
        assertNull(prefix("学生じゃないか。", "学生"))
        assertNull(prefix("昨日来た。", "来"))
        assertNull(prefix("お金がない。", "ない"))
        assertNull(prefix("すみません。", "すみません"))
        assertNull(prefix("話すことができない。", "こと"))
    }

    @Test fun aParticleSaysWhyItStandsThere() {
        fun note(text: String, particle: String): String? {
            val tokens = engine.tokens(text)
            return JaParticles.note(engine, tokens, tokens.indexOfFirst { it.text == particle })
        }
        assertTrue("Тема" in note("彼は学生だ。", "は")!!)
        assertTrue("подлежащее" in note("男が来た。", "が")!!)
        assertTrue("«но»" in note("高いが、買う。", "が")!!)
        assertEquals("Куда.", note("学校に行く。", "に"))
        assertEquals("Где находится.", note("家にいる。", "に"))
        assertEquals("Когда.", note("三時に始まる。", "に"))
        assertTrue("решает глагол" in note("友達に本をあげた。", "に")!!)
        assertTrue("движутся" in note("道を歩く。", "を")!!)
        assertTrue("Причина" in note("暑いから開けた。", "から")!!)
        assertTrue("«от, из, с»" in note("駅から歩いた。", "から")!!)
        assertTrue("сказано" in note("はいと言った。", "と")!!)
        assertTrue("«И»" in note("犬と猫", "と")!!)
        assertTrue("Связывает" in note("私の本", "の")!!)
        assertTrue("даже если" in note("食べても太らない。", "も")!!)
        assertNull(note("本を読む。", "本"))
    }
}
