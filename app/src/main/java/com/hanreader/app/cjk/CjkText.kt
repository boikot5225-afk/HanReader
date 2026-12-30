package com.hanreader.app.cjk

/** The other language's side of a pair and what to say about it: the wording of the card. */
internal data class CjkNote(val title: String?, val language: String, val word: String, val reading: String, val meaning: String)

/** [japanese]: the reader is in a Japanese book and sees the Chinese word; else the other way round. */
internal fun CjkPair.note(japanese: Boolean): CjkNote {
    val there = if (japanese) chineseMeaning else japaneseMeaning
    val here = if (japanese) japaneseMeaning else chineseMeaning
    return CjkNote(
        title = if (kind == PairKind.FALSE_FRIEND) "Ложный друг" else null,
        language = if (japanese) "По-китайски" else "По-японски",
        word = if (japanese) chinese else this.japanese,
        reading = if (japanese) pinyin else kana,
        meaning = when (kind) {
            PairKind.SAME -> "Значение то же"
            PairKind.PARTLY -> "Там: «$there». Совпадает не во всём"
            PairKind.FALSE_FRIEND -> "Там это «$there», а здесь «$here»"
        }
    )
}

/** «動 dòng → どう: китайское -ng в японском даёт долгий гласный.» One example of each rule at most. */
internal fun CjkPair.soundNotes(): List<String> = listOf(false, true).mapNotNull { long ->
    sounds.firstOrNull { it.longVowel == long }?.let {
        "${it.sign} ${it.pinyin} → ${it.kana}: " +
            if (long) "китайское -ng в японском чтении обычно даёт долгий гласный" else "китайское -n в японском чтении обычно даёт ん"
    }
}
