package com.hanreader.app.writing

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.hanreader.app.WordCard
import com.hanreader.app.chineseWritingPrompt
import com.hanreader.app.ja.JaScript
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.ZhEngine
import com.hanreader.app.zh.isHan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The script the writing trainer works with. Chinese: Make Me a Hanzi glyphs and components;
 * Japanese: KanjiVG glyphs (tools/build_ja_kanji.py) with kana, separate progress and ink.
 */
enum class WritingScript(
    internal val strokeAsset: String,
    internal val strokeArchive: String,
    internal val componentsAsset: String,
    internal val chiseAsset: String?,
    internal val radicalsAsset: String,
    internal val progressPrefs: String,
    internal val partPrefs: String,
    internal val inkDir: String,
    val languageTag: String,
) {
    CHINESE("hanzi/hanzi-strokes.zip", "hanzi-strokes-format-2.zip", "hanzi/components.tsv", "hanzi/chise-components.tsv",
        "hanzi/radicals.tsv", "hanzi_character_progress", "hanzi_component_progress", "hanzi-ink", Languages.CHINESE.tag),
    JAPANESE("ja/kanji-strokes.zip", "kanji-strokes-format-1.zip", "ja/kanji-components.tsv", null,
        "ja/radicals.tsv", "kanji_character_progress", "kanji_component_progress", "kanji-ink", Languages.JAPANESE.tag);

    internal val contrasts: List<HanziContrast> get() = if (this == JAPANESE) japaneseContrasts else hanziContrasts
    internal val positionalForms: Map<String, Map<String, String>> get() =
        if (this == JAPANESE) japanesePositionalForms else com.hanreader.app.writing.positionalForms

    /** Signs of a text that have their own page in the trainer: hanzi; for Japanese also kana. */
    internal fun signsOf(text: String): List<String> = if (this == JAPANESE) text.codePoints().toArray().asSequence()
        .map { String(Character.toChars(it)) }.filter { it.length == 1 && (JaScript.isKanji(it[0]) || JaScript.isKana(it[0])) }.toList()
    else text.studySigns()

    /**
     * The signs a word is handwritten with and the positions shown as text, or null when the word
     * cannot be written by hand. Chinese: hanzi only. Japanese: kanji and kana; the kana of a word
     * with kanji are given (送り仮名), a word in kana only is written in kana.
     */
    internal fun wordAnswer(word: String): Pair<List<String>, Set<Int>>? {
        val target = word.trim()
        if (this == CHINESE) {
            val signs = target.studySigns()
            return if (signs.isNotEmpty() && signs.joinToString("") == target) signs to emptySet() else null
        }
        if (target.isEmpty() || !target.all { JaScript.isKanji(it) || JaScript.isKana(it) }) return null
        val signs = target.map(Char::toString)
        val given = if (target.any(JaScript::isKanji)) signs.indices.filter { JaScript.isKana(target[it]) }.toSet() else emptySet()
        return signs to given
    }

    /** Characters a recall input can draw: the whole word, as [wordAnswer] would write it. */
    internal fun recallable(word: String): Boolean = when (this) {
        CHINESE -> word.isNotEmpty() && word.all { it.isHan() }
        JAPANESE -> word.isNotEmpty() && word.all { JaScript.isKanji(it) || JaScript.isKana(it) }
    }

    companion object {
        fun forLanguage(tag: String?): WritingScript? = when {
            tag == null -> null
            tag.startsWith("zh") -> CHINESE
            tag.startsWith("ja") -> JAPANESE
            else -> null
        }
    }
}

/** The script of the writing composables below; Chinese unless a Japanese screen provides its own. */
val LocalWritingScript = staticCompositionLocalOf { WritingScript.CHINESE }

/** What the trainer shows about a sign and a word: readings, meanings, example words, the cue of a card. */
internal interface SignLexicon {
    val script: WritingScript
    /** A short reading for lists of signs (FamilyRow). */
    fun reading(sign: String): String?
    /** Reading and meaning of the sign for the AI, from the dictionary. */
    fun dictionaryReading(sign: String): String?
    fun dictionaryGloss(sign: String): String?
    /** Reading and meaning of a sign for a clue: "hú · озеро". */
    fun clue(sign: String): String
    fun words(sign: String, cards: List<WordCard>): List<WordCard>
    /** What a saved word is asked by: its translation, or the meaning in the example. */
    fun cue(card: WordCard): String
}

