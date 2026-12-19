package com.hanreader.app

import android.content.Context
import androidx.room.withTransaction
import com.hanreader.app.images.CardImageStore
import com.hanreader.app.lang.BookLanguages
import com.hanreader.app.lang.Languages
import com.hanreader.app.writing.HanziProgressStore
import com.hanreader.app.writing.WritingScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Keep old directories until the SQLite commit. The journal is outside evictable cache.
 * Recovery is idempotent even when interrupted between two renames. */
internal object RestoreSession {
    val lock = Mutex()
    private const val JOURNAL = "restore-journal"

    private fun File.move(dest: File) {
        check(renameTo(dest)) { "Не удалось переместить файл при восстановлении" }
    }

    private fun snapshot(context: Context, name: String): JSONObject = JSONObject().apply {
        context.getSharedPreferences(name, 0).all.forEach { (key, value) ->
            val type = when (value) {
                is Int -> "i"
                is Float -> "f"
                is Long -> "l"
                is Boolean -> "b"
                is String -> "s"
                else -> error("Неизвестный тип настройки")
            }
            put(type + key, value.toString())
        }
    }

    private fun undo(context: Context, name: String, values: JSONObject) {
        val editor = context.getSharedPreferences(name, 0).edit().clear()
        for (k in values.keys()) {
            val key = k.substring(1)
            val v = values.getString(k)
            when (k.first()) {
                'i' -> editor.putInt(key, v.toInt())
                'l' -> editor.putLong(key, v.toLong())
                'f' -> editor.putFloat(key, v.toFloat())
                'b' -> editor.putBoolean(key, v.toBoolean())
                's' -> editor.putString(key, v)
            }
        }
        check(editor.commit())
    }

    fun recover(context: Context) {
        val root = context.filesDir
        val work = File(root, JOURNAL)
        val manifest = File(work, "manifest")
        if (!manifest.exists()) return
        val state = JSONObject(manifest.readText())
        val db = LexiconDatabase.get(context).openHelper.writableDatabase
        val committed = db.query("SELECT token FROM amauta_restore WHERE id=1").use {
            it.moveToFirst() && it.getString(0) == state.getString("token")
        }
        if (!committed) {
            val dirs = state.getJSONObject("dirs")
            for (name in dirs.keys()) {
                val live = File(root, name)
                val old = File(work, "old-$name")
                if (old.exists() || !dirs.getBoolean(name)) {
                    check(live.deleteRecursively())
                    if (old.exists()) old.move(live)
                }
            }
            val prefs = state.getJSONObject("prefs")
            for (name in prefs.keys()) undo(context, name, prefs.getJSONObject(name))
        }
        check(manifest.delete())
        work.deleteRecursively()
        CardImageStore.bump()
        BookLanguages.changes.value++
    }

    suspend fun apply(context: Context, backup: Backup, rows: suspend () -> Unit) =
        withContext(Dispatchers.IO + NonCancellable) {
            lock.withLock {
                recover(context)
                val db = LexiconDatabase.get(context)
                val sql = db.openHelper.writableDatabase
                // A single transaction witness, independent of the versioned user tables.
                sql.execSQL("CREATE TABLE IF NOT EXISTS amauta_restore (id INTEGER PRIMARY KEY, token TEXT NOT NULL)")
                val token = UUID.randomUUID().toString()
                val root = context.filesDir
                val work = File(root, JOURNAL)
                check(work.deleteRecursively() && work.mkdirs())
                val dirs = JSONObject()
                val prefs = JSONObject()
                fun prepare(name: String, files: Map<String, File> = emptyMap()) {
                    dirs.put(name, File(root, name).exists())
                    val next = File(work, "new-$name")
                    check(next.mkdir())
                    files.forEach { (filename, file) ->
                        require(BackupFormat.safeName(filename) && file.isFile)
                        file.copyTo(File(next, filename))
                    }
                }
                fun remember(name: String) { prefs.put(name, snapshot(context, name)) }
                try {
                    prepare("card-images", backup.cardImages.mapKeys { "${it.key}.jpg" })
                    val tags = backup.library?.let { lib ->
                        remember("book_languages")
                        prepare("books", backup.bookFiles)
                        prepare("covers")
                        lib.books.associate { b ->
                            val file = backup.bookFiles.getValue(b.fileName)
                            b.id to BookLanguages.restoredTag(lib.languages[b.id]) {
                                runCatching { com.hanreader.app.epub.BookFiles.open(file) }.getOrNull()
                            }
                        }
                    }
                    val scripts = listOf(WritingScript.CHINESE to backup.hanzi, WritingScript.JAPANESE to backup.kanji)
                    scripts.forEach { (script, data) ->
                        if (data != null) {
                            prepare(script.inkDir)
                            remember(script.progressPrefs)
                            remember(script.partPrefs)
                        }
                    }
                    remember("word-history")
                    if (backup.transferJson != null) remember(com.hanreader.app.reader.TransferStore.NAME)
                    if (backup.appearanceJson != null) remember("reader_appearance")
                    remember("lexicon_learning_settings")
                    val state = JSONObject().put("token", token).put("dirs", dirs).put("prefs", prefs)
                    File(work, "pending").apply {
                        outputStream().use { it.write(state.toString().toByteArray()); it.fd.sync() }
                        move(File(work, "manifest"))
                    }
                    db.withTransaction {
                        rows()
                        for (name in dirs.keys()) {
                            val live = File(root, name)
                            if (live.exists()) live.move(File(work, "old-$name"))
                            File(work, "new-$name").move(live)
                        }
                        if (tags != null) BookLanguages.replaceAll(context, tags)
                        scripts.forEach { (script, data) ->
                            if (data != null) HanziProgressStore(context, script).restore(data)
                        }
                        backup.wordHistory?.let {
                            check(context.getSharedPreferences("word-history", 0).edit().putBoolean("enabled", it.enabled).commit())
                        }
                        backup.transferJson?.let { com.hanreader.app.reader.TransferStore.restore(context, it) }
                        backup.appearanceJson?.let { restoreAppearance(context, it) }
                        val settings = LearningSettingsStore(context)
                        backup.settings.filter { s -> Languages.ALL.any { it.tag == s.language } }
                            .forEach { settings.save(it, synchronous = true) }
                        sql.execSQL("INSERT OR REPLACE INTO amauta_restore VALUES(1, ?)", arrayOf<Any>(token))
                    }
                } finally {
                    if (File(work, "manifest").exists()) recover(context) else work.deleteRecursively()
                }
            }
        }
}
