package com.hanreader.app

import com.hanreader.app.es.EsVariant

enum class ScriptMode { AS_BOOK, SIMPLIFIED, TRADITIONAL }
data class BookWord(val bookId: Long, val word: String, val count: Int, val chapter: Int, val ignored: Boolean = false)
object AppearanceStore {
    val appearance = this
    val value = this
    val esVariant = EsVariant.ANY
}
data class WordCard(
    val translation: String, val language: String, val word: String, val reading: String,
    val example: String, val exampleTranslation: String, val intervalDays: Int
)