internal class ZhSignLexicon(val engine: ZhEngine) : SignLexicon {
    override val script get() = WritingScript.CHINESE
    override fun reading(sign: String) = engine.reading(sign)
    override fun dictionaryReading(sign: String) = engine.reading(engine.searchForm(sign))
    override fun dictionaryGloss(sign: String) = engine.charGloss(engine.searchForm(sign))
    override fun clue(sign: String) = signClue(sign, engine)
    override fun words(sign: String, cards: List<WordCard>) = chineseWordsFor(sign, cards, engine)
    override fun cue(card: WordCard) = if (card.example.isBlank()) card.translation else chineseWritingPrompt(card, card.example, engine)
}

/** One line of ja/kanji.tsv. [jlpt] is the old four-level scale of KANJIDIC2: 4 = N5 … 1 = N1. */
internal data class KanjiInfo(val sign: String, val on: List<String>, val kun: List<String>, val russian: String, val english: List<String>,
    val grade: Int?, val jlpt: Int?, val strokes: Int?, val examples: List<Triple<String, String, String>>) {
    val meaning: String get() = russian.ifBlank { english.take(3).joinToString(", ") }

    /** "сэй · セイ・ショウ · きよ(い)" style reading line: on'yomi in katakana, kun'yomi with okurigana in brackets. */
    val readings: String get() = listOf(on.take(3).joinToString("・"), kun.take(3).joinToString("・")).filter(String::isNotBlank).joinToString(" · ")

    val level: String? get() = when (jlpt) {
        4 -> "N5"; 3 -> "N4"; 2 -> "N3–N2"; 1 -> "N1"; else -> null
    }

    val gradeLabel: String? get() = when (grade) {
        null -> null
        in 1..6 -> "$grade класс"
        8 -> "дзёё, старшая школа"
        9, 10 -> "дзиммэйё"
        else -> null
    }
}

internal class KanjiTable(private val entries: Map<String, KanjiInfo>) {
    operator fun get(sign: String) = entries[sign]

    companion object {
        fun read(lines: Sequence<String>) = KanjiTable(lines.filterNot { it.startsWith('#') || it.isBlank() }.mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 10 || f[0].isEmpty()) return@mapNotNull null
            fun list(s: String, separator: Char) = s.split(separator).filter(String::isNotBlank)
            KanjiInfo(f[0], list(f[1], '、'), list(f[2], '、'), f[3], list(f[4], '¦'), f[5].toIntOrNull(), f[6].toIntOrNull(),
                f[7].toIntOrNull(), list(f[9], ';').mapNotNull { e ->
                    e.split('|').takeIf { it.size == 3 }?.let { Triple(it[0], it[1], it[2]) }
                })
        }.associateBy { it.sign })

        private val lock = Mutex()
        private var cached: KanjiTable? = null

        suspend fun load(context: Context): KanjiTable = withContext(Dispatchers.IO) {
            lock.withLock {
                cached ?: context.applicationContext.assets.open("ja/kanji.tsv").bufferedReader()
                    .use { read(it.lineSequence()) }.also { cached = it }
            }
        }
    }
}

internal object Kana {
    private val romaji = listOf(
        "あ" to "a", "い" to "i", "う" to "u", "え" to "e", "お" to "o", "か" to "ka", "き" to "ki", "く" to "ku", "け" to "ke", "こ" to "ko",
        "さ" to "sa", "し" to "shi", "す" to "su", "せ" to "se", "そ" to "so", "た" to "ta", "ち" to "chi", "つ" to "tsu", "て" to "te", "と" to "to",
        "な" to "na", "に" to "ni", "ぬ" to "nu", "ね" to "ne", "の" to "no", "は" to "ha", "ひ" to "hi", "ふ" to "fu", "へ" to "he", "ほ" to "ho",
        "ま" to "ma", "み" to "mi", "む" to "mu", "め" to "me", "も" to "mo", "や" to "ya", "ゆ" to "yu", "よ" to "yo",
        "ら" to "ra", "り" to "ri", "る" to "ru", "れ" to "re", "ろ" to "ro", "わ" to "wa", "を" to "wo", "ん" to "n",
        "が" to "ga", "ぎ" to "gi", "ぐ" to "gu", "げ" to "ge", "ご" to "go", "ざ" to "za", "じ" to "ji", "ず" to "zu", "ぜ" to "ze", "ぞ" to "zo",
        "だ" to "da", "ぢ" to "ji", "づ" to "zu", "で" to "de", "ど" to "do", "ば" to "ba", "び" to "bi", "ぶ" to "bu", "べ" to "be", "ぼ" to "bo",
        "ぱ" to "pa", "ぴ" to "pi", "ぷ" to "pu", "ぺ" to "pe", "ぽ" to "po", "ゃ" to "маленькое ya", "ゅ" to "маленькое yu",
        "ょ" to "маленькое yo", "っ" to "маленькое tsu", "ぁ" to "маленькое a", "ぃ" to "маленькое i", "ぅ" to "маленькое u",
        "ぇ" to "маленькое e", "ぉ" to "маленькое o", "ゎ" to "маленькое wa", "ゐ" to "wi", "ゑ" to "we", "ゔ" to "vu",
    ).toMap()

