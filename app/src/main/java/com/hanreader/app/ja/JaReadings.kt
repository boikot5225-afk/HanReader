package com.hanreader.app.ja

/** A morpheme with its place in the paragraph. */
internal class JaRaw(val start: Int, val part: JaPart)

/**
 * Readings the tokenizer cannot know from one morpheme: numbers with counters (一本 いっぽん, 四時 よじ,
 * 三日 みっか, 一人 ひとり) and words read by their neighbours (雨が降った ふった, 角を曲がる かど,
 * 辛いカレー からい). A corrected part keeps the tokenizer's reading in [JaPart.before]: stored
 * DeepSeek answers are found by it, so nothing is paid for twice.
 */
internal object JaReadings {
    private const val DIGITS = "〇一二三四五六七八九"
    private const val UNITS = "十百千万億"
    private val PLAIN = mapOf('1' to "いち", '2' to "に", '3' to "さん", '4' to "よん", '5' to "ご", '6' to "ろく", '7' to "なな",
        '8' to "はち", '9' to "きゅう", '十' to "じゅう", '百' to "ひゃく", '千' to "せん", '万' to "まん", '何' to "なん")

    /** A counter: its reading, the last units after which っ comes, the forms after ん and after っ. */
    private class Counter(val reading: String, val doubled: String = "", val afterSan: String = reading, val afterStop: String = reading,
                          val afterNan: String = afterSan, val yo: Boolean = false, val shichi: Boolean = false, val ku: Boolean = false)

    private const val H = "168十百"
    private const val K = "168十百"
    private const val S = "18十"
    private val COUNTERS: Map<String, Counter> = buildMap {
        put("本", Counter("ほん", H, "ぼん", "ぽん"))
        put("匹", Counter("ひき", H, "びき", "ぴき"))
        put("杯", Counter("はい", H, "ばい", "ぱい"))
        put("分", Counter("ふん", H, "ぷん", "ぷん"))
        put("分間", Counter("ふんかん", H, "ぷんかん", "ぷんかん"))
        put("泊", Counter("はく", H, "ぱく", "ぱく"))
        for ((c, r) in listOf("回" to "かい", "回目" to "かいめ", "個" to "こ", "か月" to "かげつ", "ヶ月" to "かげつ", "カ月" to "かげつ",
            "ヵ月" to "かげつ", "か月間" to "かげつかん", "ヶ月間" to "かげつかん", "か国" to "かこく", "ヶ国" to "かこく", "か所" to "かしょ",
            "ヶ所" to "かしょ", "箇所" to "かしょ", "曲" to "きょく", "件" to "けん")) put(c, Counter(r, K))
        put("階", Counter("かい", K, "がい", afterNan = "かい"))
        put("軒", Counter("けん", K, "げん"))
        for ((c, r) in listOf("冊" to "さつ", "歳" to "さい", "才" to "さい", "週間" to "しゅうかん", "週" to "しゅう", "隻" to "せき",
            "世紀" to "せいき", "種類" to "しゅるい", "頭" to "とう", "通" to "つう", "点" to "てん", "着" to "ちゃく", "丁目" to "ちょうめ"))
            put(c, Counter(r, S))
        put("足", Counter("そく", S, "ぞく"))
        put("人", Counter("にん", yo = true)); put("時", Counter("じ", yo = true, shichi = true, ku = true))
        put("時間", Counter("じかん", yo = true, shichi = true, ku = true)); put("時間目", Counter("じかんめ", yo = true, shichi = true, ku = true))
        put("年", Counter("ねん", yo = true)); put("年間", Counter("ねんかん", yo = true)); put("年生", Counter("ねんせい", yo = true))
        for ((c, r) in listOf("枚" to "まい", "台" to "だい", "番" to "ばん", "円" to "えん", "度" to "ど", "名" to "めい", "秒" to "びょう")) put(c, Counter(r))
    }

