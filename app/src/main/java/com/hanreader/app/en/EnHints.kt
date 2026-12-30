package com.hanreader.app.en

import java.io.InputStream

/**
 * Short Russian hints checked by hand (en/hints.tsv) for the words every page is made of: their first dictionary
 * sense is often rare (our «вариант hour», would «опоздает ли автобус»). See the head of the file for its lines.
 */
class EnHints private constructor(
    private val hints: Map<String, String>, private val usual: Map<String, String>,
    private val apart: Set<String>, private val rare: Set<String>, private val strong: Set<String>
) {
    /** [key]: word/part of speech, as in LexEntry.key. */
    fun of(key: String): String? = hints[key]
    /** The usual reading (word/part of speech) of a word [key] when nothing around decides. */
    fun usual(key: String): String? = usual[key]
    /** The usual reading also wins over an inflected homograph: feed, crew, fit are not fee, crow, fight. */
    fun strong(key: String): Boolean = key in strong
    /** «red scarf» is a dictionary entry, but in a book it is a scarf. */
    fun apart(phrase: String): Boolean = phrase in apart
    /** A reading that ordinary prose does not have: been «variant of bein». */
    fun rare(key: String): Boolean = key in rare

    companion object {
        val EMPTY = EnHints(emptyMap(), emptyMap(), emptySet(), emptySet(), emptySet())

        fun read(input: InputStream): EnHints = input.bufferedReader().useLines(::parse)

        fun parse(lines: Sequence<String>): EnHints {
            val hints = HashMap<String, String>()
            val usual = HashMap<String, String>()
            val apart = HashSet<String>()
            val rare = HashSet<String>()
            val strong = HashSet<String>()
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val f = line.split('\t')
                when (line[0]) {
                    '!' -> apart += f[0].drop(1)
                    '-' -> rare += f[0].drop(1)
                    '=' -> {
                        usual[f[0].drop(1)] = if ('/' in f[1]) f[1] else f[0].drop(1) + "/" + f[1]
                        if (f.getOrNull(2) == "!") strong += f[0].drop(1)
                    }
                    else -> { require(f.size == 2 && '/' in f[0]) { "Invalid English hint: $line" }; hints[f[0]] = f[1] }
                }
            }
            return EnHints(hints, usual, apart, rare, strong)
        }
    }
}

/** One short meaning from the Russian senses of a dictionary entry, for the line over the text. */
internal object EnGloss {
    private const val WORDS = "разг|амер|брит|англ|австрал|канад|канадск|ирл|шотл|книжн|поэт|устар|офиц|неисч|исч|матем|физ|хим|анат|мед|юр|воен|морск|мор|геогр|" +
        "полит|истор|ист|религ|церк|биол|зоол|орнитол|энтомол|ботан|бот|астрон|экон|эк|эл\\.-техн|техн|тех|муз|театр|спорт|спец|архит|строит|" +
        "горн|геометр|геом|геральд|кулин|игр|карт|карточн|шахм|жарг|сленг|вульг|груб|обсц|бран|презр|рекл|радио|перех|неперех|непер|перен|собир|фант|" +
        "антроп|редк|рег|диал|шутл|ирон|неодобр|пренебр|эвф|информ|комп|фин|торг|типогр|полигр|лингв|грамм|грам|филос|психол|псих|метеорол|мифол|" +
        "кино|авиа|ав|авт|тж|особ|сокр|ласк|детск|прост|проф|предик|субстантивир|вводн\\. сл|прям|миф|рад|сниж"
    private val label = Regex("^(?:\\([^)]*\\)\\s*|(?:$WORDS)\\.?(?=[\\s,])(?:[\\s,]|и(?=\\s))*(?:мн\\. ч\\.)?\\s*)+", RegexOption.IGNORE_CASE)
    private val number = Regex("\\s*\\[\\d+]")
    private val cyrillic = Regex("[а-яё]", RegexOption.IGNORE_CASE)
    private val latin = Regex("[A-Za-z]{2,}")
    private val reference = Regex("^(?:то же|о человеке$|вариант|сокращение от|см\\.|действие по знач|указывает на|форма прош|сравн\\. ст|в форме)", RegexOption.IGNORE_CASE)
    private val variant = Regex("вариант (?:написания )?([a-z][a-z' -]*)", RegexOption.IGNORE_CASE)

    fun short(senses: List<String>): String? = senses.firstNotNullOfOrNull(::one)

    /** «вариант lady» names the word that has the meaning. */
    fun variantOf(senses: List<String>): String? = senses.firstNotNullOfOrNull { variant.find(it)?.groupValues?.get(1)?.trim() }

    /** «вариант marrie», «то же»: names another word instead of a meaning. */
    fun isReference(gloss: String): Boolean = reference.containsMatchIn(gloss.replace(label, "")) || label.matches(gloss)

    private fun one(sense: String): String? {
        // Stress marks of the dictionary (уже́) are not part of the word.
        var s = sense.replace("\u0301", "").replace(number, "").trim()
        label.find(s)?.let { m -> if (m.range.last + 1 < s.length) s = s.substring(m.range.last + 1).trim() }
        if (reference.containsMatchIn(s)) return null
        var depth = 0
        val end = s.indices.firstOrNull { k ->
            when (s[k]) { '(' -> depth++; ')' -> depth-- }
            s[k] == ';' || s[k] == ',' && depth <= 0
        } ?: s.length
        s = s.substring(0, end)
        if (s.count { it == '(' } > s.count { it == ')' }) s = s.substring(0, s.lastIndexOf('('))
        if (s.length > 40 && '(' in s && s.indexOf('(') > 2) s = s.substring(0, s.indexOf('('))
        s = s.trim(' ', '.', ':', ',', '|')
        // «птица this bird has…»: the example ran into the meaning.
        latin.find(s)?.let { m -> s = s.substring(0, m.range.first).trim(' ', ',', ':', '(').takeIf { it.length > 3 } ?: return null }
        if (s.isEmpty() || !cyrillic.containsMatchIn(s)) return null
        return if (s.length <= 48) s else s.take(48).substringBeforeLast(' ').trim(' ', ',')
    }
}
