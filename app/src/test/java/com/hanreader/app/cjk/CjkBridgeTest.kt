package com.hanreader.app.cjk

import com.hanreader.app.ja.JaEngineTest
import com.hanreader.app.ja.JaScript
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** The production list of pairs with the production Japanese dictionary. */
class CjkBridgeTest {
    companion object {
        private val dir = File("src/main/assets/cjk")
        val bridge by lazy { CjkBridge.read(File(dir, "pairs.tsv").readLines().asSequence(), File(dir, "forms.tsv").readLines().asSequence(),
            File(dir, "usual.tsv").readLines().asSequence()) }
    }

    private fun ja(word: String, reading: String? = null) = bridge.forJapanese(word, reading)

    @Test fun theSameWordIsFoundFromBothSides() {
        val phone = ja("電話", "でんわ")!!
        assertEquals(PairKind.SAME, phone.kind)
        assertEquals("电话", phone.chinese)
        assertEquals("diàn huà", phone.pinyin)
        assertEquals(phone, bridge.forChinese("电话"))
        assertNull(bridge.forChinese("電話")) // the dictionary form is simplified
        assertNull(ja("働く", "はたらく")) // 働 was made in Japan
    }

    @Test fun falseFriendsSayWhatTheyMeanOnBothSides() {
        for ((word, zh, here, there) in listOf(
            listOf("手紙", "手纸", "письмо", "туалетная бумага"), listOf("娘", "娘", "дочь", "мать"),
            listOf("汽車", "汽车", "поезд", "автомобиль"), listOf("勉強", "勉强", "учёба", "с трудом"),
            listOf("約束", "约束", "обещание", "ограничивать"), listOf("新聞", "新闻", "газета", "новост"),
            listOf("湯", "汤", "горячая вода", "суп"), listOf("東西", "东西", "восток", "вещь"),
            listOf("大丈夫", "大丈夫", "порядке", "человек"), listOf("野菜", "野菜", "овощи", "трава"),
            listOf("高校", "高校", "школа", "вузы"), listOf("人参", "人参", "морковь", "женьшень"))) {
            val pair = ja(word) ?: error(word)
            assertEquals(word, PairKind.FALSE_FRIEND, pair.kind)
            assertEquals(zh, pair.chinese)
            assertTrue("$word ${pair.japaneseMeaning}", here in pair.japaneseMeaning)
            assertTrue("$word ${pair.chineseMeaning}", there in pair.chineseMeaning)
            assertFalse(word, bridge.clearThroughChinese(word, null, setOf(zh)))
        }
    }

    @Test fun anotherReadingIsAnotherWord() {
        assertEquals(PairKind.FALSE_FRIEND, ja("大家", "おおや")!!.kind)
        assertNull(ja("大家", "たいか"))
        assertNull(ja("人気", "ひとけ"))
        assertNull(bridge.forChinese("都", "dōu"))
        assertEquals("都", bridge.forChinese("都", "dū")!!.japanese)
        assertEquals("学生", bridge.forChinese("学生", "xuésheng")!!.japanese)
        assertEquals("かわ", ja("川", "カワ")!!.kana) // the reading may come in katakana
    }

    @Test fun onlyTheSameMeaningIsClearThroughChinese() {
        val chinese = setOf("电话", "会计", "手纸")
        assertTrue(bridge.clearThroughChinese("電話", "でんわ", chinese))
        assertFalse(bridge.clearThroughChinese("電話", "でんわ", emptySet()))
        assertFalse(bridge.clearThroughChinese("電車", "でんしゃ", chinese))
        assertEquals(PairKind.PARTLY, ja("会計")!!.kind)
        assertFalse(bridge.clearThroughChinese("会計", "かいけい", chinese))
        assertFalse(bridge.clearThroughChinese("手紙", "てがみ", chinese))
    }

    @Test fun aDisputedPairNeverHidesATranslation() {
        val one = CjkBridge.read(sequenceOf("# head", "家庭\tかてい\t家庭\tjiā tíng\t?\tдом\tсемья"), emptySequence())
        val pair = one.forJapanese("家庭", "かてい")!!
        assertEquals(PairKind.DISPUTED, pair.kind)
        assertFalse(one.clearThroughChinese("家庭", "かてい", setOf("家庭")))
        assertEquals("Значения близки, но DeepSeek видит разницу. Там: «семья»", pair.note(japanese = true).meaning)
    }

