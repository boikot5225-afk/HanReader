package com.hanreader.app.diary

import com.hanreader.app.epub.BookLimits
import com.hanreader.app.epub.TextEpub
import com.hanreader.app.lang.Languages
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipFile

/** A private EPUB carries the editable entry and its current reading version through normal book backups. */
internal data class DiaryEntry(
    val language: String,
    val id: String = UUID.randomUUID().toString(),
    val date: Long = System.currentTimeMillis(),
    val title: String = "",
    val original: String = "",
    val query: String = "",
    val translations: List<DiaryTranslation> = emptyList(),
    val review: DiaryReview? = null,
    val nativeLanguage: DiaryLanguage = DiaryLanguage.RUSSIAN
) {
    init {
        require(language in Languages.ALL.map { it.tag } && UUID.fromString(id).toString() == id)
    }

    val fileName: String get() = "diary-$id.epub"
    val displayTitle: String get() = title.trim().ifBlank { "Запись без названия" }
    val currentReview: DiaryReview? get() = review?.takeIf { it.source == original }
    val readingText: String get() = currentReview?.render()?.text ?: original
    val isEmpty: Boolean get() = title.isBlank() && original.isBlank() && query.isBlank() && translations.isEmpty()

    fun write(target: File) {
        val metadata = JSONObject().put("version", 1).put("id", id).put("language", language)
            .put("date", date).put("title", title).put("original", original).put("query", query)
            .put("native_language", nativeLanguage.tag)
            .put("translations", JSONArray(translations.map { it.json() })).put("review", review?.json())
        val paragraphs = readingText.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val tmp = File.createTempFile("diary-", ".part", target.parentFile)
        try {
            TextEpub.write(tmp, displayTitle, "Дневник", language, id,
                listOf(TextEpub.Chapter(displayTitle, paragraphs)), METADATA, metadata.toString())
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            tmp.delete()
        }
    }

    companion object {
        private const val METADATA = "META-INF/amauta-diary.json"
        private val name = Regex("diary-[a-f0-9-]{36}\\.epub")
        fun isDiaryBook(fileName: String): Boolean = name.matches(fileName)
        fun isDiaryReading(fileName: String): Boolean = isDiaryBook(fileName) ||
            Languages.ALL.any { fileName == "diary-collection-${it.tag}.epub" }

        fun read(file: File): DiaryEntry = ZipFile(file).use { zip ->
            val item = requireNotNull(zip.getEntry(METADATA))
            val root = zip.getInputStream(item).use {
                JSONObject(BookLimits.read(it, BookLimits.MAX_ENTRY, "Запись дневника").toString(Charsets.UTF_8))
            }
            require(root.getInt("version") == 1)
            val translations = root.getJSONArray("translations")
            DiaryEntry(root.getString("language"), root.getString("id"), root.getLong("date"),
                root.getString("title"), root.getString("original"), root.getString("query"),
                List(translations.length()) { i ->
                    val translation = translations.getJSONObject(i)
                    DiaryTranslation.read(translation, translation.getString("source"))
                }, root.optJSONObject("review")?.let(DiaryReview::read), DiaryLanguage.fromTag(root.optString("native_language")))
                .also { require(it.fileName == file.name) }
        }
    }
}
