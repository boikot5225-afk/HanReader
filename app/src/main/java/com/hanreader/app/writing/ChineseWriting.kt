package com.hanreader.app.writing

import android.content.Context
import com.hanreader.app.AppearanceStore
import com.hanreader.app.cjk.CjkBridgeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One line of assets/cjk/writing.tsv. [note]: what is drawn otherwise under the same code (海, 直); empty when nothing is. */
internal data class ChineseSign(val sign: String, val chinese: String, val pinyin: String, val strokes: Int, val chineseStrokes: Int,
    val note: String = "") {
    /** Written by hand the same way in both languages. The top dot of 文 differs between fonts only. */
    val same: Boolean get() = chinese == sign && note.isEmpty()
}

/**
 * What the reader's Chinese handwriting gives to Japanese. [profiles] is the progress of the Chinese trainer, only read here:
 * the Japanese one is earned by writing the sign once more, but without the lesson on how it is built.
 */
internal class ChineseWriting(private val signs: Map<String, ChineseSign>, private val profiles: Map<String, HanziProfile> = emptyMap()) {
    operator fun get(sign: String): ChineseSign? = signs[sign]

    /** Written from memory at least twice in Chinese, in its Chinese form. */
    fun written(sign: String): Boolean = signs[sign]?.let { profiles[it.chinese] }
        ?.let { it.goal != HanziGoal.Recognize && it.stage >= LearningStage.Consolidating && it.skill(HanziSkill.Memory).successes >= 2 } == true

    /** The hand knows the sign already: nothing to copy, it is enough to check it. */
    fun transfers(sign: String): Boolean = signs[sign]?.same == true && written(sign)

    /** The signs of one code drawn a little otherwise: 海 -> 海. */
    val close: Map<String, String> = signs.values.filter { it.chinese == it.sign && !it.same }.associate { it.sign to it.chinese }

    /** Signs to check first: those of [wanted] (the saved words), then by [level]; without the ones [started] in Japanese. */
    fun ready(wanted: Collection<String>, started: (String) -> Boolean, level: (String) -> String?): List<String> {
        val order = listOf("N5", "N4", "N3–N2", "N1")
        val own = wanted.toSet()
        return signs.keys.filter { transfers(it) && !started(it) }
            .sortedWith(compareByDescending<String> { it in own }.thenBy { order.indexOf(level(it)).takeIf { i -> i >= 0 } ?: order.size })
    }

    companion object {
        fun read(lines: Sequence<String>): Map<String, ChineseSign> = lines.filterNot { it.isBlank() || it.startsWith('#') }
            .mapNotNull { line ->
                val f = line.split('\t')
                if (f.size < 6) null else ChineseSign(f[0], f[1], f[2], f[3].toIntOrNull() ?: 0, f[4].toIntOrNull() ?: 0, f[5])
            }.associateByTo(LinkedHashMap()) { it.sign }

        /** Null when the app has no Chinese or «Связь с китайским» is off. */
        suspend fun load(context: Context): ChineseWriting? =
            if (!CjkBridgeStore.applies() || !AppearanceStore.appearance.value.cjkBridge) null
            else withContext(Dispatchers.IO) {
                ChineseWriting(context.applicationContext.assets.open("cjk/writing.tsv").bufferedReader().use { read(it.lineSequence()) },
                    HanziProgressStore(context.applicationContext, WritingScript.CHINESE).all())
            }
    }
}

/** How a drawing the Japanese model refused looks to the Chinese one, see [chineseHand]. */
internal data class ChineseHand(val check: HandwritingCheck, val accepted: Boolean)

/**
 * A sign refused by the Japanese model but right as a Chinese one. The same sign is accepted: the slant of the dot in 文 is no
 * mistake in Japanese either. A sign with another form stays refused, and the reader is told whose form it is.
 */
internal fun chineseHand(drawing: List<List<StrokePoint>>, attempt: HandwritingCheck, sign: ChineseSign?,
    model: List<List<StrokePoint>>?): ChineseHand? {
    if (attempt.passed || sign == null || model == null) return null
    val check = WholeHanziMatcher.check(drawing, model)
    return if (check.passed) ChineseHand(check, sign.same) else null
}

internal fun ChineseSign.wrongForm(): String =
    if (chinese == sign) "Так пишут в китайском. $note" else "Это китайский знак $chinese. В японском пишут $sign."