    @Test fun aFinalNasalPredictsTheReading() {
        assertEquals(listOf(SoundMatch("安", "ān", "あん", false), SoundMatch("全", "quán", "ぜん", false)), ja("安全")!!.sounds)
        assertEquals(listOf("動 dòng → どう: китайское -ng в японском чтении обычно даёт долгий гласный"), ja("動物")!!.soundNotes())
        assertEquals(2, ja("動物園")!!.soundNotes().size)
        assertTrue(ja("手紙")!!.soundNotes().isEmpty()) // a Japanese word of its own: no rule to show
        for (pair in bridge.pairs) for (s in pair.sounds) {
            assertTrue(pair.toString(), s.sign in pair.japanese && s.kana in pair.kana && s.pinyin in pair.pinyin)
            assertTrue(pair.toString(), if (s.longVowel) s.kana.last() in "ういお" else s.kana.last() == 'ん')
        }
    }

    @Test fun theCardNamesTheOtherLanguage() {
        assertEquals(CjkNote(null, "По-китайски", "电话", "diàn huà", "Значение то же"), ja("電話")!!.note(japanese = true))
        assertEquals(CjkNote("Ложный друг", "По-японски", "手紙", "てがみ", "Там это «письмо», а здесь «туалетная бумага»"),
            bridge.forChinese("手纸")!!.note(japanese = false))
        assertEquals("Там: «${ja("会計")!!.chineseMeaning}». Совпадает не во всём", ja("会計")!!.note(true).meaning)
        assertEquals("Обычно значение то же. В этой фразе по DeepSeek: «вызов»", ja("電話")!!.note(true, "вызов").meaning)
        assertTrue(ja("手紙")!!.note(true, "записка").meaning.endsWith("а здесь «письмо». В этой фразе по DeepSeek: «записка»"))
    }

    @Test fun everyPairIsWellFormed() {
        val all = bridge.pairs
        assertTrue("${all.size}", all.size > 5000)
        assertEquals(all.size, all.map { it.japanese to it.kana }.toSet().size)
        for (p in all) {
            assertEquals(p.toString(), p.kind == PairKind.SAME, p.japaneseMeaning.isEmpty())
            assertEquals(p.toString(), p.kind == PairKind.SAME, p.chineseMeaning.isEmpty())
            assertEquals(p.toString(), p.japanese.count { !JaScript.isKana(it) }, p.chinese.length)
            assertTrue(p.toString(), p.kana.all(JaScript::isKana))
            assertTrue(p.toString(), p.pinyin.isNotBlank() && p.pinyin.none { it in 'а'..'я' })
        }
    }

    /** 笑って on the page is 笑う in the list and 笑 in Chinese: a kana ending is no part of the comparison. */
    @Test fun aWordWithAKanaEndingIsFoundInAnyForm() {
        val engine = JaEngineTest.engine
        fun pair(text: String, part: String): CjkPair {
            val token = engine.tokens(text).first { it.text.startsWith(part) }
            return bridge.pairOf(engine, com.hanreader.app.lang.ContextRules.key(token.pinyin).substringBefore('/').ifEmpty { token.text }, token)
                ?: error("$text: ${token.text} ${token.pinyin} ${engine.lemmaReading(token)}")
        }
        for ((text, part, zh) in listOf(
            Triple("彼女は笑っています。", "笑", "笑"), Triple("新しかった。", "新", "新"), Triple("水を飲みました。", "飲", "饮"),
            Triple("花が美しく見える。", "美", "美"), Triple("本を読まない。", "読", "读"), Triple("この部屋は暗い。", "暗", "暗"))) {
            assertEquals(text, zh, pair(text, part).chinese)
            assertEquals(text, PairKind.SAME, pair(text, part).kind)
        }
        assertEquals("идти, уходить", pair("駅まで走った。", "走").chineseMeaning)
        assertEquals("высокий; дорогой", pair("高い灯台。", "高").japaneseMeaning)
        assertEquals("портрет, фотосессия", pair("白黒の写真です。", "写真").chineseMeaning)
        assertEquals("маяк", pair("高い灯台。", "灯台").japaneseMeaning)
        // From the Chinese side the plainest word comes first.
        assertEquals("笑う", bridge.forChinese("笑")!!.japanese)
        assertEquals("見る", bridge.forChinese("见")!!.japanese)
        assertEquals("走る", bridge.forChinese("走")!!.japanese)
        assertEquals("大学", bridge.forChinese("大学")!!.japanese)
    }