    /** What a counter counts, over the text: 本 alone is «книга», after a number it is not. */
    private val MEANINGS = mapOf(
        "本" to "длинные предметы (счёт)", "匹" to "животные (счёт)", "杯" to "чашки, стаканы (счёт)", "冊" to "книги (счёт)",
        "枚" to "плоские предметы (счёт)", "人" to "человек (счёт)", "名" to "человек (счёт)", "歳" to "лет (возраст)", "才" to "лет (возраст)",
        "頭" to "головы скота (счёт)", "台" to "машины, техника (счёт)", "着" to "одежда (счёт)", "足" to "пары обуви (счёт)",
        "軒" to "дома (счёт)", "通" to "письма (счёт)", "点" to "очки, баллы", "度" to "раз; градус", "分" to "минута", "時" to "час", "泊" to "ночёвка (счёт)"
    )

    private val DAYS = mapOf(2 to listOf("ふつ", "か"), 3 to listOf("みっ", "か"), 4 to listOf("よっ", "か"), 5 to listOf("いつ", "か"),
        6 to listOf("むい", "か"), 7 to listOf("なの", "か"), 8 to listOf("よう", "か"), 9 to listOf("ここの", "か"), 10 to listOf("とお", "か"))

    private fun ascii(c: Char) = if (c in '０'..'９') '0' + (c - '０') else c
    private fun arabic(s: String) = s.isNotEmpty() && s.all { ascii(it) in '0'..'9' }
    private fun numeral(p: JaPart) = arabic(p.surface) || p.pos1 == "名詞" && p.surface.all { it in DIGITS || it in UNITS }

    /** The value up to 99, or null: only days, ages and people need it. */
    private fun value(s: String): Int? {
        if (arabic(s)) return s.map(::ascii).joinToString("").toIntOrNull()
        if (s.any { it != '十' && it !in DIGITS }) return null
        val ten = s.indexOf('十')
        if (ten < 0) return if (s.length == 1) DIGITS.indexOf(s[0]) else null
        val tens = if (ten == 0) 1 else DIGITS.indexOf(s[0])
        val ones = if (ten == s.length - 1) 0 else DIGITS.indexOf(s.last())
        return tens * 10 + ones
    }

    /** The unit the counter follows: the last digit, or 十 for 20 and 百 for 300. */
    private fun last(s: String): Char {
        val c = ascii(s.last())
        if (c in '1'..'9' || c in UNITS || c == '何') return c
        if (c in DIGITS && c != '〇') return '0' + DIGITS.indexOf(c)
        val zeros = s.reversed().takeWhile { ascii(it) == '0' || it == '〇' }.length
        return if (zeros == s.length) '0' else when (zeros) { 1 -> '十'; 2 -> '百'; 3 -> '千'; else -> '万' }
    }

    private fun kanji(n: Int) = (if (n >= 20) DIGITS[n / 10].toString() else "") + (if (n >= 10) "十" else "") + (if (n % 10 > 0) DIGITS[n % 10].toString() else "")

    /** The number's last unit and the counter as read together: いっ + ぽん. */
    private fun together(unit: Char, c: Counter): Pair<String, String>? {
        val plain = PLAIN[unit] ?: return null
        if (unit == '4' && c.yo) return "よ" to c.reading
        if (unit == '7' && c.shichi) return "しち" to c.reading
        if (unit == '9' && c.ku) return "く" to c.reading
        if (unit in c.doubled) return (if (unit == '十') "じゅっ" else if (unit == '百') "ひゃっ" else plain.dropLast(1) + "っ") to c.afterStop
        return plain to when (unit) {
            '3' -> c.afterSan
            '何' -> c.afterNan
            '千', '万' -> if (c.afterSan != c.reading && c.afterStop != c.reading) c.afterSan else c.reading
            '4' -> if (c.reading.startsWith("ふん")) c.afterStop else c.reading
            else -> c.reading
        }
    }

