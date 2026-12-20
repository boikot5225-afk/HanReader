package com.hanreader.app.writing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local feedback only. Opening a repair cannot produce a second grade or replace the user's ink. */
@Composable
internal fun HanziRepairAction(
    data: HanziCharacterData,
    entry: HanziStructureEntry?,
    result: HandwritingCheck,
    similar: String?,
    targetStrokes: List<Int>,
    contrastMarks: Set<Int> = emptySet(),
) {
    val repair = remember(data, entry, result, similar, targetStrokes, contrastMarks) {
        result.repair(data.character, entry, targetStrokes, similar, contrastMarks)
    } ?: return
    key(data.character, repair) {
        var opened by remember { mutableStateOf(false) }
        var feedback by remember { mutableStateOf<String?>(null) }
        var checking by remember { mutableStateOf(false) }
        val ink = remember { FreeInk() }
        val scope = rememberCoroutineScope()
        val complete = feedback != null
        TextButton(onClick = { opened = true }) { Text(repair.label) }
        if (opened) AlertDialog(
            onDismissRequest = { opened = false },
            title = { Text(repair.label) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Тренировка без оценки", style = MaterialTheme.typography.labelMedium)
                    when (repair) {
                        is HanziRepair.Choose -> {
                            val options = remember(repair) { listOf(repair.target, repair.alternative).shuffled() }
                            Text(repair.target.gap, fontFamily = WordFont, style = MaterialTheme.typography.headlineSmall)
                            Text(repair.target.translation)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                for (candidate in options) {
                                    OutlinedButton(modifier = Modifier.weight(1f), enabled = !complete, onClick = {
                                        val answer = repair.target.gap.replace("□", repair.target.sign)
                                        feedback = if (candidate == repair.target) "Верно. $answer" else "Здесь подходит $answer"
                                    }) { Text(candidate.sign, fontFamily = WordFont, style = MaterialTheme.typography.headlineSmall) }
                                }
                            }
                            if (complete) {
                                Text("${repair.target.sign} ${repair.target.reading} · ${repair.target.feature}")
                                Text("${repair.alternative.sign} ${repair.alternative.reading} · ${repair.alternative.feature}")
                            }
                        }
                        is HanziRepair.Draw -> {
                            Text(repair.instruction)
                            RepairPad(data, repair, ink, complete, checking)
                            if (!complete) TextButton(enabled = ink.strokes.isNotEmpty() && !checking,
                                onClick = { ink.strokes.removeLastOrNull() }) { Text("Убрать черту") }
                        }
                    }
                    feedback?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = {
                if (repair is HanziRepair.Draw && !complete) {
                    TextButton(enabled = ink.strokes.isNotEmpty() && !checking, onClick = {
                        if (!checking && feedback == null) {
                            checking = true
                            val strokes = ink.strokes.toList()
                            scope.launch {
                                val result = withContext(Dispatchers.Default) {
                                    WholeHanziMatcher.checkPart(strokes, data.medians, repair.strokes,
                                        entry?.strokeComponents.orEmpty(), entry?.walkBendIndex)
                                }
                                feedback = repair.feedback(result)
                                checking = false
                            }
                        }
                    }) { Text("Сверить") }
                }
            },
            dismissButton = { TextButton(onClick = { opened = false }) { Text("К заданию") } },
        )
    }
}

@Composable
private fun RepairPad(data: HanziCharacterData, repair: HanziRepair.Draw, ink: FreeInk,
    complete: Boolean, checking: Boolean) {
    val colors = MaterialTheme.colorScheme
    val active = repair.strokes.toSet()
    val shown = data.medians.indices.filter { it !in active || repair.guide || complete }.toSet()
    val guide = shown.associateWith { if (it in active) colors.primary.copy(alpha = if (complete) .8f else .25f)
        else colors.onSurfaceVariant.copy(alpha = .6f) }
    val start = repair.strokes.getOrNull(ink.strokes.size)?.let { data.medians.getOrNull(it)?.firstOrNull() }
    FreeHanziPad(ink, Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(1f)
        .clearAndSetSemantics { contentDescription = "Поле для отработки черт" }
        .drawWithContent {
            drawContent()
            if (repair.guide && !complete && start != null) {
                drawCircle(colors.primary, 5.dp.toPx(), Offset(start.x * size.width, start.y * size.height))
            }
        }, enabled = !complete && !checking, guide = data, shownStrokes = shown,
        guideColors = guide, target = repair.strokes)
}
