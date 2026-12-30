package com.hanreader.app.reader

import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.ReadingProfile
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.isHan

/** A known meaning uses the ordinary vocabulary. Only the reading channel needs an exception. */
internal const val MEANING_ONLY = "meaning"

/** Japanese stores a lemma behind the furigana. Chinese pinyin is never a vocabulary key. */
internal fun RToken.meaningMarked(words: Set<String>): Boolean =
    words.isNotEmpty() && kind == TokenKind.HAN && (text in words ||
        jaReading != null && ContextRules.key(pinyin).substringBefore('/') in words)

/** Classic layout reserves space by printed form, including inflections such as 食べた. */
internal fun meaningReadingForms(chapter: ChapterContent?, marked: Set<String>): Set<String> {
    if (chapter == null || marked.isEmpty()) return emptySet()
    return buildSet {
        for (block in chapter.blocks) if (block is ReaderBlock.Text) {
            for (token in block.tokens) if (token.meaningMarked(marked)) add(token.text)
        }
    }
}

/** Only offer to keep an actual reading of this unit, never of a larger expression. */
internal fun RToken.canKeepReading(word: String): Boolean =
    kind == TokenKind.HAN && when {
        jaReading != null -> !ruby.isNullOrEmpty() && (word == text || word == ContextRules.key(pinyin).substringBefore('/'))
        else -> word == text && text.any { it.isHan() } && pinyin.isNotBlank()
    }

/** Describe the active channels, not a guess about which gloss survived fading or clipping. */
internal fun dictionaryHelp(
    appearance: Appearance,
    temporary: Boolean,
    readingTitle: String?,
    known: Boolean,
    source: String?,
    name: Boolean,
    /** The meaning is known from Chinese ([throughChinese]). */
    clear: Boolean = false,
): String {
    val adaptive = appearance.profile == ReadingProfile.ADAPTIVE
    val mode = if (temporary) "Временная помощь" else appearance.profile?.title ?: "Мои настройки"
    val translation = when (appearance.gloss) {
        GlossMode.OFF -> "Перевод по нажатию"
        GlossMode.RECOMMENDED -> "Перевод для слов из рекомендаций"
        GlossMode.UNKNOWN -> when {
            name -> "Имена без перевода"
            known -> "Смысл знаком, перевод скрыт"
            clear -> "Смысл знаком по китайскому, перевод скрыт"
            source == ReaderViewModel.UNKNOWN -> "Перевод по отметке «Не знаю»"
            adaptive && appearance.glossFade -> "Перевод зависит от встреч со словом и ответов"
            else -> "Перевод для незнакомых слов"
        }
    }
    val reading = readingTitle?.replaceFirstChar { it.uppercase() } ?: return "$mode · $translation"
    val pronunciation = when (appearance.pinyinMode) {
        PinyinMode.OFF -> "$reading по нажатию"
        PinyinMode.ALL -> "$reading для всех слов, даже знакомых"
        PinyinMode.RECOMMENDED -> "$reading для слов из рекомендаций"
        PinyinMode.UNKNOWN -> when {
            name -> "$reading для незнакомых слов"
            source == MEANING_ONLY -> "$reading остаётся по отметке «Знаю смысл»"
            adaptive && known && source == null -> "$reading зависит от ответов на задания по произношению"
            adaptive && known && appearance.restoreFailedReading -> "$reading может вернуться после ошибки"
            known -> "Для знакомых слов чтение скрыто"
            else -> "$reading для незнакомых слов"
        }
    }
    return "$mode · $translation. $pronunciation."
}
