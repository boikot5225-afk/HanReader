package com.hanreader.app.writing

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.WordFont
import com.hanreader.app.cjk.otherScriptStyle

/** A few signs practised together: a Japanese sign and the Chinese one the reader knows. */
internal data class FormRow(val level: String, val signs: List<Pair<String, String>>)

internal const val FORM_ROW = 5

/** The signs drawn otherwise than in Chinese by JLPT level, [FORM_ROW] in a row; the order of the file is kept (frequent first). */
internal fun formRows(forms: Map<String, String>, level: (String) -> String?): List<FormRow> =
    forms.entries.mapNotNull { (sign, chinese) -> level(sign)?.let { it to (sign to chinese) } }
        .groupBy({ it.first }, { it.second })
        .flatMap { (name, signs) -> signs.chunked(FORM_ROW).map { FormRow(name, it) } }

/** First copy the Japanese form, then write it from memory; the clue names the Chinese form. */
internal fun formDrills(row: FormRow, clue: (String) -> String, note: (String) -> String = { "" }): List<HanziDrill> {
    fun hint(sign: String, chinese: String) = listOf(if (sign == chinese) note(sign).trimEnd('.') else "кит. $chinese", clue(sign)).filter(String::isNotBlank).joinToString(" · ")
    return row.signs.map { (sign, chinese) -> HanziDrill(HanziDrillType.Copy, sign, clue = hint(sign, chinese)) } +
        row.signs.shuffled().map { (sign, chinese) -> HanziDrill(HanziDrillType.Memory, sign, clue = hint(sign, chinese)) }
}

@Composable
internal fun FormsPanel(modifier: Modifier, forms: Map<String, String>, lexicon: JaSignLexicon, profiles: Map<String, HanziProfile>,
    onSelect: (String) -> Unit, onStart: (List<HanziDrill>) -> Unit, link: ChineseWriting? = null, wanted: Set<String> = emptySet()) {
    val rows = remember(forms, lexicon) { formRows(forms) { lexicon.kanji[it]?.level } }
    // 海, 直: one code, another drawing.
    val closeRows = remember(link, lexicon) { formRows(link?.close.orEmpty()) { lexicon.kanji[it]?.level } }
    val ready = remember(link, profiles, wanted) {
        link?.ready(wanted, { sign -> (profiles[sign]?.skill(HanziSkill.Memory)?.attempts ?: 0) > 0 }) { lexicon.kanji[it]?.level }.orEmpty()
    }
    val levels = remember(rows) { rows.map { it.level }.distinct() }
    var chosen by rememberSaveable { mutableStateOf("") }
    val level = chosen.takeIf { it in levels } ?: levels.firstOrNull().orEmpty()
    val now = System.currentTimeMillis()
    val chinese = otherScriptStyle(chinese = true)
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (ready.isNotEmpty()) item(key = "ready") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Уже умеешь из китайского: ${ready.size}", style = MaterialTheme.typography.titleMedium)
                Text("Эти знаки пишутся так же. Проверь их сразу по памяти, без разбора.", style = MaterialTheme.typography.bodySmall)
                Text(ready.take(READY_ROUND).joinToString("  "), fontFamily = WordFont, fontSize = 22.sp)
                Button(onClick = { onStart(ready.take(READY_ROUND).map { HanziDrill(HanziDrillType.Memory, it, clue = lexicon.clue(it)) }) }) {
                    Text("Проверить")
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (name in levels) FilterChip(selected = name == level, onClick = { chosen = name }, label = { Text(name) })
            }
        }
        item {
            Text("Сверху японский знак, под ним китайский упрощённый. Остальные знаки пишутся почти одинаково, их можно не повторять.",
                style = MaterialTheme.typography.bodySmall)
        }
        items(rows.filter { it.level == level }, key = { it.signs.first().first }) { row ->
            FormRowView(row, lexicon, profiles, now, chinese, link, onSelect, onStart)
        }
        val almost = closeRows.filter { it.level == level }
        if (almost.isNotEmpty()) item(key = "close") {
            Text("Почти как в китайском. Нажми на знак: там видно, что отличается.", style = MaterialTheme.typography.bodySmall)
        }
        items(almost, key = { "close " + it.signs.first().first }) { row ->
            FormRowView(row, lexicon, profiles, now, chinese, link, onSelect, onStart)
        }
    }
}

private const val READY_ROUND = 10

@Composable
private fun FormRowView(row: FormRow, lexicon: JaSignLexicon, profiles: Map<String, HanziProfile>, now: Long, chinese: SpanStyle,
    link: ChineseWriting?, onSelect: (String) -> Unit, onStart: (List<HanziDrill>) -> Unit) {
    val statuses = row.signs.map { (sign, _) -> profiles[sign]?.skill(HanziSkill.Memory)?.status(now) ?: HanziStatus.Unchecked }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            row.signs.forEachIndexed { i, (sign, other) ->
                TextButton(onClick = { onSelect(sign) }) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(sign, fontFamily = WordFont, fontSize = 26.sp, color = when (statuses[i]) {
                            HanziStatus.Confident -> MaterialTheme.colorScheme.primary
                            HanziStatus.Weak -> MaterialTheme.colorScheme.error
                            HanziStatus.Unchecked -> MaterialTheme.colorScheme.onSurface
                        })
                        Text(buildAnnotatedString { withStyle(chinese) { append(other) } }, fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Text("${statuses.count { it == HanziStatus.Confident }} из ${row.signs.size} уверенно",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { onStart(formDrills(row, lexicon::clue) { link?.get(it)?.note.orEmpty() }) }) { Text("Тренировать ряд") }
    }
}

/** «По-китайски 学 xué · пишется так же», and both drawings side by side when they differ. */
@Composable
internal fun ChineseSignNote(sign: ChineseSign, written: Boolean) {
    val script = otherScriptStyle(chinese = true)
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(buildAnnotatedString {
            append("По-китайски ")
            withStyle(script) { append(sign.chinese) }
            append(" ${sign.pinyin} · ")
            append(if (sign.same) "пишется так же" else if (sign.chinese == sign.sign) "почти так же" else "пишется иначе")
        }, style = MaterialTheme.typography.bodyLarge)
        if (sign.same && written) Text("Ты уже пишешь его по-китайски, осталось проверить.", style = MaterialTheme.typography.bodyMedium,
            color = colors.primary)
        if (!sign.same) {
            if (sign.note.isNotEmpty()) Text(sign.note, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SignDrawing("Японский", sign.sign)
                CompositionLocalProvider(LocalWritingScript provides WritingScript.CHINESE) { SignDrawing("Китайский", sign.chinese) }
            }
        }
    }
}

@Composable
private fun SignDrawing(label: String, sign: String) {
    val model = rememberHanzi(sign) ?: return
    val ink = MaterialTheme.colorScheme.onSurface
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HanziDiagram(model, Modifier.size(84.dp).semantics { contentDescription = "$label знак $sign" }) { ink }
        Text("$label · ${strokesText(model.medians.size)}", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
