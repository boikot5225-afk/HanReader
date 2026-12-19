package com.hanreader.app

import com.hanreader.app.epub.BookLimits
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** ZIP with backup.json, books/ and card-images/<card id>.jpg. Legacy JSON is also accepted. */
object BackupArchive {
    private const val JSON = "backup.json"
    private const val BOOKS = "books/"
    private const val IMAGES = "card-images/"
    private const val MIB = 1024L * 1024

    internal data class Limits(
        val entries: Int = 20_000,
        val json: Long = 32 * MIB,
        val book: Long = BookLimits.MAX_FILE,
        val image: Long = 8 * MIB,
        val total: Long = 2048 * MIB
    )

    private fun invalid(detail: String): Nothing = throw BackupFormatException("Не удалось обработать копию. $detail")

    private fun checkBookName(name: String) {
        if (!BackupFormat.safeName(name) || name.any { it.isISOControl() } ||
            name == IMAGES.removeSuffix("/") || name.toByteArray().size > 255) {
            invalid("Неверное имя файла книги.")
        }
    }

    /** Enforce limits on actual bytes, including entries with no declared size. */
    private class Budget(val limits: Limits) {
        private val buffer = ByteArray(64 * 1024)
        private var remaining = limits.total
        private var entries = limits.entries

        fun copy(input: InputStream, output: OutputStream?, limit: Long, entry: ZipEntry? = null) {
            if (--entries < 0) invalid("Слишком много файлов в копии.")
            val crc = CRC32()
            var size = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                remaining -= n
                if (size > limit || remaining < 0) invalid("Превышен допустимый размер копии или файла в ней.")
                if (entry != null) crc.update(buffer, 0, n)
                output?.write(buffer, 0, n)
            }
            if (entry != null && (entry.crc != crc.value || entry.size != size)) invalid("Данные файла повреждены.")
        }

        fun manifest(input: InputStream, entry: ZipEntry? = null): Backup {
            val bytes = ByteArrayOutputStream()
            copy(input, bytes, limits.json, entry)
            return BackupFormat.decode(bytes.toString("UTF-8"))
        }
    }

    fun write(out: OutputStream, backup: Backup, booksDir: File, imagesDir: File? = null) {
        val limits = Limits()
        val budget = Budget(limits)
        // ZIP stores local DOS time. Keep the same 2000-01-01 midnight bytes as UTC
        // on every device, so changing time zones cannot look like a cloud edit.
        val cloudTime = if (backup.exportedAt == 0L) GregorianCalendar(2000, Calendar.JANUARY, 1).timeInMillis else null
        fun entry(name: String) = ZipEntry(name).apply { if (cloudTime != null) time = cloudTime }
        ZipOutputStream(out.buffered()).use { zip ->
            fun add(name: String, source: File, limit: Long) {
                if (!source.isFile || source.length() == 0L) invalid("В библиотеке отсутствует файл.")
                zip.putNextEntry(entry(name))
                source.inputStream().use { budget.copy(it, zip, limit) }
                zip.closeEntry()
            }
            backup.library?.books?.forEach { b ->
                checkBookName(b.fileName)
                add(BOOKS + b.fileName, File(booksDir, b.fileName), limits.book)
            }
            if (imagesDir != null) backup.cards.forEach { c ->
                val f = File(imagesDir, "${c.id}.jpg")
                if (f.isFile) add(IMAGES + f.name, f, limits.image)
            }
            // An incomplete export must never look like a valid backup without its pictures.
            zip.putNextEntry(entry(JSON))
            budget.copy(BackupFormat.encode(backup).byteInputStream(), zip, limits.json)
            zip.closeEntry()
        }
    }

    fun read(input: InputStream, tempDir: File): Backup = read(input, tempDir, Limits())

    internal fun read(input: InputStream, tempDir: File, limits: Limits): Backup {
        val stream = BufferedInputStream(input)
        stream.mark(2)
        val zipped = stream.read() == 'P'.code && stream.read() == 'K'.code
        stream.reset()
        val budget = Budget(limits)
        if (!zipped) {
            val backup = budget.manifest(stream)
            if (!backup.library?.books.isNullOrEmpty()) invalid("Для восстановления библиотеки нужен архив с книгами.")
            return backup
        }
        if (!tempDir.deleteRecursively() || !tempDir.mkdirs()) invalid("Не удалось подготовить временную папку.")
        var success = false
        try {
            // Unlike ZipInputStream, ZipFile rejects a missing central directory, e.g. after a
            // download cut short just before the optional card pictures.
            val archive = File.createTempFile("archive", ".zip", tempDir)
            val available = tempDir.usableSpace - 32 * MIB
            archive.outputStream().use {
                Budget(limits.copy(total = limits.total + 16 * MIB)).copy(stream, it, available)
            }
            val backup = try {
                ZipFile(archive).use { zip ->
                    if (zip.size() > limits.entries) invalid("Слишком много файлов в копии.")
                    val space = tempDir.usableSpace - 32 * MIB
                    unpack(zip, tempDir, Budget(limits.copy(total = minOf(limits.total, space))), archive)
                }
            } catch (_: java.util.zip.ZipException) {
                invalid("Архив ${BuildConfig.APP_NAME} повреждён.")
            }
            archive.delete()
            success = true
            return backup
        } finally {
            if (!success) tempDir.deleteRecursively()
        }
    }

    private fun unpack(zip: ZipFile, dir: File, budget: Budget, archive: File): Backup {
        val entries = zip.entries().asSequence().toList()
        if (entries.distinctBy { it.name }.size != entries.size) invalid("Повтор имени файла в архиве.")
        val manifest = zip.getEntry(JSON) ?: invalid("Это не файл резервной копии ${BuildConfig.APP_NAME}.")
        val backup = zip.getInputStream(manifest).use { budget.manifest(it, manifest) }
        val names = backup.library?.books.orEmpty().mapTo(HashSet()) { it.fileName }
        val ids = backup.cards.mapTo(HashSet()) { it.id }
        val files = HashMap<String, File>()
        val images = HashMap<Long, File>()
        for (entry in entries) {
            val name = entry.name
            if (entry.isDirectory || name == JSON) continue
            val target: File
            val limit: Long
            when {
                name.startsWith(BOOKS) -> {
                    val book = name.removePrefix(BOOKS)
                    checkBookName(book)
                    if (book !in names || book == archive.name) invalid("Лишняя книга в архиве.")
                    target = File(dir, book)
                    files[book] = target
                    limit = budget.limits.book
                }
                name.startsWith(IMAGES) -> {
                    val id = name.removePrefix(IMAGES).removeSuffix(".jpg").toLongOrNull() ?: continue
                    if (id !in ids || name != "$IMAGES$id.jpg") continue
                    target = File(File(dir, IMAGES).apply { mkdirs() }, "$id.jpg")
                    images[id] = target
                    limit = budget.limits.image
                }
                // ZipFile does not inflate ignored members.
                else -> continue
            }
            if (entry.size <= 0L) invalid("В копии есть пустой файл.")
            zip.getInputStream(entry).use { input ->
                target.outputStream().use { budget.copy(input, it, limit, entry) }
            }
        }
        if (files.keys != names) invalid("В копии отсутствует файл книги.")
        return backup.copy(bookFiles = files, cardImages = images)
    }
}
