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

internal data class StrokeRegion(val ids: String, val parent: Int, val strokes: List<Int>)

internal data class HanziStructureEntry(
    val sign: String,
    val tree: HanziPart?,
    val radical: String,
    val strokeComponents: List<Int?>,
    val chiseFallback: Boolean = false,
    /** From the source's etymology field, kept only when both components are direct parts of the sign. */
    val roles: HanziComponentRoles? = null,
    val regions: List<StrokeRegion> = emptyList(),
) {
    val structure get() = tree?.ids?.firstOrNull()?.let(HanziStructure::forOperator)
    val parts get() = tree?.children.orEmpty()

    fun reliableComponents(): Set<String> = buildSet {
        parts.forEachIndexed { i, part ->
            if (part.isKnown && part.children.isEmpty() && i in strokeComponents) add(part.ids)
        }
        regions.forEach { add(it.ids) }
    }

    fun affectedRegion(matching: Set<Int>): StrokeRegion? {
        if (matching.isEmpty() || regions.isEmpty()) return null
        val missing = strokeComponents.indices.filterNot(matching::contains)
        return if (missing.isEmpty()) null else regions.singleOrNull { it.strokes.containsAll(missing) }
    }

    // Only the three-stroke form of 辶 has the bend at this position.
    val walkBendIndex: Int?
        get() {
            if (sign == "辶") return 1.takeIf { strokeComponents.size == 3 }
            val part = parts.indexOfFirst { it.ids == "辶" }
            val strokes = if (part >= 0) strokesFor(part) else regions.singleOrNull { it.ids == "辶" }?.strokes
            return strokes?.takeIf { it.size == 3 }?.get(1)
        }

    fun strokesFor(part: Int): List<Int> = strokeComponents.indices.filter { strokeComponents[it] == part }
}

/** Modern positional forms, independent of etymological functions. */
internal val positionalForms = mapOf(
    "水" to mapOf("氵" to "слева"), "心" to mapOf("忄" to "слева", "⺗" to "снизу"),
    "手" to mapOf("扌" to "слева"), "人" to mapOf("亻" to "слева"),
    "言" to mapOf("讠" to "слева", "訁" to "слева"), "食" to mapOf("饣" to "слева", "飠" to "слева"),
    "犬" to mapOf("犭" to "слева"), "衣" to mapOf("衤" to "слева"),
)

/**
 * A group of signs that are easy to confuse. [difference] is a checked description of what differs;
 * without one the screen only marks the strokes that have no counterpart in the other signs
 * ([contrastMarks]). [marks] are hand-picked strokes, used instead of the computed ones.
 */
internal data class HanziContrast(val signs: List<String>, val difference: String? = null,
    val marks: Map<String, Set<Int>> = emptyMap())

private fun contrast(signs: String, difference: String? = null, marks: Map<String, Set<Int>> = emptyMap()) =
    HanziContrast(signs.studySigns(), difference, marks)

