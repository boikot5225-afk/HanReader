package com.hanreader.app.reader

import com.hanreader.app.ai.GeneratedChapter
import com.hanreader.app.ai.GeneratedText
import com.hanreader.app.ai.TextGenre
import com.hanreader.app.ai.TextLength
import com.hanreader.app.ai.TextSpec
import com.hanreader.app.epub.BookLimits
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A normal EPUB with enough metadata inside the same file to continue it after a backup or restart. */
internal data class GeneratedBook(val spec: TextSpec, val chapters: List<GeneratedChapter>, val id: String = UUID.randomUUID().toString()) {
    init { require(chapters.size in 1..MAX_CHAPTERS && UUID.fromString(id).toString() == id) }

    val title: String get() = chapters.first().title

    fun write(target: File) {
        val metadata = JSONObject().put("version", 1).put("id", id).put("language", spec.language).put("level", spec.level)
            .put("genre", spec.genre.name).put("length", spec.length.name).put("topic", spec.topic)
            .put("chapters", JSONArray(chapters.map(GeneratedText::writeChapter)))
        val manifest = chapters.indices.joinToString("\n") { i ->
            """<item id="c$i" href="chapter-${i + 1}.xhtml" media-type="application/xhtml+xml"/>"""
        }
        val spine = chapters.indices.joinToString("") { """<itemref idref="c$it"/>""" }
        val nav = chapters.mapIndexed { i, chapter ->
            """<li><a href="chapter-${i + 1}.xhtml">${xml(chapter.title)}</a></li>"""
        }.joinToString("")
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            fun put(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                compressedSize = size
                crc = CRC32().apply { update(mime) }.value
            })
            zip.write(mime)
            zip.closeEntry()
            put("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".trimIndent())
            put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:uuid:$id</dc:identifier>
                <dc:title>${xml(title)}</dc:title><dc:creator>DeepSeek</dc:creator><dc:language>${xml(spec.language)}</dc:language>
                <meta property="dcterms:modified">${Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)}</meta></metadata>
                <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
                <spine>$spine</spine></package>""".trimIndent())
            put("OEBPS/nav.xhtml", xhtml(title, """<nav epub:type="toc"><ol>$nav</ol></nav>"""))
            chapters.forEachIndexed { i, chapter ->
                val body = chapter.paragraphs.joinToString("\n") { "<p>${xml(it)}</p>" }
                put("OEBPS/chapter-${i + 1}.xhtml", xhtml(chapter.title, body))
            }
            put(METADATA, metadata.toString())
        }
    }

    private fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="${xml(spec.language)}">
        <head><title>${xml(title)}</title></head><body>$body</body></html>""".trimIndent()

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

        private fun xml(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;")
    }
}