    /** 写真 is «фотография», but the Chinese say 照片. */
    @Test fun theUsualChineseWordIsGivenWhereTheSignsDoNotLeadToIt() {
        fun usual(word: String, reading: String?) = bridge.usualChinese(word, reading).map { it.chinese }
        assertEquals(listOf(UsualWord("照片", "zhào piàn", "фотография")), bridge.usualChinese("写真", "しゃしん"))
        assertEquals(listOf("工作"), usual("働く", "はたらく"))
        assertEquals(listOf("贵"), usual("高い", "たかい")) // 高 is the pair itself
        assertEquals(listOf("信"), usual("手紙", "テガミ"))
        assertEquals(listOf("天空"), usual("空", "そら"))
        assertTrue(usual("空", "から").isEmpty())
        assertTrue(usual("電話", "でんわ").isEmpty()) // the same word in Chinese
        assertTrue(bridge.usual.size > 3000)
        for ((word, readings) in bridge.usual) for ((kana, words) in readings) {
            assertTrue(word, words.size in 1..2 && kana.all(JaScript::isKana))
            for (w in words) {
                assertEquals("$word $w", w.chinese.length, w.pinyin.split(' ').size)
                assertTrue("$word $w", w.meaning.lowercase().any { it in 'а'..'я' })
                assertNotEquals("$word $w", w.chinese, ja(word, kana)?.chinese)
            }
        }
        val engine = JaEngineTest.engine
        for ((text, part, zh) in listOf(Triple("町で働いている。", "働", "工作"), Triple("手紙を出した。", "手紙", "信"),
            Triple("この本は高かった。", "高", "贵"), Triple("お金がない。", "お金", "钱"))) {
            val token = engine.tokens(text).first { it.text.startsWith(part) }
            val word = com.hanreader.app.lang.ContextRules.key(token.pinyin).substringBefore('/').ifEmpty { token.text }
            assertEquals(text, zh, bridge.usualOf(engine, word, token).singleOrNull()?.chinese)
        }
        assertTrue(bridge.usualOf(com.hanreader.app.zh.ZhContextRegressionTest.engine, "写真", null).isEmpty())
    }

    @Test fun theReaderFindsFrequentWordsAsTheyAreReadOnThePage() {
        val engine = JaEngineTest.engine
        val missed = ArrayList<String>()
        val words = bridge.pairs.filter { (engine.dictionary.jlpt[it.japanese] ?: 9) <= 2 }.map { it.japanese }.distinct()
        for (word in words) {
            val token = engine.tokens("これは${word}です。").firstOrNull { it.text == word && it.kind == TokenKind.HAN } ?: continue
            if (bridge.pairOf(engine, token.pinyin, token) == null) missed += "$word ${engine.lemmaReading(token)}"
        }
        assertTrue("${missed.size} of ${words.size}: $missed", missed.size * 20 <= words.size)
    }

    /** The card shows the reading of this list, the Chinese book the one of its dictionary: they must not disagree. */
    @Test fun pinyinAgreesWithTheChineseDictionary() {
        val engine = com.hanreader.app.zh.ZhContextRegressionTest.engine
        fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).filter { it in 'a'..'z' }
        val other = bridge.pairs.filter { p -> engine.reading(p.chinese)?.let(::plain) != plain(p.pinyin) }.map { it.chinese }.toSet()
        // One sign with several readings: the one that has the meaning of the pair.
        assertEquals(setOf("佛", "匙", "朝", "都", "似", "弹", "长", "泊", "着"), other)
    }

    @Test fun everyFormCanBeWrittenAndDiffers() {
        fun signs(path: String) = ZipFile(File(path)).use { zip ->
            zip.entries().asSequence().map { it.name }.filter { it.startsWith("characters/") && it.endsWith(".json") }
                .map { String(Character.toChars(it.substringAfter('/').removeSuffix(".json").toInt(16))) }.toSet()
        }
        val japanese = signs("src/main/assets/ja/kanji-strokes.zip")
        val chinese = signs("src/main/assets/hanzi/hanzi-strokes.zip")
        assertTrue(bridge.forms.size > 700)
        assertEquals("气", bridge.forms["気"])
        assertEquals("图", bridge.forms["図"])
        for ((a, b) in bridge.forms) {
            assertNotEquals(a, b)
            assertTrue("$a $b", a in japanese && b in chinese)
        }
    }
}