    private fun JaPart.read(reading: String): JaPart =
        if (this.reading?.let(JaScript::hiragana) == reading) this else copy(reading = reading, before = before ?: this.reading.orEmpty())

    fun isCounter(p: JaPart) = p.surface in COUNTERS
    fun meaning(number: String, counter: String): String? =
        MEANINGS[counter]?.takeIf { number.isNotEmpty() && (number == "何" || arabic(number) || number.all { it in DIGITS || it in UNITS }) }

    /** 四時 read as one word is known with 時. */
    fun counterOf(word: String): String? {
        val n = word.takeWhile { it in DIGITS || it in UNITS || arabic(it.toString()) }
        return word.drop(n.length).takeIf { n.isNotEmpty() && (it in COUNTERS || it == "日" || it == "月") }
    }

    /** The neighbours are looked at past the spaces of a book for children: 何 ですか, 辛い カレー. */
    fun correct(raw: List<JaRaw>, readings: (String) -> List<String>): List<JaRaw> {
        val (spaces, solid) = raw.partition { r -> r.part.surface.all { it == ' ' || it == '\u3000' || it == '\u00A0' } }
        val done = numbers(context(tens(solid)), readings)
        return if (spaces.isEmpty()) done else (done + spaces).sortedBy { it.start }
    }

    /** 二|十分 is 二|十|分, twenty minutes; 九分 is nine minutes, not nine tenths (but 九分九厘). */
    private fun tens(raw: List<JaRaw>): List<JaRaw> {
        fun splits(i: Int): Boolean = when (raw[i].part.surface) {
            "十分" -> i > 0 && numeral(raw[i - 1].part)
            "九分" -> raw.getOrNull(i + 1)?.part?.surface.let { it != "九" && it != "九厘" && it != "どおり" && it != "通り" }
            else -> false
        }
        if (raw.indices.none(::splits)) return raw
        return raw.flatMapIndexed { i, r ->
            if (!splits(i)) listOf(r)
            else listOf(JaRaw(r.start, r.part.surface.take(1).let { JaPart(it, if (it == "十") "ジュウ" else "キュウ", it, "名詞", "数", "*") }),
                JaRaw(r.start + 1, JaPart("分", "フン", "分", "名詞", "接尾", "*", "助数詞")))
        }
    }

