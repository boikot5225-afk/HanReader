package com.hanreader.app.writing

import kotlin.math.abs

/** A single optional exercise on the result screen. It does not change the grade or queue. */
internal sealed interface HanziRepair {
    val label: String

    data class Choose(val target: RepairExample, val alternative: RepairExample) : HanziRepair {
        override val label = "Выбрать по смыслу"
    }

    data class Draw(
        override val label: String,
        val instruction: String,
        /** Always in whole-character coordinates, even for a drill inside a component. */
        val strokes: List<Int>,
        val guide: Boolean = false,
    ) : HanziRepair
}

internal data class RepairExample(val sign: String, val reading: String, val gap: String, val translation: String, val feature: String)

// Each sentence is self-contained and uses a different cue from the graphic explanation.
private val repairExamples = listOf(
    RepairExample("晴", "qíng", "明天是□天。", "Завтра будет ясно.", "日 · солнце"),
    RepairExample("情", "qíng", "她的心□很好。", "У неё отличное настроение.", "忄 · чувства"),
    RepairExample("请", "qǐng", "□坐。", "Садитесь, пожалуйста.", "讠 · речь"),
    RepairExample("清", "qīng", "河水很□。", "Вода в реке прозрачная.", "氵 · вода"),
    RepairExample("睛", "jīng", "闭上眼□。", "Закрой глаза.", "目 · глаз"),
    RepairExample("未", "wèi", "他还□到。", "Он ещё не приехал.", "Нижняя из двух горизонталей длиннее"),
    RepairExample("末", "mò", "周□见。", "Увидимся в выходные.", "Верхняя горизонталь длиннее"),
    RepairExample("土", "tǔ", "花盆里有泥□。", "В горшке земля.", "Нижняя горизонталь длиннее"),
    RepairExample("士", "shì", "她是护□。", "Она медсестра.", "Верхняя горизонталь длиннее"),
    RepairExample("天", "tiān", "今□很冷。", "Сегодня холодно.", "Откидная начинается под верхней чертой"),
    RepairExample("夫", "fū", "她的丈□来了。", "Пришёл её муж.", "Откидная выступает над верхней чертой"),
    RepairExample("问", "wèn", "我有一个□题。", "У меня есть вопрос.", "口 · рот"),
    RepairExample("间", "jiān", "房□很大。", "Комната просторная.", "Внутри 门 стоит 日"),
    RepairExample("喝", "hē", "我想□水。", "Я хочу попить воды.", "口 · рот"),
    RepairExample("渴", "kě", "我口□了。", "Я хочу пить.", "氵 · вода"),
    RepairExample("买", "mǎi", "我去超市□菜。", "Я пойду за продуктами в супермаркет.", "Сверху изломанная черта"),
    RepairExample("卖", "mài", "这家店□书。", "В этом магазине продают книги.", "Сверху 十"),
    RepairExample("休", "xiū", "坐下□息一下。", "Сядь и немного отдохни.", "Справа 木"),
    RepairExample("体", "tǐ", "祝你身□健康。", "Желаю тебе здоровья.", "Справа 本"),
).associateBy { it.sign }

private fun repairExample(sign: String): RepairExample? = repairExamples[sign] ?: familyExamples[sign]?.let {
    // Keep the reading in its actual context (校 can be xiào or jiào).
    RepairExample(sign, it.reading, it.gap, it.translation, it.gap.replace("□", sign) + " " + it.translation)
}

/**
 * Keep local stroke numbers until the last step. For example, the second stroke of the
 * lower-left 辶 in 过 is not the second stroke of the whole character.
 */