    /** The rows of the gojūon chart, in hiragana. */
    val rows = listOf("あいうえお", "かきくけこ", "さしすせそ", "たちつてと", "なにぬねの", "はひふへほ", "まみむめも", "やゆよ",
        "らりるれろ", "わをん", "がぎぐげご", "ざじずぜぞ", "だぢづでど", "ばびぶべぼ", "ぱぴぷぺぽ", "ゃゅょっ")

    fun katakana(hiragana: String) = buildString { for (c in hiragana) append(if (c in '\u3041'..'\u3096') c + 0x60 else c) }

    /** "ka · хирагана"; null for a sign that is not kana. */
    fun clue(sign: String): String? {
        val c = sign.singleOrNull() ?: return null
        if (c == 'ー') return "знак долготы · катакана"
        if (!JaScript.isKana(c)) return null
        val reading = romaji[JaScript.hiragana(sign)] ?: return if (JaScript.isKatakana(c)) "катакана" else "хирагана"
        return "$reading · " + if (JaScript.isKatakana(c)) "катакана" else "хирагана"
    }
}

internal class JaSignLexicon(private val kanji: KanjiTable) : SignLexicon {
    override val script get() = WritingScript.JAPANESE
    override fun reading(sign: String) = kanji[sign]?.let { it.on.firstOrNull() ?: it.kun.firstOrNull() } ?: Kana.clue(sign)?.substringBefore(" · ")
    override fun dictionaryReading(sign: String) = kanji[sign]?.readings
    override fun dictionaryGloss(sign: String) = kanji[sign]?.meaning
    override fun clue(sign: String): String = kanji[sign]?.let { info ->
        listOf(info.readings, info.meaning).filter(String::isNotBlank).joinToString(" · ")
    } ?: Kana.clue(sign).orEmpty()

    override fun words(sign: String, cards: List<WordCard>): List<WordCard> {
        val saved = cards.filter { sign in it.word }.distinctBy { it.word }.take(8)
        if (saved.size >= 8) return saved
        val savedWords = saved.map { it.word }.toSet()
        return saved + kanji[sign]?.examples.orEmpty().filter { it.first !in savedWords }.take(8 - saved.size).map { (word, reading, russian) ->
            WordCard(language = Languages.JAPANESE.tag, word = word, reading = reading, translation = russian, example = "", exampleTranslation = "")
        }
    }

    /** The translation, with the reading for a word with kanji: the kana are given, the kanji are asked (書き取り). */
    override fun cue(card: WordCard): String = japaneseWritingPrompt(card)
}

internal fun japaneseWritingPrompt(card: WordCard): String {
    val reading = card.reading.trim().takeIf { it.isNotEmpty() && it != card.word && card.word.any(JaScript::isKanji) }
    return listOfNotNull(card.translation.takeIf(String::isNotBlank), reading?.let { "「$it」" }).joinToString(" ").ifBlank { card.translation }
}

private fun jaContrast(signs: String, difference: String? = null) =
    HanziContrast(signs.map(Char::toString), difference)

