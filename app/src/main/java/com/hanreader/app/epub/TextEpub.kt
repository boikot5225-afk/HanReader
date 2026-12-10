package com.hanreader.app.epub

import java.io.File
import java.time.Instant
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes plain text as a reader-compatible EPUB with application metadata. */
internal object TextEpub {
    data class Chapter(val title: String, val paragraphs: List<String>)

    fun write(target: File, title: String, author: String, language: String, id: String,
              chapters: List<Chapter>, metadataPath: String, metadata: String) {
        fun xhtml(title: String, body: String) = """<?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="${xml(language)}">
            <head><title>${xml(title)}</title></head><body>$body</body></html>""".trimIndent()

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
                <dc:title>${xml(title)}</dc:title><dc:creator>${xml(author)}</dc:creator><dc:language>${xml(language)}</dc:language>
                <meta property="dcterms:modified">${Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)}</meta></metadata>
                <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest>
                <spine>$spine</spine></package>""".trimIndent())
            put("OEBPS/nav.xhtml", xhtml(title, """<nav epub:type="toc"><ol>$nav</ol></nav>"""))
            chapters.forEachIndexed { i, chapter ->
                val body = chapter.paragraphs.joinToString("\n") { "<p>${xml(it)}</p>" }
                put("OEBPS/chapter-${i + 1}.xhtml", xhtml(chapter.title, body))
            }
            put(metadataPath, metadata)
        }
    }

    private fun xml(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")
}
