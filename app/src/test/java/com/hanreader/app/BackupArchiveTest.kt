package com.hanreader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Damaged backup files fail with a clear message and never write outside the temporary folder. */
class BackupArchiveTest {
    private val tmp = File(System.getProperty("java.io.tmpdir"), "hanreader-restore-test")

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    private fun read(bytes: ByteArray) = BackupArchive.read(bytes.inputStream(), tmp)

    @Test
    fun damagedFiles() {
        val notBackup = assertThrows(BackupFormatException::class.java) { read(zip("a.txt" to "x".toByteArray())) }
        assertTrue(notBackup.message!!, notBackup.message!!.contains(BuildConfig.APP_NAME))
        // Cut in the middle: a clear error, not a crash.
        val whole = zip("backup.json" to BackupFormat.encode(Backup(1, emptyList(), emptyList(), emptyList())).toByteArray())
        assertThrows(Exception::class.java) { read(whole.copyOf(whole.size / 2)) }
        assertThrows(BackupFormatException::class.java) { read("PK garbage".toByteArray()) }
        assertThrows(BackupFormatException::class.java) { read(ByteArray(0)) }
    }

    @Test
    fun bookNamesCannotEscape() {
        val json = BackupFormat.encode(Backup(1, emptyList(), emptyList(), emptyList())).toByteArray()
        assertThrows(BackupFormatException::class.java) { read(zip("backup.json" to json, "books/../../evil.txt" to "x".toByteArray())) }
        assertTrue(!File(tmp.parentFile, "evil.txt").exists())
    }

    @Test
    fun oldJsonStillReads() {
        val b = read(BackupFormat.encode(Backup(5, emptyList(), emptyList(), emptyList())).toByteArray())
        assertEquals(5L, b.exportedAt)
    }

    @Test
    fun cardPicturesTravelWithTheirCards() {
        val card = WordCard(id = 7, language = "zh", word = "银行", reading = "yín háng", translation = "банк", example = "", exampleTranslation = "")
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(20) { 1 }
        val images = File(tmp.parentFile, "hanreader-images-test").apply { deleteRecursively(); mkdirs() }
        File(images, "7.jpg").writeBytes(jpeg)
        File(images, "8.jpg").writeBytes(jpeg)
        val out = ByteArrayOutputStream()
        BackupArchive.write(out, Backup(1, listOf(card), emptyList(), emptyList()), File(tmp.parentFile, "no-books"), images)
        val back = read(out.toByteArray())
        assertEquals(setOf(7L), back.cardImages.keys)
        assertTrue(back.cardImages.getValue(7).readBytes().contentEquals(jpeg))
        // A picture of a card the copy does not have, or with a strange name, is ignored.
        val odd = read(zip("backup.json" to BackupFormat.encode(Backup(1, listOf(card), emptyList(), emptyList())).toByteArray(),
            "card-images/9.jpg" to jpeg, "card-images/../x.jpg" to jpeg))
        assertTrue(odd.cardImages.isEmpty())
    }

    @Test
    fun bothFormatsBoundMetadataAndRejectMissingBooks() {
        val backup = Backup(2, emptyList(), emptyList(), emptyList())
        val json = BackupFormat.encode(backup).toByteArray()
        val limits = BackupArchive.Limits(json = json.size.toLong() - 1)
        for (bytes in listOf(json, zip("backup.json" to json))) {
            assertThrows(BackupFormatException::class.java) { BackupArchive.read(bytes.inputStream(), tmp, limits) }
        }
        val library = LibraryBackup(listOf(BookEntity(1, "test", "", "book.txt", 1)), emptyList(), emptyList(), emptyList())
        val missing = BackupFormat.encode(backup.copy(library = library)).toByteArray()
        for (bytes in listOf(missing, zip("backup.json" to missing))) {
            assertThrows(BackupFormatException::class.java) { read(bytes) }
        }
    }

    @Test
    fun expandedFilesEntryCountAndSumAreBoundedAndFailuresRemoveTemporaryData() {
        val library = LibraryBackup(listOf(BookEntity(1, "test", "", "a.txt", 1)), emptyList(), emptyList(), emptyList())
        val card = WordCard(id = 7, language = "zh", word = "人", reading = "", translation = "человек", example = "", exampleTranslation = "")
        val json = BackupFormat.encode(Backup(2, listOf(card), emptyList(), emptyList(), library = library)).toByteArray()
        val data = ByteArray(120000)
        val bytes = zip("books/a.txt" to data, "backup.json" to json, "card-images/7.jpg" to data)
        val exact = BackupArchive.Limits(3, json.size.toLong(), 120000, 120000, 240000L + json.size)
        assertEquals(120000L, BackupArchive.read(bytes.inputStream(), tmp, exact).cardImages.getValue(7).length())
        for (limit in listOf(exact.copy(entries = 2), exact.copy(total = exact.total - 1),
            exact.copy(book = 119999), exact.copy(image = 119999))) {
            assertThrows(BackupFormatException::class.java) { BackupArchive.read(bytes.inputStream(), tmp, limit) }
            assertTrue(!tmp.exists())
        }
        assertThrows(BackupFormatException::class.java) { read(bytes.copyOf(bytes.size - 1)) }
    }
}
