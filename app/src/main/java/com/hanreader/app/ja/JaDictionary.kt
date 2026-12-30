package com.hanreader.app.ja

import android.content.Context
import com.hanreader.app.es.SortedTsv
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * A JMdict entry: [word] as usually written, its [reading] in kana, Russian and English senses; [jlpt] 1 = N5 … 5 = N1, 0 = not listed.
 * [machineRussian]: JMdict has no Russian here, [russian] is DeepSeek's translation of the English (tools/translate_ja_meanings.py).
 */
data class JaEntry(val word: String, val reading: String, val pos: String, val common: Boolean, val russian: List<String>, val english: List<String>,
                   val jlpt: Int = 0, val machineRussian: Boolean = false)

/**
 * Short Russian hints checked by hand (ja/hints.tsv) for frequent words whose first dictionary sense misleads: 空 «наизусть» → «небо».
 * A hint is for the entry chosen for the word on the page, never for its homonyms below it.
 * Lines: word \t reading \t hint; or a word in kana \t =the entry meant \t (はく =履く, not 伯 «граф»);
 * or ~word, for that spelling only, when several entries share a kana heading (要る and 居る are both いる).
 */
class JaHints private constructor(private val hints: Map<String, String>, private val meant: Map<String, String>) {
    fun of(lemma: String, e: JaEntry): String? = hints["~" + lemma + "|" + e.reading] ?: hints[e.word + "|" + e.reading]
    fun meant(kana: String): String? = meant[kana]

    companion object {
        val EMPTY = JaHints(emptyMap(), emptyMap())
        fun read(input: InputStream): JaHints {
            val hints = HashMap<String, String>()
            val meant = HashMap<String, String>()
            input.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank() || line.startsWith("#")) continue
                    val f = line.split('\t')
                    if (f.size == 2 && f[1].startsWith("=")) meant[f[0]] = f[1].drop(1)
                    else if (f.size == 3) hints[f[0] + "|" + f[1]] = f[2]
                }
            }
            return JaHints(hints, meant)
        }
    }
}

/** ja/dict.tsv (tools/build_ja_dict.py): every written form of an entry is a key. [jlpt]: ja/jlpt.tsv, the keys of listed words. */
class JaDictionary(private val table: SortedTsv, val jlpt: Map<String, Int> = emptyMap(), val hints: JaHints = JaHints.EMPTY,
                   val grammar: JaGrammar = JaGrammar.EMPTY) {
    fun contains(key: String) = table.contains(key) || JaGrammar.isKey(key) && grammar[key] != null

    fun entries(key: String): List<JaEntry> = if (JaGrammar.isKey(key)) listOfNotNull(grammar[key]?.let {
        JaEntry(key, it.kana, "констр.", true, listOf(it.meaning), emptyList(), it.level)
    }) else table.get(key).orEmpty().mapNotNull { e ->
        val f = e.split('|')
        if (f.size < 6) null
        else JaEntry(f[0], f[1], f[2], f[3] == "1", f[4].split('¦').filter { it.isNotEmpty() }, f[5].split('¦').filter { it.isNotEmpty() },
            f.getOrNull(6)?.toIntOrNull() ?: 0, f.getOrNull(7) == "ai")
    }

    /** The entries of a word on the page, the one read as [reading] first (上: うえ, かみ, じょう). */
    fun lookup(lemma: String, reading: String?): List<JaEntry> {
        val all = entries(lemma).ifEmpty { reading?.let(::entries).orEmpty().filter { it.reading == reading } }
        return if (reading == null) all else all.sortedBy { if (it.reading == reading) 0 else 1 }
    }

    companion object {
        fun read(input: InputStream, jlpt: InputStream? = null, hints: InputStream? = null, grammar: InputStream? = null) =
            JaDictionary(SortedTsv.read(input), jlpt?.let(::readJlpt).orEmpty(), hints?.use(JaHints::read) ?: JaHints.EMPTY,
                grammar?.use(JaGrammar::read) ?: JaGrammar.EMPTY)

        private fun readJlpt(input: InputStream): Map<String, Int> = input.bufferedReader().useLines { lines ->
            lines.mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { (k, v) -> v.toIntOrNull()?.let { k to it } } }.toMap(HashMap())
        }

        /** Maps the dictionary from app storage (copied from the assets once per install); call on a background thread. */
        @Synchronized
        fun load(context: Context): JaDictionary {
            val app = context.applicationContext
            val manifest = app.assets.open("ja/manifest.json").bufferedReader().use { JSONObject(it.readText()) }
            require(manifest.getInt("format") == 2) { "Unsupported Japanese dictionary format" }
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
            return JaDictionary(SortedTsv.map(file, File(directory, "dict.tsv.idx")), app.assets.open("ja/jlpt.tsv").use(::readJlpt),
                app.assets.open("ja/hints.tsv").use(JaHints::read), app.assets.open("ja/grammar.tsv").use(JaGrammar::read))
        }
    }
}