    private fun numbers(raw: List<JaRaw>, readings: (String) -> List<String>): List<JaRaw> {
        if (raw.none { numeral(it.part) || it.part.surface.startsWith("何") || it.part.surface[0] in DIGITS || it.part.surface[0] == '十' }) return raw
        val out = ArrayList<JaRaw>(raw.size)
        fun adjacent(k: Int) = k in 1 until raw.size && raw[k].start == raw[k - 1].start + raw[k - 1].part.surface.length
        var i = 0
        while (i < raw.size) {
            val p = raw[i].part
            val what = p.surface == "何"
            if (!what && !numeral(p)) {
                out += JaRaw(raw[i].start, whole(p, raw, i, readings))
                i++
                continue
            }
            var n = i + 1
            if (what) while (n < raw.size && adjacent(n) && raw[n].part.surface.let { it.length == 1 && it[0] in UNITS }) n++
            else while (n < raw.size && adjacent(n) && numeral(raw[n].part)) n++
            val number = raw.subList(i, n).joinToString("") { it.part.surface }
            val parts = raw.subList(i, n).mapTo(ArrayList()) { it.part }
            sounds(parts)
            var next = raw.getOrNull(n)?.part?.takeIf { adjacent(n) }
            var merged: JaPart? = null
            if (next != null) {
                val v = if (what) null else value(number)
                // 一月から三日: «three days» and «the third» are read alike.
                val day = v?.let { d -> DAYS[d] ?: if (d == 14 || d == 24) DAYS[4] else null }
                val special = when {
                    next.surface == "人" && v == 1 -> listOf("ひと", "り")
                    next.surface == "人" && v == 2 -> listOf("ふた", "り")
                    next.surface == "日" -> if (v == 20) listOf("はつ", "か") else day
                    (next.surface == "歳" || next.surface == "才") && v == 20 -> listOf("はた", "ち")
                    else -> null
                }
                val first = next.surface == "日" && v == 1 && raw.getOrNull(i - 1)?.part?.surface?.endsWith("月") == true
                if (special != null && v != null && (v <= 10 || v == 20) || first) {
                    val reading = if (first) "ついたち" else special!!.joinToString("")
                    // 3日, 二十日: the reading does not split between the characters.
                    if (first && !arabic(number)) Unit
                    else merged = JaPart(number + next.surface, reading, kanji(v!!) + next.surface.replace("才", "歳"), "名詞", "副詞可能", "*",
                        before = (parts + next).joinToString("") { it.before ?: it.reading.orEmpty() })
                } else if (special != null) {
                    parts[parts.lastIndex] = parts.last().let { if (arabic(it.surface)) it else it.read(special[0]) }
                    next = next.read(special[1])
                } else COUNTERS[next.surface]?.let { c ->
                    together(last(number), c)?.let { (a, b) ->
                        val tail = parts.last()
                        // 三百円 keeps びゃく, 三百本 is びゃっぽん.
                        val said = if (tail.before == null) a else if (a.endsWith("っ")) tail.reading!!.dropLast(1) + "っ" else tail.reading!!
                        if (!arabic(tail.surface)) parts[parts.lastIndex] = tail.read(said)
                        next = next!!.read(b)
                    }
                }
            }
            if (merged != null) {
                out += JaRaw(raw[i].start, merged)
                i = n + 1
                continue
            }
            for (k in parts.indices) out += JaRaw(raw[i + k].start, parts[k])
            if (next != null && next !== raw[n].part) {
                out += JaRaw(raw[n].start, next!!)
                n++
            }
            i = n
        }
        return out
    }

    /** 三百 さんびゃく, 六百 ろっぴゃく, 八千 はっせん inside a number. */
    private fun sounds(parts: MutableList<JaPart>) {
        for (k in 1 until parts.size) {
            val (a, b) = when (parts[k - 1].surface + parts[k].surface) {
                "三百" -> "さん" to "びゃく"; "何百" -> "なん" to "びゃく"; "六百" -> "ろっ" to "ぴゃく"; "八百" -> "はっ" to "ぴゃく"
                "三千" -> "さん" to "ぜん"; "何千" -> "なん" to "ぜん"; "八千" -> "はっ" to "せん"; "一千" -> "いっ" to "せん"
                "何十" -> "なん" to "じゅう"; "何万" -> "なん" to "まん"; "何億" -> "なん" to "おく"
                else -> continue
            }
            parts[k - 1] = parts[k - 1].read(a)
            parts[k] = parts[k].read(b)
        }
    }

    private val AFTER_MINUTES = setOf("後", "前", "間", "ほど", "くらい", "ぐらい", "以内", "おき", "ごと", "過ぎ", "すぎ", "も", "で")
    private val TAKES = setOf("かかる", "経つ", "たつ", "歩く", "待つ", "過ぎる", "休む", "寝る")

    /** One morpheme that is a number with its counter: 十分 «ten minutes» or «enough», 九分. */
    private fun whole(p: JaPart, raw: List<JaRaw>, i: Int, readings: (String) -> List<String>): JaPart {
        val s = p.surface
        if (s.length !in 2..3) return p
        if (s == "十分") {
            val prev = raw.getOrNull(i - 1)?.part?.surface.orEmpty()
            val next = raw.getOrNull(i + 1)?.part
            val minutes = prev.endsWith("時") || next != null && (next.surface in AFTER_MINUTES && next.surface !in setOf("も", "で") ||
                next.base in TAKES && next.base != "休む" && next.base != "寝る")
            return if (minutes) p.read("じゅっぷん") else p
        }
        if (!s.endsWith("分") || s.dropLast(1).any { it !in DIGITS && it != '十' }) return p
        val (a, b) = together(last(s.dropLast(1)), COUNTERS.getValue("分")) ?: return p
        if (s.length != 2) return p
        val reading = a + b
        return if (reading in readings(s) || p.reading?.let(JaScript::hiragana)?.endsWith("ふん") != true) p.read(reading) else p
    }

