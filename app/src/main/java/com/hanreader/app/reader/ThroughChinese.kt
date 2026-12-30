package com.hanreader.app.reader

import com.hanreader.app.cjk.CjkBridge
import com.hanreader.app.ja.JaEngine
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.zh.TokenKind

/**
 * Places «block:start» of a Japanese chapter whose meaning the reader knows from Chinese: 電話 after 电话.
 * Only the translation over them is left out; the furigana and the underline stay, and the word is not counted as known.
 *
 * Nothing is left out where the reader asked for help («Не знаю», an own meaning, a card in study), where the sentence
 * chose another sense, or where the checked translation differs from the dictionary's.
 */
internal fun throughChinese(
    chapter: ChapterContent, engine: JaEngine, bridge: CjkBridge, chinese: Set<String>, unknown: Set<String>,
    studied: Set<String>, ownMeanings: Set<String>, ownPlaces: Set<String>, glosses: ReaderGlosses
): Set<String> {
    if (chinese.isEmpty()) return emptySet()
    val out = HashSet<String>()
    chapter.blocks.forEachIndexed { bi, b ->
        val tokens = (b as? ReaderBlock.Text)?.tokens ?: return@forEachIndexed
        for (t in tokens) {
            if (t.kind != TokenKind.HAN || t.contextMeaning != null || t.phraseLemma != null) continue
            val lemma = ContextRules.key(t.pinyin).substringBefore('/').ifEmpty { t.text }
            if (!bridge.hasJapanese(lemma)) continue
            if (listOf(unknown, studied, ownMeanings).any { t.text in it || lemma in it }) continue
            val place = "$bi:${t.start}"
            if (place in ownPlaces || place in glosses.units || glosses.contextualSenses[bi]?.containsKey(t.start) == true) continue
            if (!bridge.clearThroughChinese(lemma, engine.lemmaReading(t), chinese)) continue
            val checked = glosses.values?.get("@$place")
            if (checked != null && !sharesMeaning(checked, listOfNotNull(engine.glossShort(t), engine.cardTranslation(lemma, t.jaReading)))) continue
            out += place
        }
    }
    return out
}

/** Two short translations have a word of one stem: «телефонный» and «телефон; разговор по телефону». */
internal fun sharesMeaning(a: String, others: List<String>): Boolean {
    fun stems(s: String) = Regex("[а-яё]{3,}").findAll(s.lowercase().replace('ё', 'е')).map { it.value.take(4) }.toSet()
    val mine = stems(a)
    return others.any { o -> stems(o).any { it in mine } }
}
