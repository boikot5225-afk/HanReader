package com.hanreader.app.reader

import com.hanreader.app.zh.TokenKind

internal fun ReaderBlock?.sourceOffset(char: Int): Int {
    if (this !is ReaderBlock.Text || text.isEmpty()) return 0
    val i = char.coerceIn(0, text.lastIndex)
    return if (i > 0 && text[i].isLowSurrogate() && text[i - 1].isHighSurrogate()) i - 1 else i
}

/** Spaces at a line break have no drawn box. Find the nearest word without changing the saved offset. */
internal fun ReaderBlock.Text.drawnOffset(char: Int): Int {
    if (text.getOrNull(char)?.isWhitespace() != true) return char
    var i = char
    while (i < text.length && text[i].isWhitespace()) i++
    if (i < text.length) return i
    return text.indexOfLast { !it.isWhitespace() }.coerceAtLeast(0)
}

/** Count only words on the previous screen which have now passed the top edge. A fling
 * across several screens is not evidence that the intervening paragraphs were read. */
internal fun scrollCharsPassed(
    blocks: List<ReaderBlock>,
    shown: List<WikiVisibleSpan>,
    block: Int,
    char: Int
): Int {
    var count = 0
    for (span in shown) {
        val end = when {
            span.block < block -> span.end
            span.block == block -> minOf(span.end, char)
            else -> continue
        }
        if (end <= span.start) continue
        val tokens = (blocks.getOrNull(span.block) as? ReaderBlock.Text)?.tokens ?: continue
        // Offsets in the middle of a long paragraph should not rescan its entire prefix.
        val index = tokens.binarySearchBy(span.start) { it.start }
        var i = if (index < 0) -index - 1 else index
        while (i < tokens.size && tokens[i].start < end) {
            val token = tokens[i++]
            if (token.kind == TokenKind.HAN && token.end <= end) count += token.text.length
        }
    }
    return count
}