    private val WEATHER = setOf("雨", "雪", "大雨", "大雪", "小雨", "霜", "雹", "みぞれ", "霰", "夕立", "にわか雨", "初雪")
    private val OPENS_ITSELF = setOf("窓", "店", "ドア", "扉", "戸", "門", "穴", "目", "口", "鍵", "蓋", "ふた", "銀行", "図書館", "デパート", "スーパー",
        "玄関", "シャッター", "お店", "郵便局", "美術館", "病院", "食堂", "引き出し", "冷蔵庫", "箱", "袋", "幕", "席", "カーテン")
    private val HOT = setOf("カレー", "料理", "物", "もの", "味", "食べ物", "ラーメン", "スープ", "キムチ", "ソース", "唐辛子", "わさび", "山葵", "味噌", "大根",
        "麻婆豆腐", "タイ", "韓国", "菓子", "せんべい", "鍋", "口", "唐揚げ", "カラシ", "からし", "食べる")
    private val HOLDS = setOf("箱", "瓶", "びん", "ビン", "缶", "コップ", "グラス", "ボトル", "財布", "皿", "袋", "かばん", "鞄", "冷蔵庫", "引き出し", "ポケット",
        "バケツ", "席", "部屋", "家", "容器", "樽", "ペットボトル", "タンク")
    private val GOES = setOf("行く", "いく", "買う", "出かける", "歩く", "着く", "寄る", "並ぶ", "売る", "通う", "来る", "ある", "賑わう", "にぎわう")
    private val FINANCE = setOf("株式", "金融", "国際", "海外", "国内", "労働", "為替", "世界", "証券", "日本", "米国", "住宅", "中古", "自由", "原油", "新車", "巨大",
        "債券", "先物", "競争", "経済", "シェア")
    private val TURNS = setOf("曲がる", "曲る", "まがる", "折れる")
    private val PLACES = setOf("店", "家", "所", "ところ", "喫茶店", "コンビニ", "本屋", "花屋", "パン", "タバコ", "酒屋", "建物", "交番", "銀行", "ポスト", "席")
    private val STREET = setOf("道", "通り", "次", "机", "テーブル", "最初", "二つ目", "街", "町", "そこ", "あそこ", "隣")
    private val HORNED = setOf("牛", "鹿", "羊", "山羊", "鬼", "カブトムシ", "サイ", "トナカイ")

    /** Set readings of frequent words: the tokenizer has a rarer one first. */
    private val USUAL = mapOf("入り口" to "いりぐち", "入口" to "いりぐち", "この間" to "このあいだ", "この頃" to "このごろ", "出口" to "でぐち",
        "一昨年" to "おととし", "明後日" to "あさって", "鶏肉" to "とりにく", "母さん" to "かあさん")

    /** noun|the tokenizer's rare reading -> the usual one. A suffix or a name keeps its own. */
    private val NOUNS = mapOf("端|つま" to "はし", "端|はじ" to "はし", "語|かたり" to "ご", "万|ばん" to "まん", "仏|ふつ" to "ほとけ", "他|た" to "ほか", "隙|ひま" to "すき",
        "雄|ゆう" to "おす", "局|つぼね" to "きょく", "帳|とばり" to "ちょう", "大勢|たいせい" to "おおぜい", "悪|わる" to "あく", "我|わが" to "われ",
        "仮名|かめい" to "かな", "柵|しがらみ" to "さく", "業|ごう" to "ぎょう", "歩|ふ" to "ほ", "火傷|かしょう" to "やけど", "獣|しし" to "けもの",
        "罰|ばち" to "ばつ", "大分|おおいた" to "だいぶ", "明くる|あかるいる" to "あくる")
    private val VERBS = mapOf("懐く" to "なつく", "破れる" to "やぶれる", "蒸す" to "むす", "過ぎる" to "すぎる", "汚す" to "よごす")
    private val WORN = setOf("帽子", "かつら", "布団", "ヘルメット", "面", "仮面", "毛布", "フード", "猫", "帽")
    private val EMPTY = setOf("腹", "お腹", "おなか", "電車", "道", "道路", "バス")
    private val FREE = setOf("席", "部屋", "時間", "手", "間", "穴", "予定", "枠")

