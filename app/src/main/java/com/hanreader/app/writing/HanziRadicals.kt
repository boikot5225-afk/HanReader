package com.hanreader.app.writing

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One written form of a Kangxi radical; [name] is its traditional Russian name, with the place of a positional form. */
internal data class HanziRadical(val form: String, val number: Int, val name: String)

/** The 214 Kangxi radicals with the forms used in the component data (assets/hanzi/radicals.tsv). */
internal class HanziRadicals private constructor(private val byForm: Map<String, HanziRadical>) {
    operator fun get(form: String): HanziRadical? = byForm[form]

    /** All forms of the same radical: 水, 氵, 氺. */
    fun forms(number: Int): List<String> = byForm.values.filter { it.number == number }.map { it.form }

    companion object {
        val EMPTY = HanziRadicals(emptyMap())

        fun read(lines: Sequence<String>) = HanziRadicals(lines.filterNot { it.startsWith('#') || it.isBlank() }.mapNotNull { line ->
            val row = line.split('\t')
            val number = row.getOrNull(1)?.toIntOrNull()
            if (row.size < 3 || number == null || row[0].isEmpty() || row[2].isBlank()) null
            else HanziRadical(row[0], number, row[2])
        }.associateBy { it.form })

        private val loadLock = Mutex()
        private val cached = java.util.EnumMap<WritingScript, HanziRadicals>(WritingScript::class.java)

        suspend fun load(context: Context, script: WritingScript = WritingScript.CHINESE): HanziRadicals = withContext(Dispatchers.IO) {
            loadLock.withLock {
                cached[script] ?: context.applicationContext.assets.open(script.radicalsAsset).bufferedReader()
                    .use { read(it.lineSequence()) }.also { cached[script] = it }
            }
        }
    }
}
