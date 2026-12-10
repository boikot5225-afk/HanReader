package com.hanreader.app.reader

import com.hanreader.app.ai.GeneratedChapter
import com.hanreader.app.ai.GeneratedText
import com.hanreader.app.ai.TextGenre
import com.hanreader.app.ai.TextLength
import com.hanreader.app.ai.TextSpec
import com.hanreader.app.epub.BookLimits
import com.hanreader.app.epub.TextEpub
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** A normal EPUB with enough metadata inside the same file to continue it after a backup or restart. */
internal data class GeneratedBook(val spec: TextSpec, val chapters: List<GeneratedChapter>, val id: String = UUID.randomUUID().toString()) {
    init { require(chapters.size in 1..MAX_CHAPTERS && UUID.fromString(id).toString() == id) }

    val title: String get() = chapters.first().title

    fun write(target: File) {
        val metadata = JSONObject().put("version", 1).put("id", id).put("language", spec.language).put("level", spec.level)
            .put("genre", spec.genre.name).put("length", spec.length.name).put("topic", spec.topic)
            .put("chapters", JSONArray(chapters.map(GeneratedText::writeChapter)))
        TextEpub.write(target, title, "DeepSeek", spec.language, id,
            chapters.map { TextEpub.Chapter(it.title, it.paragraphs) }, METADATA, metadata.toString())
    }

    companion object {
        const val MAX_CHAPTERS = 200
        private const val METADATA = "META-INF/amauta-generated-text.json"
        private val filename = Regex("generated-[a-f0-9-]{36}\\.epub")

        fun isGenerated(name: String): Boolean = filename.matches(name)

        fun read(file: File): GeneratedBook = ZipFile(file).use { zip ->
            val entry = requireNotNull(zip.getEntry(METADATA))
            val json = zip.getInputStream(entry).use {
                JSONObject(BookLimits.read(it, 12L * 1024 * 1024, "Данные текста").toString(Charsets.UTF_8))
            }
            require(json.getInt("version") == 1)
            val spec = TextSpec(json.getString("language"), json.getString("level"), TextGenre.valueOf(json.getString("genre")),
                TextLength.valueOf(json.getString("length")), json.getString("topic"))
            val chapters = json.getJSONArray("chapters")
            require(chapters.length() in 1..MAX_CHAPTERS)
            GeneratedBook(spec, List(chapters.length()) { GeneratedText.readChapter(chapters.getJSONObject(it)) }, json.getString("id"))
        }


    }
}
