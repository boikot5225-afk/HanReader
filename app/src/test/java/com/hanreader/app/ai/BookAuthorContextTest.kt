package com.hanreader.app.ai

import com.hanreader.app.BookEntity
import com.hanreader.app.epub.EpubBook
import com.hanreader.app.epub.Fb2Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookAuthorContextTest {
    private fun epubAuthor(metadata: String): String {
        val file = File.createTempFile("authors", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun write(path: String, text: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
                write("META-INF/container.xml", """<container><rootfile full-path="book.opf"/></container>""")
                write("book.opf", """<package xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
                    <metadata><dc:title>Story</dc:title>$metadata</metadata>
                    <manifest><item id="x" href="x.xhtml"/></manifest><spine><itemref idref="x"/></spine>
                </package>""")
            }
            return EpubBook(file).use { it.author }
        } finally { file.delete() }
    }

    @Test fun epubDistinguishesAuthorsFromTranslatorsAndEditors() {
        assertEquals("Ada, Li", epubAuthor("""
            <dc:creator opf:role="trl">Translator</dc:creator>
            <dc:creator id="a">Ada</dc:creator><meta refines="#a" property="role">aut</meta>
            <dc:creator id="ed">Editor</dc:creator><meta refines="#ed" property="role">edt</meta>
            <dc:contributor opf:role="aut">Li</dc:contributor>
            <dc:creator>Ada</dc:creator><dc:contributor>Other</dc:contributor>
        """))
        assertEquals("Sam", epubAuthor("<creator>Sam</creator>"))
        assertEquals("", epubAuthor("""<dc:creator opf:role="trl">Translator</dc:creator>"""))
    }

    @Test fun fb2UsesOnlyBookAuthorsAndKeepsNicknames() {
        val text = """<FictionBook><description><title-info>
            <author><first-name>Ada</first-name><last-name>May</last-name></author>
            <author><nickname>Li</nickname></author><author><nickname>Li</nickname></author>
            <translator><nickname>Chen</nickname></translator>
        </title-info><document-info><author><nickname>Editor</nickname></author></document-info>
        </description><body><section><p>Text</p></section></body></FictionBook>"""
        Fb2Book(text.toByteArray(), "fb").use { assertEquals("Ada May, Li", it.author) }
    }

    @Test fun onlyOptedInTitleAndAuthorAreSentWithoutBreakingUnicode() {
        val book = BookEntity(title = " Novel ", author = " Ada, Li ", fileName = "private-1984.epub", chapterCount = 5)
        val enabled = AiConfig(shareBookInfo = true)
        assertNull(bookContext(book, AiConfig()))
        assertEquals("Novel — Ada, Li", bookContext(book, enabled))
        assertNull(bookContext(book.copy(title = "", author = "  "), enabled))
        val name = "a".repeat(159)
        assertEquals(name, bookContext(book.copy(title = "", author = name + "𠀀"), enabled))
    }
}