internal val hanziContrasts = listOf(
    contrast("未末朱", "Сравни две горизонтали вверху. У 未 длиннее нижняя, у 末 верхняя. У 朱 сверху есть откидная.",
        mapOf("未" to setOf(0, 1), "末" to setOf(0, 1), "朱" to setOf(0, 1, 2))),
    contrast("己已巳", "Сравни, откуда начинается вертикаль последней черты. У 己 она низкая, у 已 поднимается выше, у 巳 замыкает верх.",
        mapOf("己" to setOf(2), "已" to setOf(2), "巳" to setOf(2))),
    contrast("辨辩瓣", "Сравни середину. У 辨 две отдельные черты, у 辩 стоит 讠, у 瓣 стоит 瓜.",
        mapOf("辨" to setOf(7, 8), "辩" to setOf(7, 8), "瓣" to setOf(7, 8, 9, 10, 11))),
    contrast("土士", "У 土 длиннее нижняя горизонталь, у 士 верхняя.", mapOf("土" to setOf(0, 2), "士" to setOf(0, 2))),
    contrast("日曰", "日 вытянут в высоту, 曰 шире и ниже."),
    contrast("人入八", "У 人 и 入 черты сходятся вверху, у 八 разделены. Сравни, какая из двух черт начинается выше."),
    contrast("大太犬", "У 太 точка внизу между чертами, у 犬 вверху справа. У 大 точки нет."),
    contrast("天夭夫", "У 天 сверху горизонталь, у 夭 откидная. У 夫 длинная откидная выступает над верхней горизонталью.",
        mapOf("天" to setOf(0, 2), "夭" to setOf(0), "夫" to setOf(0, 2))),
    contrast("干千于", "У 千 сверху откидная, у 于 вертикаль внизу загибается крючком."),
    contrast("王玉主", "У 玉 точка внизу справа, у 主 точка сверху."),
    contrast("戊戌戍", "Сравни черты внутри: у 戊 пусто, у 戌 горизонталь, у 戍 точка."),
    contrast("免兔", "У 兔 внизу справа есть точка."),
    contrast("鸟乌", "У 鸟 внутри есть точка, у 乌 нет."),
    contrast("刀力", "У 力 откидная пересекает верхнюю черту, у 刀 нет."),
    contrast("贝见", "У 贝 внизу точка, у 见 изогнутая черта с крючком."),
    contrast("白自", "У 白 внутри одна горизонталь, у 自 две."),
    contrast("旦且", "У 旦 под 日 горизонталь отдельно, у 且 внутри две горизонтали и широкое основание."),
    contrast("失矢", "У 失 длинная откидная выходит над верхней горизонталью, у 矢 не выходит."),
    contrast("午牛", "У 牛 вертикаль выходит вверх над горизонталью, у 午 нет."),
    contrast("甲申由田", "Сравни, выходит ли вертикаль из рамки: у 甲 вниз, у 由 вверх, у 申 в обе стороны, у 田 никуда."),
    contrast("勿匆"),
    contrast("母毋"),
    contrast("斤斥", "У 斥 внизу есть точка."),
    contrast("本木", "У 本 внизу короткая горизонталь."),
    contrast("今令", "Сравни низ: у 今 одна изломанная черта, у 令 изломанная черта и точка."),
    contrast("问间", "Внутри 门: у 问 口, у 间 日."),
    contrast("准淮", "Слева у 准 две точки 冫, у 淮 три 氵."),
    contrast("析折拆", "Слева у 析 木, у 折 и 拆 扌. Справа у 拆 斥 с точкой."),
    contrast("狠狼"),
    contrast("买卖", "У 卖 сверху 十."),
    contrast("住往", "Слева у 住 亻, у 往 彳."),
    contrast("休体", "Справа у 休 木, у 体 本."),
    contrast("洒酒", "Справа у 洒 西, у 酒 酉."),
    contrast("冶治", "Слева у 冶 冫, у 治 氵."),
    contrast("撤撒"),
    contrast("历厉"),
    contrast("喝渴", "Слева у 喝 口, у 渴 氵."),
    contrast("拔拨泼"),
    contrast("侯候", "У 候 после 亻 есть вертикаль."),
    contrast("即既"),
    contrast("侍待", "Слева у 侍 亻, у 待 彳."),
    contrast("输愉"),
    contrast("壁璧", "Внизу у 壁 土, у 璧 玉."),
    contrast("澡燥躁", "Слева у 澡 氵, у 燥 火, у 躁 足."),
    contrast("晴睛", "Слева у 晴 日, у 睛 目."),
    contrast("处外"),
    contrast("衣农"),
    contrast("话活", "Слева у 话 讠, у 活 氵."),
    contrast("复夏"),
    contrast("祝视"),
    contrast("被破"),
)

/** Strokes of each sign without a close counterpart in the other signs of the group. */
internal fun contrastMarks(medians: Map<String, List<List<StrokePoint>>>): Map<String, Set<Int>> = medians.mapValues { (sign, strokes) ->
    val others = medians.filterKeys { it != sign }.values.flatten().map(::contrastSamples)
    strokes.indices.filter { i ->
        val own = contrastSamples(strokes[i])
        others.isNotEmpty() && others.minOf { other -> own.zip(other) { a, b -> kotlin.math.hypot(a.x - b.x, a.y - b.y) }.average() } > 0.045
    }.toSet()
}

private fun contrastSamples(stroke: List<StrokePoint>) = (0..16).map { StrokeGeometry.partial(stroke, it / 16f).last() }

