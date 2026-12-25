package com.hanreader.app.zh

import java.io.InputStream

/**
 * Dictionary readings corrected after readers had saved words (assets/zh/readings_before.tsv:
 * word \t before \t now), like 衣服 yī fú -> yī fu. The dictionary and new cards use the corrected one.
 * A saved card, a lookup and a paid context check keep what was written then, so they are
 * matched through this list: the word is the same, progress and answers stay.
 */
class ZhReadings private constructor(
    private val rows: Map<String, Pair<String, String>>, private val script: ZhScript
) {
    private fun row(word: String) = rows[word] ?: rows[script.toSimplified(word)]

    /** Today's reading of [word] for a [reading] saved earlier; any other reading stays as it is. */
    fun current(word: String, reading: String): String {
        val (before, now) = row(word) ?: return reading
        return when (reading) {
            before -> now
            joined(before) -> joined(now)
            else -> reading
        }
    }

    fun same(word: String, a: String, b: String): Boolean = a == b || current(word, a) == current(word, b)

    /**
     * The reading as it was before the corrections, for keys of stored answers. [reading] has one
     * space-separated part per word of [text], as in AiTerm.
     */
    fun before(text: String, reading: String): String {
        if (rows.isEmpty()) return reading
        val simplified = script.toSimplified(text)
        return reading.split(' ').joinToString(" ") { part ->
            byNow[part]?.firstOrNull { it in simplified }?.let { joined(rows.getValue(it).first) } ?: part
        }
    }

    private val byNow: Map<String, List<String>> = rows.entries.groupBy({ joined(it.value.second) }, { it.key })

    companion object {
        val EMPTY = ZhReadings(emptyMap(), ZhScript.NONE)

        /** The list in use once the Chinese engine has loaded. */
        @Volatile
        var current: ZhReadings = EMPTY

        private fun joined(reading: String) = reading.replace(" ", "")

        fun load(input: InputStream, script: ZhScript = ZhScript.NONE): ZhReadings =
            input.bufferedReader().useLines { lines ->
                ZhReadings(lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
                    .filter { it.size >= 3 }.associate { it[0] to (it[1] to it[2]) }, script)
            }
    }
}
