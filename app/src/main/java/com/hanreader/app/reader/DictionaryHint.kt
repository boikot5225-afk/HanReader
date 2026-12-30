package com.hanreader.app.reader

/** The same sense feeds the quick view, full entry, review and saved card. */
internal data class DictionaryHint(val text: String?, val source: Source) {
    enum class Source { OWN, AI, NAME, CONTEXT, DICTIONARY, ALTERNATIVES, FALLBACK, MISSING }

    /** A first alternative is useful while reading, but cannot identify a card for grading. */
    val studyMeaning: String get() = when (source) {
        Source.OWN, Source.AI, Source.CONTEXT, Source.DICTIONARY -> text.orEmpty()
        Source.NAME, Source.ALTERNATIVES, Source.FALLBACK, Source.MISSING -> ""
    }

    val contextual: Boolean get() = source == Source.AI || source == Source.CONTEXT
    val russian: Boolean get() = source != Source.FALLBACK && source != Source.MISSING
}

/** [senses] is ordered by the language engine, including the occurrence-specific reading. */
internal fun dictionaryHint(
    own: String?, accepted: String?, name: String?, senses: List<String>, contextual: Boolean, oneSense: Boolean = false,
    fallback: () -> String?
): DictionaryHint {
    if (!own.isNullOrBlank()) return DictionaryHint(own, DictionaryHint.Source.OWN)
    if (!accepted.isNullOrBlank()) return DictionaryHint(accepted, DictionaryHint.Source.AI)
    if (!name.isNullOrBlank()) return DictionaryHint(name, DictionaryHint.Source.NAME)
    val first = senses.firstOrNull { it.isNotBlank() }
    if (first != null) return DictionaryHint(first, when {
        contextual -> DictionaryHint.Source.CONTEXT
        oneSense -> DictionaryHint.Source.DICTIONARY
        senses.any { it.isNotBlank() && it != first } -> DictionaryHint.Source.ALTERNATIVES
        else -> DictionaryHint.Source.DICTIONARY
    })
    val other = fallback()?.takeIf { it.isNotBlank() }
    return DictionaryHint(other, if (other == null) DictionaryHint.Source.MISSING else DictionaryHint.Source.FALLBACK)
}
