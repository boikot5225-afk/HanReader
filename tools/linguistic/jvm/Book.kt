package com.hanreader.app.epub

// Signature adapters for the book-analysis methods. The runner supplies paragraphs directly.
class EpubBlock { class Text(val text: String) }
class Chapter(val index: Int)
class BookSource(private val paragraphs: List<List<String>>) {
    val chapters = paragraphs.indices.map { Chapter(it) }
    fun blocks(i: Int) = paragraphs[i].map { EpubBlock.Text(it) }
}
class EpubTextStyle
