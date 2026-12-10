package com.hanreader.app.media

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

/**
 * A transcript kept as a normal EPUB. The timings and the link to the recording on the phone live
 * inside the same file, so the reader opens it like any book and the player finds its places.
 */
data class MediaBook(
    val title: String,
    val language: String,
    /** content:// address of the recording (a persisted permission). */
    val uri: String,
    val video: Boolean,
    val durationMs: Long,
    val chapters: List<MediaChapter>,
    val id: String = UUID.randomUUID().toString(),
    val originalTranscript: String? = null
) {
    init { require(chapters.isNotEmpty() && UUID.fromString(id).toString() == id) }

    fun write(target: File) {
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            writeZip(tmp)
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
        } finally { tmp.delete() }
    }

    private fun writeZip(target: File) {
        val metadata = JSONObject().put("version", 1).put("id", id).put("title", title).put("language", language)
            .put("uri", uri).put("video", video).put("duration", durationMs)
            .put("chapters", JSONArray(chapters.map { c ->
                JSONObject().put("title", c.title).put("paragraphs", JSONArray(c.paragraphs.map { p ->
                    JSONObject().put("text", p.text).put("s", flat(p.sentences)).put("w", flat(p.words))
                }))
            }))
        val manifest = chapters.indices.joinToString("\n") { i ->
            """<item id="c$i" href="chapter-${i + 1}.xhtml" media-type="application/xhtml+xml"/>"""
        }
        val spine = chapters.indices.joinToString("") { """<itemref idref="c$it"/>""" }
        val nav = chapters.mapIndexed { i, c -> """<li><a href="chapter-${i + 1}.xhtml">${xml(c.title)}</a></li>""" }.joinToString("")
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
                <dc:title>${xml(title)}</dc:title><dc:creator>MAI-Transcribe</dc:creator><dc:language>${xml(language)}</dc:language>
                <meta property="dcterms:modified">${Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)}</meta></metadata>
                <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
                <spine>$spine</spine></package>""".trimIndent())
            put("OEBPS/nav.xhtml", xhtml(title, """<nav epub:type="toc"><ol>$nav</ol></nav>"""))
            chapters.forEachIndexed { i, c ->
                put("OEBPS/chapter-${i + 1}.xhtml", xhtml(c.title, c.paragraphs.joinToString("\n") { "<p>${xml(it.text)}</p>" }))
            }
            put(METADATA, metadata.toString())
            originalTranscript?.let { put(ORIGINAL, it) }
        }
    }

    private fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="${xml(language)}">
        <head><title>${xml(title)}</title></head><body>$body</body></html>""".trimIndent()

    companion object {
        private const val METADATA = "META-INF/amauta-media.json"
        private const val ORIGINAL = "META-INF/amauta-transcript.txt"
        private val filename = Regex("media-[a-f0-9-]{36}\\.epub")

        fun isMedia(name: String): Boolean = filename.matches(name)
        fun newFileName(): String = "media-${UUID.randomUUID()}.epub"

        fun read(file: File): MediaBook = ZipFile(file).use { zip ->
            val entry = requireNotNull(zip.getEntry(METADATA))
            val json = zip.getInputStream(entry).use {
                JSONObject(BookLimits.read(it, 64L * 1024 * 1024, "Данные записи").toString(Charsets.UTF_8))
            }
            require(json.getInt("version") == 1)
            val chapters = json.getJSONArray("chapters")
            MediaBook(json.getString("title"), json.getString("language"), json.getString("uri"), json.getBoolean("video"),
                json.getLong("duration"),
                List(chapters.length()) { i ->
                    val c = chapters.getJSONObject(i)
                    val ps = c.getJSONArray("paragraphs")
                    MediaChapter(c.getString("title"), List(ps.length()) { k ->
                        val p = ps.getJSONObject(k)
                        MediaParagraph(p.getString("text"), spans(p.getJSONArray("s")), spans(p.getJSONArray("w")))
                    })
                }, json.getString("id"), zip.getEntry(ORIGINAL)?.let { original ->
                    zip.getInputStream(original).use { BookLimits.read(it, 16L * 1024 * 1024, "Исходная расшифровка").toString(Charsets.UTF_8) }
                })
        }

        private fun flat(spans: List<MediaSpan>) = JSONArray().apply {
            for (s in spans) { put(s.start); put(s.end); put(s.t0); put(s.t1) }
        }

        private fun spans(a: JSONArray): List<MediaSpan> =
            List(a.length() / 4) { i -> MediaSpan(a.getInt(i * 4), a.getInt(i * 4 + 1), a.getLong(i * 4 + 2), a.getLong(i * 4 + 3)) }

        private fun xml(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;")
    }
}

/** A place in the recording: the sentence or word of paragraph [paragraph] of chapter [chapter]. */
data class MediaCue(val chapter: Int, val paragraph: Int, val span: MediaSpan)

/** All sentences of the book in time order, for finding what is heard now. */
class MediaTimeline(val book: MediaBook) {
    val sentences: List<MediaCue> = book.chapters.flatMapIndexed { c, ch ->
        ch.paragraphs.flatMapIndexed { p, para -> para.sentences.map { MediaCue(c, p, it) } }
    }.sortedBy { it.span.t0 }

    /** The sentence heard at [ms]: the last one started by then (or the first). */
    fun sentenceAt(ms: Long): Int {
        if (sentences.isEmpty()) return -1
        var lo = 0
        var hi = sentences.lastIndex
        var found = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sentences[mid].span.t0 <= ms) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }

    /** The word of sentence [index] heard at [ms], if any. */
    fun wordAt(index: Int, ms: Long): MediaSpan? {
        val cue = sentences.getOrNull(index) ?: return null
        val words = book.chapters[cue.chapter].paragraphs[cue.paragraph].words
        return words.lastOrNull { it.start >= cue.span.start && it.end <= cue.span.end && it.t0 <= ms && ms < maxOf(it.t1, it.t0 + 150) }
    }

    /** Keeps the last spoken position during gaps so the reader stays on the new page. */
    internal fun followOffset(index: Int, ms: Long): Int? {
        val cue = sentences.getOrNull(index) ?: return null
        val words = book.chapters[cue.chapter].paragraphs[cue.paragraph].words
        return words.lastOrNull { it.start >= cue.span.start && it.end <= cue.span.end && it.t0 <= ms }?.start ?: cue.span.start
    }

    /** The sentence holding character [char] of a paragraph, or the next one. */
    fun sentenceFor(chapter: Int, paragraph: Int, char: Int): Int {
        val i = sentences.indexOfFirst { it.chapter == chapter && it.paragraph == paragraph && it.span.end > char }
        if (i >= 0) return i
        return sentences.indexOfFirst { it.chapter > chapter || (it.chapter == chapter && it.paragraph > paragraph) }
    }
}
