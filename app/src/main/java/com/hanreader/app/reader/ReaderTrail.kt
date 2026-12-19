package com.hanreader.app.reader

/** The last persisted anchor can lag the viewport during a scroll. */
internal fun visibleAnchor(
    saved: ReaderReturnPoint,
    chapter: Int,
    visible: List<WikiVisibleSpan>
): ReaderReturnPoint {
    if (saved.chapter == chapter && visible.any {
            it.block == saved.block && saved.charOffset in it.start until it.end
        }) return saved
    val first = visible.firstOrNull { it.start < it.end }
    return when {
        first != null -> ReaderReturnPoint(chapter, first.block, first.start)
        saved.chapter == chapter -> saved
        else -> ReaderReturnPoint(chapter, 0, 0)
    }
}

internal fun List<ReaderReturnPoint>.beforeJump(
    from: ReaderReturnPoint,
    to: ReaderReturnPoint? = null
): List<ReaderReturnPoint> =
    if (from == to || lastOrNull() == from) this else (takeLast(7) + from)

/** Use the existing bookmark excerpt as an anchor. Old bookmarks start at zero.
 * A non-unique or changed excerpt must never send a reader to an arbitrary occurrence. */
internal fun ReaderBlock?.bookmarkOffset(excerpt: String): Int {
    if (this !is ReaderBlock.Text || excerpt.isBlank()) return 0
    val source = text.replace('\n', ' ')
    val offset = source.indexOf(excerpt)
    return if (offset > 0 && source.indexOf(excerpt, offset + 1) < 0) offset else 0
}

internal fun bookmarkExcerpt(text: String, char: Int): String {
    val start = char.takeIf { it in text.indices && !text[it].isLowSurrogate() } ?: 0
    val excerpt = text.substring(start, start + minOf(60, text.length - start)).replace('\n', ' ')
    return if (excerpt.lastOrNull()?.isHighSurrogate() == true) excerpt.dropLast(1) else excerpt
}
