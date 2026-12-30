package com.hanreader.app.writing

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
internal fun formDrills(row: FormRow, clue: (String) -> String): List<HanziDrill> {
    fun hint(sign: String, chinese: String) = listOf("кит. $chinese", clue(sign)).filter(String::isNotBlank).joinToString(" · ")
    return row.signs.map { (sign, chinese) -> HanziDrill(HanziDrillType.Copy, sign, clue = hint(sign, chinese)) } +
        row.signs.shuffled().map { (sign, chinese) -> HanziDrill(HanziDrillType.Memory, sign, clue = hint(sign, chinese)) }
}

@Composable
internal fun FormsPanel(modifier: Modifier, forms: Map<String, String>, lexicon: JaSignLexicon, profiles: Map<String, HanziProfile>,
    onSelect: (String) -> Unit, onStart: (List<HanziDrill>) -> Unit) {
    val rows = remember(forms, lexicon) { formRows(forms) { lexicon.kanji[it]?.level } }
    val levels = remember(rows) { rows.map { it.level }.distinct() }
    var chosen by rememberSaveable { mutableStateOf("") }
    val level = chosen.takeIf { it in levels } ?: levels.firstOrNull().orEmpty()
    val now = System.currentTimeMillis()
    val chinese = otherScriptStyle(chinese = true)
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                OutlinedButton(onClick = { onStart(formDrills(row, lexicon::clue)) }) { Text("Тренировать ряд") }
            }
        }
    }
}

@Composable
internal fun ChineseFormNote(sign: String, chinese: String) {
    val script = otherScriptStyle(chinese = true)
    Text(buildAnnotatedString {
        append("В китайском ")
        withStyle(script) { append(chinese) }
        append(", в японском $sign")
    }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