internal fun HandwritingCheck.repair(
    sign: String,
    entry: HanziStructureEntry?,
    target: List<Int>,
    similar: String? = null,
    contrastMarks: Set<Int> = emptySet(),
): HanziRepair? {
    if (target.isEmpty() || guideOnly || passed && remarks.isEmpty()) return null
    if (issue == HandwritingIssue.Confusion && similar != null && similar != sign) {
        val expected = repairExample(sign)
        val other = repairExample(similar)
        if (expected != null && other != null && similar !in expected.gap) return HanziRepair.Choose(expected, other)
        val difference = target.filter { it in contrastMarks }
        if (difference.isNotEmpty()) return HanziRepair.Draw("Различить знаки",
            "Восстанови выделенные черты в $sign. Сравни с $similar.", difference)
    }

    if (issue == HandwritingIssue.Order || HandwritingIssue.Order in remarks) {
        val first = technique?.let { target.getOrNull(it.first) }
        val second = technique?.second?.let { target.getOrNull(it) }
        if (first != null) return if (second == null)
            HanziRepair.Draw("Направление", "Проведи черту №${first + 1} от точки.", listOf(first), guide = true)
        else HanziRepair.Draw("Порядок двух черт",
            "Напиши черты №${first + 1} и №${second + 1} по порядку. Точка подскажет начало.",
            listOf(first, second), guide = true)
    }

    if (issue == HandwritingIssue.Layout || HandwritingIssue.Layout in remarks) {
        val part = drift?.let { entry?.strokesFor(it.component) }.orEmpty().filter { it in target }
        val focus = part.ifEmpty { target }
        val change = when {
            drift == null -> "Сверь границы с образцом."
            drift.scale < .7f -> "Увеличь размер."
            drift.scale > 1.45f -> "Уменьши размер."
            abs(drift.dx) >= abs(drift.dy) && drift.dx > 0 -> "Смести немного влево."
            abs(drift.dx) >= abs(drift.dy) && drift.dx < 0 -> "Смести немного вправо."
            drift.dy > 0 -> "Смести немного вверх."
            drift.dy < 0 -> "Смести немного вниз."
            else -> "Сверь границы с образцом."
        }
        return HanziRepair.Draw("Пропорции", "Впиши выделенную часть знака $sign. $change", focus)
    }

    if (issue == HandwritingIssue.Shape || issue == HandwritingIssue.Missing) {
        val gaps = target.filterIndexed { local, _ -> local !in matching }
        if (matching.isNotEmpty() && gaps.isNotEmpty()) {
            val part = entry?.regions?.firstOrNull { it.strokes == gaps }?.ids ?: entry?.parts?.indices
                ?.firstOrNull { entry.strokesFor(it) == gaps }?.let { entry.parts[it].takeIf(HanziPart::isKnown)?.ids }
            val instruction = when {
                gaps.size == 1 && gaps.single() == entry?.walkBendIndex ->
                    "В 辶 начни вправо, поверни вниз и плавно выведи черту вправо."
                gaps.size == 1 -> "Напиши только черту №${gaps.single() + 1}. Начни от точки."
                part != null -> "Восстанови $part в выделенной области знака $sign."
                else -> "Восстанови выделенные черты знака $sign."
            }
            return HanziRepair.Draw(if (gaps.size == 1) "Отработать черту" else "Вписать часть",
                instruction, gaps, guide = gaps.size == 1)
        }
    }

    // No reliable localisation. Never claim a particular stroke was wrong.
    val instruction = if (unclassified) "Оценка пропущена. Сверь движение с образцом."
        else "Начни с выделенной части знака $sign."
    return HanziRepair.Draw("С опорой на образец", instruction, target, guide = true)
}

internal fun HanziRepair.Draw.feedback(check: HandwritingCheck): String = when {
    check.guideOnly -> "Обведены готовые черты. Нужная часть выделена на образце."
    check.extra != null -> "${check.extra.text} Сверь с образцом."
    check.unclassified -> "Почерк не удалось уверенно распознать. Сверь с образцом."
    check.issue == HandwritingIssue.Missing -> "Некоторых черт не хватает. Сравни с образцом."
    check.issue == HandwritingIssue.Order || HandwritingIssue.Order in check.remarks ->
        if (check.technique?.second != null) "Сверь порядок двух черт."
        else if (guide) "Сверь направление от начальной точки." else "Сверь направление с образцом."
    check.issue == HandwritingIssue.Layout || HandwritingIssue.Layout in check.remarks -> "Сверь размер и положение с образцом."
    !check.passed -> "Сравни форму с выделенной частью образца."
    else -> "Получилось. Можно вернуться к заданию."
}