/** Match each stroke at most once so an extra stroke stays visible in a comparison. */
internal fun pairContrastMarks(first: List<List<StrokePoint>>, second: List<List<StrokePoint>>): Pair<Set<Int>, Set<Int>> {
    val left = first.map(::contrastSamples)
    val right = second.map(::contrastSamples)
    val count = maxOf(left.size, right.size)
    val costs = Array(count) { i ->
        FloatArray(count) { j ->
            if (i !in left.indices || j !in right.indices) 0f
            else left[i].zip(right[j]) { a, b -> kotlin.math.hypot(a.x - b.x, a.y - b.y) }.average().toFloat()
        }
    }
    val paired = WholeHanziMatcher.assign(costs)
    val common = left.indices.filter { i -> paired[i] in right.indices && costs[i][paired[i]] <= .045f }
    return (left.indices.toSet() - common.toSet()) to (right.indices.toSet() - common.map { paired[it] }.toSet())
}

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
        // Same structure, nearly the same stroke count; a shared part in the same place first (明 → 朋).
        fun samePlace(entry: HanziStructureEntry) = entry.parts.indices.any { it < source.parts.size && entry.parts[it] == source.parts[it] }
        return related.filter { entry -> entry.sign != sign && entry.structure == source.structure &&
            kotlin.math.abs(entry.strokeComponents.size - source.strokeComponents.size) <= 1 }
            .sortedWith(compareByDescending<HanziStructureEntry> { it.sign in familiar }.thenByDescending(::samePlace)
                .thenBy { kotlin.math.abs(it.strokeComponents.size - source.strokeComponents.size) }.thenBy { it.sign })
            .take(12).map { it.sign }
    }

    private fun prioritize(candidates: List<HanziStructureEntry>, familiar: Set<String>) =
        candidates.sortedWith(compareByDescending<HanziStructureEntry> { it.sign in familiar }
            .thenBy { it.strokeComponents.size }.thenBy { it.sign })

    companion object {
        fun read(lines: Sequence<String>, chise: Map<String, String> = emptyMap()): HanziComponents =
            HanziComponents(lines.filterNot { it.startsWith('#') }.mapNotNull { line ->
            val row = line.split('\t', limit = 5)
            if (row.size < 4) return@mapNotNull null
            val (sign, ids, radical, map) = row
            // Positional forms are single teaching units. IDS overlaps such as 扌 = ⿻二亅
            // describe geometry but do not preserve stroke identity (提 is not 横).
            if (sign in teachingUnits) return@mapNotNull HanziStructureEntry(
                sign, null, radical, List(map.count { it == ',' } + 1) { null })
            val roles = row.getOrNull(4)?.split('|')?.takeIf { it.size == 2 && it.all(String::isNotBlank) }
                ?.let { HanziComponentRoles(it[0], it[1]) }
            val tree = parseIds(ids)
            val paths = map.split(',')
            val strokes = paths.map { path ->
                path.substringBefore('.').toIntOrNull()?.takeIf { it in tree?.children.orEmpty().indices }
            }
            // Preserve terminal stroke paths even when a subtree mixes axes or encloses another part.
            val regions = if (tree == null || '.' !in map) emptyList() else paths.indices
                .filter { '.' in paths[it] }.groupBy { paths[it] }.mapNotNull { (path, indices) ->
                    var node: HanziPart = tree
                    for (token in path.split('.')) {
                        val index = token.toIntOrNull() ?: return@mapNotNull null
                        node = node.children.getOrNull(index) ?: return@mapNotNull null
                    }
                    if (!node.isKnown || node.children.isNotEmpty()) null else
                        StrokeRegion(node.ids, path.substringBefore('.').toInt(), indices)
                }
            // Resolve a nested row/column only when the original paths cover all three slots.
            // 暴: 0, 1.0, 1.1 become 日, 共 and the lower variant of 水.
            val axis = tree?.ids?.firstOrNull()
            val nested = tree?.children?.indexOfFirst { it.children.size == 2 && it.ids.firstOrNull() == axis } ?: -1
            if (tree != null && axis in listOf('⿱', '⿰') && nested >= 0 && roles == null && tree.isKnown) {
                val flat = map.split(',').map { path ->
                    when (path.substringBefore('.').toIntOrNull()) {
                        nested -> path.substringAfter('.', "").substringBefore('.').toIntOrNull()?.takeIf { it in 0..1 }?.plus(nested)
                        1 - nested -> if (nested == 0) 2 else 0
                        else -> null
                    }
                }
                if (flat.toSet() == setOf(0, 1, 2) && tree.children[nested].children.all { it.children.isEmpty() } &&
                    tree.children[1 - nested].children.isEmpty()) {
                    val parts = tree.children.flatMap { if (it == tree.children[nested]) it.children else listOf(it) }
                    val ids3 = (if (axis == '⿱') "⿳" else "⿲") + parts.joinToString("") { it.ids }
                    return@mapNotNull HanziStructureEntry(sign, parseIds(ids3), radical, flat)
                }
            }
            // 行 encloses 圭 in the source analysis. The writing layout is 彳 · 圭 · 亍.
            if (sign == "街" && strokes.size == 12) HanziStructureEntry(sign, parseIds("⿲彳圭亍"), radical,
                List(12) { if (it < 3) 0 else if (it < 9) 1 else 2 }, roles = roles)
            else if (tree?.isKnown != true && chise[sign] != null) {
                val alternate = chise[sign]?.let(::parseIds)
                if (alternate != null) HanziStructureEntry(sign, alternate, radical, List(strokes.size) { null }, chiseFallback = true)
                else HanziStructureEntry(sign, tree, radical, strokes, roles = roles, regions = regions)
            }
            else HanziStructureEntry(sign, tree, radical, strokes, roles = roles, regions = regions)
        }.associateBy { it.sign })

        private val teachingUnits = setOf("扌", "忄", "氵", "辶", "讠", "亻", "犭", "饣", "礻", "衤", "纟", "钅", "阝", "刂", "冫", "灬", "艹")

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
        private val cached = java.util.EnumMap<WritingScript, HanziComponents>(WritingScript::class.java)

        suspend fun load(context: Context, script: WritingScript = WritingScript.CHINESE): HanziComponents = withContext(Dispatchers.IO) {
            loadLock.withLock {
                cached[script] ?: context.applicationContext.assets.let { assets ->
                    val chise = script.chiseAsset?.let { path -> assets.open(path).bufferedReader().useLines { lines ->
                        lines.filterNot { it.startsWith('#') }.mapNotNull {
                            val fields = it.split('\t', limit = 2)
                            if (fields.size == 2) fields[0] to fields[1] else null
                        }.toMap()
                    } }.orEmpty()
                    assets.open(script.componentsAsset).bufferedReader().use {
                        read(it.lineSequence(), chise).also { data -> cached[script] = data }
                    }
                }
            }
        }
    }
}
