package com.hanreader.app.writing

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class HanziStructure(val operator: Char, val label: String, val arity: Int = 2) {
    LeftRight('⿰', "Лево — право"), TopBottom('⿱', "Верх — низ"),
    ThreeAcross('⿲', "Три части по горизонтали", 3), ThreeDown('⿳', "Три части по вертикали", 3),
    Enclosure('⿴', "Окружение"), OpenBelow('⿵', "Открыто снизу"),
    OpenAbove('⿶', "Открыто сверху"), OpenRight('⿷', "Открыто справа"),
    UpperLeft('⿸', "Полуокружение сверху слева"), UpperRight('⿹', "Полуокружение сверху справа"),
    LowerLeft('⿺', "Полуокружение снизу слева"), Overlay('⿻', "Пересечение");

    companion object {
        fun forOperator(operator: Char) = entries.firstOrNull { it.operator == operator }
    }
}

internal data class HanziPart(val ids: String, val children: List<HanziPart> = emptyList()) {
    val isKnown: Boolean get() = '？' !in ids && '?' !in ids
}

internal data class HanziComponentRoles(val semantic: String, val phonetic: String)

internal data class HanziStructureEntry(
    val sign: String,
    val tree: HanziPart?,
    val radical: String,
    val strokeComponents: List<Int?>,
    val chiseFallback: Boolean = false,
) {
    val structure get() = tree?.ids?.firstOrNull()?.let(HanziStructure::forOperator)
    val parts get() = tree?.children.orEmpty()
    val roles get() = verifiedRoles[sign]

    fun strokesFor(part: Int): List<Int> = strokeComponents.indices.filter { strokeComponents[it] == part }
}

/** A small explicit set of phonosemantic analyses, checked against the source's separate etymology field. */
private val verifiedRoles = mapOf(
    "湖" to HanziComponentRoles("氵", "胡"), "糊" to HanziComponentRoles("米", "胡"),
    "蝴" to HanziComponentRoles("虫", "胡"), "葫" to HanziComponentRoles("艹", "胡"),
    "清" to HanziComponentRoles("氵", "青"), "情" to HanziComponentRoles("忄", "青"),
    "请" to HanziComponentRoles("讠", "青"), "請" to HanziComponentRoles("言", "青"),
    "晴" to HanziComponentRoles("日", "青"), "睛" to HanziComponentRoles("目", "青"),
    "病" to HanziComponentRoles("疒", "丙"), "议" to HanziComponentRoles("讠", "义"),
)

/** Modern positional forms, independent of etymological functions. */
internal val positionalForms = mapOf(
    "水" to mapOf("氵" to "слева"), "心" to mapOf("忄" to "слева", "⺗" to "снизу"),
    "手" to mapOf("扌" to "слева"), "人" to mapOf("亻" to "слева"),
    "言" to mapOf("讠" to "слева", "訁" to "слева"), "食" to mapOf("饣" to "слева", "飠" to "слева"),
    "犬" to mapOf("犭" to "слева"), "衣" to mapOf("衤" to "слева"),
)

internal data class HanziContrast(val signs: List<String>, val difference: String, val marks: Map<String, Set<Int>>)

internal val hanziContrasts = listOf(
    HanziContrast(listOf("未", "末", "朱"), "Сравни две горизонтали вверху. У 未 длиннее нижняя, у 末 верхняя. У 朱 сверху есть откидная.",
        mapOf("未" to setOf(0, 1), "末" to setOf(0, 1), "朱" to setOf(0, 1, 2))),
    HanziContrast(listOf("己", "已", "巳"), "Сравни, откуда начинается вертикаль последней черты. У 己 она низкая, у 已 поднимается выше, у 巳 замыкает верх.",
        mapOf("己" to setOf(2), "已" to setOf(2), "巳" to setOf(2))),
    HanziContrast(listOf("辨", "辩", "瓣"), "Сравни середину. У 辨 две отдельные черты, у 辩 стоит 讠, у 瓣 стоит 瓜.",
        mapOf("辨" to setOf(7, 8), "辩" to setOf(7, 8), "瓣" to setOf(7, 8, 9, 10, 11))),
)