    /**
     * 行った is 行く いった «ездил» and 行う おこなった «проводил». The tokenizer takes 行う whenever nothing right before says otherwise,
     * and a space (海へ 行った in books for children) hides 海へ from it. Here the sentence decides: whether 行っ at [i] is 行く.
     */
    private fun goes(raw: List<JaRaw>, i: Int): Boolean {
        fun blank(k: Int) = raw[k].part.surface.isBlank()
        fun back(from: Int): Int { var k = from; while (k >= 0 && blank(k)) k--; return k }
        val last = back(i - 1)
        // 持って 行った, 歩いて 行った; but 集中して行った.
        if (last > 0 && raw[last].part.let { it.pos2 == "接続助詞" && it.surface in setOf("て", "で") })
            return raw[last - 1].part.let { it.pos1 == "動詞" && it.base != "する" }
        var went = false
        var held = false // a thing that is held rather than goes: 会議が, 調査は
        var by = false // 大学で行った: «held at» as likely as «went»
        var k = i - 1
        while (k >= 0) {
            val p = raw[k].part
            if (p.surface.any { it in "。．！？!?「」『』（）()\n" }) break
            // 作って、行った: what stands before another verb belongs to that verb.
            if (p.pos1 == "動詞" && p.pos2 == "自立" || p.pos1 == "接続詞") break
            if (p.pos1 == "助詞") {
                val noun = back(k - 1).takeIf { it >= 0 }?.let { raw[it].part }
                val event = noun != null && (noun.pos2 == "サ変接続" && noun.surface !in WHO || EVENTS.any { noun.surface.endsWith(it) })
                when (p.surface) {
                    "を" -> return noun?.surface in WAYS
                    "へ" -> return true
                    "まで" -> went = true
                    // 積極的に, 午後に; 泳ぎに and 東京に go.
                    "に" -> if (noun != null && noun.pos2 !in setOf("形容動詞語幹", "副詞可能", "数") && noun.pos3 !in setOf("形容動詞語幹", "副詞可能", "助数詞") &&
                        noun.pos1 != "副詞" && !(p.pos2 == "副詞化")) went = true
                    "が", "は", "も" -> if (event) held = true
                    "で" -> if (noun != null && noun.surface !in BY && noun.pos2 != "数" && noun.pos3 != "助数詞") by = true
                }
            }
            k--
        }
        if (went) return true
        if (held || by) return false
        if (last >= 0 && raw[last].part.let { it.pos1 == "形容詞" }) return raw[last].part.base in setOf("うまい", "上手い", "早い", "速い", "遠い", "近い")
        // 積極的に 行った, 正式に 行った; but 前に 行った.
        if (last > 0 && raw[last].part.surface == "に" && raw[back(last - 1).coerceAtLeast(0)].part.pos2 != "副詞可能") return false
        // 彼が行った研究 has its object after it; 行ったこと, 行った時 and a place do not.
        var n = i + 1
        while (n < raw.size && (blank(n) || raw[n].part.pos1 == "助動詞")) n++
        val past = raw.getOrNull(i + 1)?.part?.surface == "た"
        val next = raw.getOrNull(n)?.part
        if (past && next?.pos1 == "名詞" && next.pos2 !in setOf("非自立", "副詞可能", "代名詞") && next.surface !in PLACES_TO_GO) return false
        return true
    }

