package com.hanreader.app.ja

import android.content.Context
import com.hanreader.app.es.SortedTsv
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** A JMdict entry: [word] as usually written, its [reading] in kana, Russian and English senses. */
data class JaEntry(val word: String, val reading: String, val pos: String, val common: Boolean, val russian: List<String>, val english: List<String>)

/** ja/dict.tsv (tools/build_ja_dict.py): every written form of an entry is a key. */
class JaDictionary(private val table: SortedTsv) {
    fun contains(key: String) = table.contains(key)

    fun entries(key: String): List<JaEntry> = table.get(key).orEmpty().mapNotNull { e ->
        val f = e.split('|')
        if (f.size < 6) null
        else JaEntry(f[0], f[1], f[2], f[3] == "1", f[4].split('¦').filter { it.isNotEmpty() }, f[5].split('¦').filter { it.isNotEmpty() })
    }

    /** The entries of a word on the page, the one read as [reading] first (上: うえ, かみ, じょう). */
    fun lookup(lemma: String, reading: String?): List<JaEntry> {
        val all = entries(lemma).ifEmpty { reading?.let(::entries).orEmpty().filter { it.reading == reading } }
        return if (reading == null) all else all.sortedBy { if (it.reading == reading) 0 else 1 }
    }

    companion object {
        fun read(input: InputStream) = JaDictionary(SortedTsv.read(input))

        /** Maps the dictionary from app storage (copied from the assets once per install); call on a background thread. */
        @Synchronized
        fun load(context: Context): JaDictionary {
            val app = context.applicationContext
            val manifest = app.assets.open("ja/manifest.json").bufferedReader().use { JSONObject(it.readText()) }
            require(manifest.getInt("format") == 1) { "Unsupported Japanese dictionary format" }
            val stamp = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            val directory = File(app.filesDir, "ja-$stamp")
            if (!directory.isDirectory) {
                app.filesDir.listFiles()?.filter { it.name.matches(Regex("ja-\\d+")) }?.forEach { it.deleteRecursively() }
                check(directory.mkdirs() || directory.isDirectory) { "Cannot create Japanese dictionary directory" }
            }
            val file = File(directory, "dict.tsv")
            if (!file.isFile || file.length() == 0L) {
                val temporary = File(directory, "dict.tsv.tmp")
                app.assets.open("ja/dict.tsv").use { input -> temporary.outputStream().use { input.copyTo(it) } }
                check(temporary.renameTo(file)) { "Cannot install Japanese dictionary" }
            }
            return JaDictionary(SortedTsv.map(file, File(directory, "dict.tsv.idx")))
        }
    }
}
