package com.hanreader.app.cjk

import com.hanreader.app.ja.JaScript

/**
 * How a Japanese word and the Chinese word of the same signs relate. [DISPUTED]: compared by hand as the same,
 * but DeepSeek sees a difference and nobody has settled it: never a reason to leave out a translation.
 */
enum class PairKind { SAME, PARTLY, FALSE_FRIEND, DISPUTED }

/** 安 ān -> あん: the Chinese final -n answers ん, -ng ([longVowel]) answers a long vowel. */
data class SoundMatch(val sign: String, val pinyin: String, val kana: String, val longVowel: Boolean)

/** One line of assets/cjk/pairs.tsv. The meanings are empty for [PairKind.SAME]: they are the same. */
data class CjkPair(
    val japanese: String, val kana: String, val chinese: String, val pinyin: String, val kind: PairKind,
    val japaneseMeaning: String = "", val chineseMeaning: String = "", val sounds: List<SoundMatch> = emptyList()
)

/** 照片 for 写真: what a Chinese speaker says, whatever the signs. [meaning] tells two such words of one word apart. */
data class UsualWord(val chinese: String, val pinyin: String, val meaning: String)

/**
 * Words and signs Japanese and Chinese share (tools/build_cjk_pairs.py, compared by hand).
 * A Japanese verb or adjective keeps its kana ending here: 笑う -> 笑, 美味しい -> 美味.
 * [forms]: a Japanese sign -> the simplified Chinese one, when they are drawn otherwise (気 -> 气).
 * [usual]: a Japanese word -> its kana -> the usual Chinese words. Only for the card: it never hides a translation.
 */
class CjkBridge(pairs: List<CjkPair>, val forms: Map<String, String>, val usual: Map<String, Map<String, List<UsualWord>>> = emptyMap()) {
    private val byJapanese = pairs.groupBy { it.japanese }
    // The file puts the closest pair of a Chinese word first.
    private val byChinese = HashMap<String, CjkPair>(pairs.size * 2).apply { for (p in pairs) putIfAbsent(p.chinese, p) }

    val pairs: Collection<CjkPair> get() = byJapanese.values.flatten()

    fun hasJapanese(word: String): Boolean = word in byJapanese

    /**
     * The pair of the dictionary form [word] read [reading]. 大家 is おおや «хозяин квартиры»: another reading is
     * another word, so without a match there is no pair. No reading: only a word with a single pair.
     */
    fun forJapanese(word: String, reading: String?): CjkPair? {
        val found = byJapanese[word] ?: return null
        if (reading.isNullOrBlank()) return found.singleOrNull()
        val kana = JaScript.hiragana(reading)
        return found.firstOrNull { JaScript.hiragana(it.kana) == kana }
    }

    /** The usual Chinese words for [word] read [reading]; another reading is another word, as in [forJapanese]. */
    fun usualChinese(word: String, reading: String?): List<UsualWord> {
        val found = usual[word] ?: return emptyList()
        if (reading.isNullOrBlank()) return found.values.singleOrNull().orEmpty()
        return found[JaScript.hiragana(reading)].orEmpty()
    }

    /**
     * [word] in simplified signs, as the Chinese dictionary has it, read [pinyin] on the page (null: any reading).
     * 都 dōu «все» is not 都 dū «столица». Tones are not compared: the page may have a neutral one.
     */
    fun forChinese(word: String, pinyin: String? = null): CjkPair? =
        byChinese[word]?.takeIf { pinyin.isNullOrBlank() || letters(pinyin) == letters(it.pinyin) }

    private fun letters(pinyin: String) =
        java.text.Normalizer.normalize(pinyin.lowercase(), java.text.Normalizer.Form.NFD).filter { it in 'a'..'z' }

    /** The meaning of the Japanese word is clear to a reader who knows the Chinese words [chinese]. */
    fun clearThroughChinese(word: String, reading: String?, chinese: Set<String>): Boolean {
        if (chinese.isEmpty()) return false
        val pair = forJapanese(word, reading) ?: return false
        return pair.kind == PairKind.SAME && pair.chinese in chinese
    }

    companion object {
        private fun rows(lines: Sequence<String>) = lines.filterNot { it.isBlank() || it.startsWith('#') }.map { it.split('\t') }

        fun read(pairs: Sequence<String>, forms: Sequence<String>, usual: Sequence<String> = emptySequence()) = CjkBridge(
            rows(pairs).mapNotNull(::pair).toList(),
            rows(forms).filter { it.size == 2 }.associateTo(LinkedHashMap()) { it[0] to it[1] },
            rows(usual).filter { it.size == 3 }.groupBy({ it[0] }, { f ->
                JaScript.hiragana(f[1]) to f[2].split(';').mapNotNull { w ->
                    w.split('|').takeIf { it.size == 3 }?.let { UsualWord(it[0], it[1], it[2]) }
                }
            }).mapValues { it.value.toMap() })

        private fun pair(f: List<String>): CjkPair? {
            if (f.size < 5) return null
            val kind = when (f[4]) { "=" -> PairKind.SAME; "~" -> PairKind.PARTLY; "!" -> PairKind.FALSE_FRIEND; "?" -> PairKind.DISPUTED; else -> return null }
            return CjkPair(f[0], f[1], f[2], f[3], kind, f.getOrNull(5).orEmpty(), f.getOrNull(6).orEmpty(),
                f.getOrNull(7).orEmpty().split(';').mapNotNull { s ->
                    s.split('|').takeIf { it.size == 4 }?.let { SoundMatch(it[0], it[1], it[2], it[3] == "ng") }
                })
        }
    }
}