    private val WHO = setOf("先生", "友達", "友だち", "ともだち")
    private val EVENTS = listOf("会議", "会談", "大会", "試合", "式", "祭", "祭り", "まつり", "試験", "テスト", "イベント", "コンサート", "授業", "儀式", "選挙", "パーティー", "公演", "作業", "検査")
    private val WAYS = setOf("道", "山道", "通り", "坂", "坂道", "橋", "先")
    private val BY = setOf("バス", "電車", "車", "自転車", "飛行機", "船", "タクシー", "新幹線", "汽車", "バイク", "地下鉄", "馬", "みんな", "皆", "皆さん", "二人", "三人", "一人", "ふたり", "ひとり",
        "家族", "自分", "歩き", "全員", "急ぎ", "あと", "後", "人", "それ", "そこ", "ところ")
    private val PLACES_TO_GO = setOf("店", "お店", "国", "町", "街", "村", "場所", "所", "海", "山", "川", "島", "学校", "公園", "病院", "レストラン", "喫茶店", "映画館", "図書館", "大学",
        "美術館", "博物館", "動物園", "水族館", "温泉", "ホテル", "旅館", "城", "神社", "寺", "お寺", "駅", "都市", "人", "きり", "ばかり", "先", "道")

    /** The dictionary form of 行っ- for [reading]: 行く when it is read い-, 行う when おこな-; any other word keeps [lemma]. */
    fun goOrDo(text: String, lemma: String, reading: String?): String = when {
        reading == null || !text.startsWith("行っ") -> lemma
        lemma == "行う" && reading.startsWith("いっ") -> "行く"
        lemma == "行く" && reading.startsWith("おこなっ") -> "行う"
        else -> lemma
    }

    /** [p] of the verb read [lemma] in its dictionary form: 破れ of やぶれる → やぶれ. */
    private fun inflected(p: JaPart, lemma: String): JaPart {
        var k = 0
        while (k < p.surface.length && k < p.base.length && p.surface[k] == p.base[k]) k++
        val from = JaScript.hiragana(p.base.substring(k))
        val to = JaScript.hiragana(p.surface.substring(k))
        return if (from.all(JaScript::isKana) && to.all(JaScript::isKana) && lemma.endsWith(from)) p.read(lemma.dropLast(from.length) + to) else p
    }

