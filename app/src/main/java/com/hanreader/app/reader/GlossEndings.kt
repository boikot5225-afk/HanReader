package com.hanreader.app.reader

import com.hanreader.app.ja.JaEngine
import com.hanreader.app.lang.LanguageModule

/** What is written over a word: its meaning with what the endings add, «не приходить»; «=нет» stands instead of it. */
internal fun withPrefix(prefix: String?, gloss: String): String = when {
    prefix == null || gloss.isBlank() -> gloss
    prefix.startsWith('=') -> prefix.drop(1)
    gloss.startsWith("$prefix ") -> gloss
    else -> "$prefix $gloss"
}

/** The Russian text denies already, or its first word is itself a refusal: 言わない «молчать», いない «отсутствовать». */
private val DENIES = Regex("(?:^|[^а-яё])(?:не(?!с(?:т[иь]|[ёеу]|л)|рв|жн|б[оае]|дел|фт|мец)|ни(?=[^а-яё]|$|к[тоа]|ч[ет]|где)|без|бес(?!ед)|отсутств|отказ|молч|переста|прекра[щт]|избега|пропус|лиш|мало|едва|вряд)")

/**
 * A meaning chosen for this very place, mostly by DeepSeek: 火がつきません «зажигаться ·». It is often the bare dictionary form, and then the
 * page would say the opposite. «Не» is added only to an infinitive or to words of the [dictionary] itself, and only where no denial stands.
 */
internal fun withDenial(prefix: String?, gloss: String, dictionary: () -> String?): String {
    if (prefix == null || gloss.isBlank()) return gloss
    val words = prefix.removePrefix("=").split(' ')
    if (words.none { it == "не" || it == "нет" || it == "нельзя" }) return gloss
    val text = gloss.removeSuffix(" ·").trim().lowercase()
    if (DENIES.containsMatchIn(text) || text.substringBefore(' ') == words[0]) return gloss
    val first = text.split(' ', ',', ';').first()
    val bare = first.length > 3 && listOf("ть", "ться", "ти", "тись", "чь", "чься").any(first::endsWith) || first == "есть"
    fun same(a: String) = a.commonPrefixWith(first).length >= maxOf(4, minOf(a.length, first.length) - 3)
    val usual = bare || first.length > 3 && dictionary().orEmpty().lowercase().split(Regex("[^а-яё]+")).any { it.length > 3 && same(it) }
    return if (usual) withPrefix(prefix, gloss) else gloss
}

/** [glosses] with «не» given back to the meanings chosen for one place of the page, see [withDenial]. */
internal fun withDenials(glosses: Map<String, String>, blocks: List<ReaderBlock>, engine: LanguageModule): Map<String, String> {
    if (engine !is JaEngine) return glosses
    val changed = HashMap<String, String>()
    blocks.forEachIndexed { b, block ->
        (block as? ReaderBlock.Text)?.tokens?.forEach { t ->
            val prefix = t.glossPrefix ?: return@forEach
            val key = "@$b:${t.start}"
            val gloss = glosses[key] ?: return@forEach
            val denied = withDenial(prefix, gloss) { engine.wholeMeaning(t.pinyin, engine.lemmaReading(t)) }
            if (denied != gloss) changed[key] = denied
        }
    }
    return if (changed.isEmpty()) glosses else glosses + changed
}
