package com.hanreader.app.reader

import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.PreparedText
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.TokenKind

/**
 * A stand-in module for language-neutral tests (word history): words are runs of letters and the
 * forms «hablo», «hablamos» share the lemma «hablar», so joining forms is tested without a dictionary.
 */
internal object FormsTestModule : LanguageModule {
    override val info = Languages.CHINESE
    override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText = { text ->
        PreparedText(text, text, Regex("\\p{L}+|\\s+|[^\\p{L}\\s]").findAll(text).map {
            val kind = when {
                it.value.first().isLetter() -> TokenKind.HAN
                it.value.isBlank() -> TokenKind.SPACE
                else -> TokenKind.PUNCT
            }
            RToken(it.value, "", kind, it.range.first, it.range.last + 1, true)
        }.toList())
    }
    override fun lemma(word: String): String = word.lowercase().let { if (it.startsWith("habl")) "hablar" else it }
    override fun glossShort(word: String, reading: String?): String? = null
    override fun cardTranslation(word: String, reading: String?): String? = null
}