    private fun context(raw: List<JaRaw>): List<JaRaw> {
        var out: MutableList<JaRaw>? = null
        fun put(i: Int, p: JaPart) { if (p != raw[i].part) (out ?: raw.toMutableList().also { out = it })[i] = JaRaw(raw[i].start, p) }
        fun part(k: Int) = raw.getOrNull(k)?.part
        fun surface(k: Int) = part(k)?.surface.orEmpty()
        for (i in raw.indices) {
            val p = raw[i].part
            /** The noun before が/は/も/の just before this word: 雨 for 雨が降る; an adverb may stand between. */
            fun subject(set: Set<String>): Boolean {
                for (k in i - 1 downTo maxOf(1, i - 4)) {
                    val s = surface(k)
                    if (s in setOf("を", "。", "、", "」")) return false
                    if (part(k)?.pos1 == "助詞" && s in setOf("が", "は", "も", "の")) return surface(k - 1) in set
                }
                return surface(i - 1) in set
            }
            when {
                USUAL[p.surface]?.let { it != p.reading?.let(JaScript::hiragana) } == true -> put(i, p.read(USUAL.getValue(p.surface)))
                p.base == "降りる" && p.surface == "降り" && subject(WEATHER) -> put(i, p.copy(base = "降る").read("ふり"))
                p.surface == "行っ" && p.base == "行う" && goes(raw, i) -> put(i, p.copy(base = "行く").read("いっ"))
                p.base == "開く" && p.reading?.startsWith("ヒラ") == true && subject(OPENS_ITSELF) ->
                    put(i, p.read("あ" + JaScript.hiragana(p.reading.drop(2))))
                p.base == "辛い" && p.reading?.startsWith("ツラ") == true && (surface(i + 1) in HOT || subject(HOT)) ->
                    put(i, p.read("から" + JaScript.hiragana(p.reading.drop(2))))
                p.pos1 == "動詞" && p.base in VERBS && !(p.base == "過ぎる" && subject(setOf("頭", "胸", "脳裏"))) -> put(i, inflected(p, VERBS.getValue(p.base)))
                p.base == "被る" && surface(i - 1) == "を" && surface(i - 2) in WORN -> put(i, inflected(p, "かぶる"))
                p.base == "空く" && p.reading?.startsWith("ス") == true && subject(FREE) -> put(i, inflected(p, "あく"))
                p.base == "空く" && p.reading?.startsWith("ア") == true && subject(EMPTY) -> put(i, inflected(p, "すく"))
                p.pos1 != "動詞" && p.surface + "|" + p.reading?.let(JaScript::hiragana) in NOUNS && p.pos2 != "接尾" &&
                    !(p.surface == "大分" && surface(i + 1) in setOf("県", "市", "駅", "空港")) &&
                    !(p.surface == "他" && surface(i - 1) in setOf("その", "自")) ->
                    put(i, p.read(NOUNS.getValue(p.surface + "|" + JaScript.hiragana(p.reading!!))))
                p.surface == "米" && p.reading == "ベイ" && p.pos2 != "接尾" && part(i + 1)?.pos1 == "助詞" -> put(i, p.read("こめ"))
                p.surface == "間" && p.reading == "マ" && surface(i + 1) in setOf("に", "は", "、", "も", "の") && i > 0 && part(i - 1)?.pos1 != "名詞" ->
                    put(i, p.read("あいだ"))
                p.surface == "来さ" && p.base == "来す" && surface(i + 1).startsWith("せ") -> put(i, p.copy(base = "来る").read("こさ"))
                p.surface == "角" -> {
                    val corner = surface(i + 1) == "を" && part(i + 2)?.base in TURNS || surface(i + 1) == "の" && surface(i + 2) in PLACES ||
                        surface(i + 1) == "に" && part(i + 2)?.base in setOf("ある", "立つ") || surface(i - 1) == "の" && surface(i - 2) in STREET
                    val horn = surface(i - 1) == "の" && surface(i - 2) in HORNED || part(i + 2)?.base == "生える"
                    if (horn) put(i, p.read("つの")) else if (corner) put(i, p.read("かど"))
                }
                p.surface == "市場" -> {
                    val buys = surface(i + 1) in setOf("で", "に", "へ", "が") && (i + 2..i + 4).any { part(it)?.base in GOES }
                    val food = surface(i - 1) in setOf("魚", "青果", "野菜", "朝", "青物", "生鮮")
                    if (food || buys && surface(i - 1) !in FINANCE && !(surface(i - 1) == "の" && surface(i - 2) in FINANCE)) put(i, p.read("いちば"))
                }
                p.surface == "空" -> {
                    val empty = surface(i + 1) == "の" && surface(i + 2) in HOLDS || surface(i + 1) in setOf("だ", "だっ", "です", "でし", "に") &&
                        surface(i - 1) in setOf("は", "が", "も", "を") && surface(i - 2) in HOLDS || surface(i + 1) == "っぽ"
                    if (empty) put(i, p.read("から"))
                }
                // 何です, 何の, 何と: なん before d, n and t; 何が, 何を stay なに.
                p.surface == "何" -> {
                    val next = part(i + 1)
                    if (next != null && (next.surface in setOf("です", "だ", "だっ", "でしょ", "でし", "だろ", "でも", "の", "て", "なの", "な") ||
                            next.surface == "と" && part(i + 2)?.base in setOf("言う", "いう", "呼ぶ"))) put(i, p.read("なん"))
                }
            }
        }
        return out ?: raw
    }
}