internal class HanziComponents private constructor(private val entries: Map<String, HanziStructureEntry>) {
    private val byPart = entries.values.flatMap { entry ->
        entry.parts.filter { it.isKnown }.map { it.ids to entry }.distinct()
    }.groupBy({ it.first }, { it.second })
    private val byPhonetic = entries.values.filter { it.roles != null }.groupBy { it.roles?.phonetic }

    operator fun get(sign: String): HanziStructureEntry? = entries[sign]

    fun graphicFamily(part: String, familiar: Set<String>): List<HanziStructureEntry> =
        prioritize(byPart[part].orEmpty(), familiar)

    fun phoneticFamily(component: String, familiar: Set<String>): List<HanziStructureEntry> =
        prioritize(byPhonetic[component].orEmpty(), familiar)

    fun similarCandidates(sign: String, familiar: Set<String>): List<String> {
        val source = entries[sign] ?: return emptyList()
        val related = source.parts.filter(HanziPart::isKnown).flatMap { byPart[it.ids].orEmpty() }.distinct()
        return prioritize(related.filter { entry -> entry.sign != sign && entry.structure == source.structure &&
            kotlin.math.abs(entry.strokeComponents.size - source.strokeComponents.size) <= 1 }, familiar).take(6).map { it.sign }
    }

    private fun prioritize(candidates: List<HanziStructureEntry>, familiar: Set<String>) =
        candidates.sortedWith(compareByDescending<HanziStructureEntry> { it.sign in familiar }
            .thenBy { it.strokeComponents.size }.thenBy { it.sign })

    companion object {
        fun read(lines: Sequence<String>, chise: Map<String, String> = emptyMap()): HanziComponents =
            HanziComponents(lines.filterNot { it.startsWith('#') }.mapNotNull { line ->
            val row = line.split('\t', limit = 4)
            if (row.size != 4) return@mapNotNull null
            val (sign, ids, radical, map) = row
            val tree = parseIds(ids)
            val strokes = map.split(',').map { path ->
                path.substringBefore('.').toIntOrNull()?.takeIf { it in tree?.children.orEmpty().indices }
            }
            // 行 encloses 圭 in the source analysis. The writing layout is 彳 · 圭 · 亍.
            if (sign == "街" && strokes.size == 12) HanziStructureEntry(sign, parseIds("⿲彳圭亍"), radical,
                List(12) { if (it < 3) 0 else if (it < 9) 1 else 2 })
            else if (tree?.isKnown != true && chise[sign] != null) {
                val alternate = chise[sign]?.let(::parseIds)
                if (alternate != null) HanziStructureEntry(sign, alternate, radical, List(strokes.size) { null }, chiseFallback = true)
                else HanziStructureEntry(sign, tree, radical, strokes)
            }
            else HanziStructureEntry(sign, tree, radical, strokes)
        }.associateBy { it.sign })

        private fun parseIds(ids: String): HanziPart? {
            val symbols = ids.codePoints().toArray()
            var at = 0
            fun part(): HanziPart? {
                val code = symbols.getOrNull(at++) ?: return null
                val symbol = String(Character.toChars(code))
                val arity = symbol.singleOrNull()?.let(HanziStructure::forOperator)?.arity ?: 0
                val children = buildList { repeat(arity) { add(part() ?: return null) } }
                return HanziPart(symbol + children.joinToString("") { it.ids }, children)
            }
            return part()?.takeIf { at == symbols.size && it.ids != "？" && it.ids != "?" }
        }

        private val loadLock = Mutex()
        private var cached: HanziComponents? = null

        suspend fun load(context: Context): HanziComponents = withContext(Dispatchers.IO) {
            loadLock.withLock {
                cached ?: context.applicationContext.assets.let { assets ->
                    val chise = assets.open("hanzi/chise-components.tsv").bufferedReader().useLines { lines ->
                        lines.filterNot { it.startsWith('#') }.mapNotNull {
                            val fields = it.split('\t', limit = 2)
                            if (fields.size == 2) fields[0] to fields[1] else null
                        }.toMap()
                    }
                    assets.open("hanzi/components.tsv").bufferedReader().use {
                        read(it.lineSequence(), chise).also { data -> cached = data }
                    }
                }
            }
        }
    }
}