/** Japanese groups: kana first, then kanji in their Japanese forms. Descriptions name only what differs. */
internal val japaneseContrasts = listOf(
    jaContrast("シツ", "У シ точки стоят одна под другой слева, последняя черта идёт снизу вверх. У ツ три черты в ряд сверху, длинная идёт сверху вниз."),
    jaContrast("ソン", "У ソ обе черты сверху, длинная идёт сверху вниз. У ン точка слева, длинная черта идёт снизу вверх."),
    jaContrast("ぬめ", "У ぬ в конце петелька, у め её нет."),
    jaContrast("ねれわ", "Слева у всех вертикаль с изломом. Справа у ね петелька, у れ хвост уходит вправо, у わ дуга закругляется внутрь."),
    jaContrast("るろ", "У る внизу петелька, у ろ её нет."),
    jaContrast("はほ", "У ほ справа две горизонтали, у は одна."),
    jaContrast("さき", "У き две горизонтали, у さ одна."),
    jaContrast("クタ", "У タ внутри есть короткая черта, у ク нет."),
    jaContrast("ウワ", "У ウ сверху точка, у ワ её нет."),
    jaContrast("未末", "Сравни две горизонтали вверху. У 未 длиннее нижняя, у 末 верхняя."),
    jaContrast("土士", "У 土 длиннее нижняя горизонталь, у 士 верхняя."),
    jaContrast("日曰", "日 вытянут в высоту, 曰 шире и ниже."),
    jaContrast("人入八", "У 人 и 入 черты сходятся вверху, у 八 разделены. Сравни, какая из двух черт начинается выше."),
    jaContrast("大太犬", "У 太 точка внизу между чертами, у 犬 вверху справа. У 大 точки нет."),
    jaContrast("干千", "У 千 сверху откидная, у 干 горизонталь."),
    jaContrast("王玉主", "У 玉 точка внизу справа, у 主 точка сверху."),
    jaContrast("刀力", "У 力 откидная пересекает верхнюю черту, у 刀 нет."),
    jaContrast("白自", "У 白 внутри одна горизонталь, у 自 две."),
    jaContrast("失矢", "У 失 длинная откидная выходит над верхней горизонталью, у 矢 не выходит."),
    jaContrast("午牛", "У 牛 вертикаль выходит вверх над горизонталью, у 午 нет."),
    jaContrast("甲申由田", "Сравни, выходит ли вертикаль из рамки: у 甲 вниз, у 由 вверх, у 申 в обе стороны, у 田 никуда."),
    jaContrast("本木", "У 本 внизу короткая горизонталь."),
    jaContrast("貝見", "У 貝 внизу две короткие черты, у 見 изогнутая черта с крючком."),
    jaContrast("斤斥", "У 斥 внизу есть точка."),
    jaContrast("住往", "Слева у 住 亻, у 往 彳."),
    jaContrast("休体", "Справа у 休 木, у 体 本."),
    jaContrast("持待特", "Слева у 持 扌, у 待 彳, у 特 牛."),
    jaContrast("問間聞", "Внутри 門: у 問 口, у 間 日, у 聞 耳."),
    jaContrast("鳥島", "У 島 внизу 山, у 鳥 четыре точки."),
    jaContrast("暑署", "Сверху у 暑 日, у 署 罒."),
    jaContrast("官管", "У 管 сверху ⺮."),
    jaContrast("低底", "У 低 слева 亻, у 底 сверху 广."),
    jaContrast("復複", "Слева у 復 彳, у 複 衤."),
    jaContrast("講構", "Слева у 講 言, у 構 木."),
    jaContrast("測側則", "Слева у 測 氵, у 側 亻, у 則 ничего нет."),
    jaContrast("険検験", "Слева у 険 阝, у 検 木, у 験 馬."),
    jaContrast("積績", "Слева у 積 禾, у 績 糸."),
    jaContrast("義議儀", "У 議 слева 言, у 儀 亻, у 義 ничего нет."),
    jaContrast("読続", "Слева у 読 言, у 続 糸."),
    jaContrast("話活", "Слева у 話 言, у 活 氵."),
    jaContrast("冶治", "Слева у 冶 冫, у 治 氵."),
    jaContrast("析折", "Слева у 析 木, у 折 扌."),
    jaContrast("喝渇", "Слева у 喝 口, у 渇 氵."),
    jaContrast("祝視", "Справа у 祝 兄, у 視 見."),
    jaContrast("被破", "Слева у 被 衤, у 破 石."),
    jaContrast("輸愉", "Слева у 輸 車, у 愉 忄."),
)

/** Positional forms of components as KanjiVG names them. */
internal val japanesePositionalForms = mapOf(
    "水" to mapOf("氵" to "слева"), "心" to mapOf("忄" to "слева"),
    "手" to mapOf("扌" to "слева"), "人" to mapOf("亻" to "слева"),
    "犬" to mapOf("犭" to "слева"), "衣" to mapOf("衤" to "слева"), "示" to mapOf("礻" to "слева"),
    "火" to mapOf("灬" to "снизу"), "刀" to mapOf("刂" to "справа"), "食" to mapOf("飠" to "слева"),
)
