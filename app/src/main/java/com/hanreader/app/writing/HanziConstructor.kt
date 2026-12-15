package com.hanreader.app.writing

import android.graphics.Matrix
import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont

internal data class HanziConstruction(
    val structure: HanziStructure,
    val parts: List<String>,
    val given: Int,
    val choices: List<String>,
    val target: Int? = null,
) {
    val toFill: List<Int> get() = target?.let(::listOf) ?: parts.indices.filter { it != given }
}

internal fun HanziStructure.slotLabels(): List<String> = when (this) {
    HanziStructure.LeftRight -> listOf("Слева", "Справа")
    HanziStructure.TopBottom -> listOf("Сверху", "Снизу")
    HanziStructure.ThreeAcross -> listOf("Слева", "В центре", "Справа")
    HanziStructure.ThreeDown -> listOf("Сверху", "В центре", "Снизу")
    HanziStructure.Overlay -> listOf("Часть 1", "Часть 2")
    else -> listOf("Снаружи", "Внутри")
}

/** Draw a component from its stroke data when a single ordinary glyph cannot represent it. */
private fun componentShape(model: HanziCharacterData, indices: List<Int>): List<Path> {
    val points = indices.flatMap { model.medians.getOrNull(it).orEmpty() }
    if (points.isEmpty()) return emptyList()
    val left = points.minOf { it.x }
    val right = points.maxOf { it.x }
    val top = points.minOf { it.y }
    val bottom = points.maxOf { it.y }
    val span = maxOf(right - left, bottom - top)
    if (span <= 0f) return emptyList()
    val scale = .78f / span
    val matrix = Matrix().apply {
        setValues(floatArrayOf(scale, 0f, .5f - (left + right) * scale / 2, 0f, scale, .5f - (top + bottom) * scale / 2, 0f, 0f, 1f))
    }
    return indices.mapNotNull(model.strokeShapes::getOrNull).map { Path(it).apply { transform(matrix) } }
}

@Composable
private fun ConstructorGlyph(part: String, shapes: Map<String, List<Path>>) {
    val outlines = shapes[part].orEmpty()
    if (outlines.isEmpty()) {
        Text(part, fontFamily = WordFont, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    } else {
        val color = MaterialTheme.colorScheme.onSurface
        Canvas(Modifier.size(36.dp).semantics { contentDescription = part }) {
            outlines.forEach { drawNormalizedShape(it, color) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HanziConstructor(
    exercise: HanziConstruction,
    clue: String,
    modifier: Modifier = Modifier,
    model: HanziCharacterData? = null,
    entry: HanziStructureEntry? = null,
    actionLabel: String = "Написать по памяти",
    onComplete: (Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    var filled by rememberSaveable(exercise) { mutableIntStateOf(0) }
    var firstTry by rememberSaveable(exercise) { mutableStateOf(true) }
    var incorrect by rememberSaveable(exercise) { mutableStateOf(false) }
    var finishing by rememberSaveable(exercise) { mutableStateOf(false) }
    val pending = exercise.toFill.getOrNull(filled)
    val visible = exercise.parts.indices - exercise.toFill.drop(filled).toSet()
    val labels = exercise.structure.slotLabels()
    val shapes = remember(exercise, model, entry) {
        if (model == null || entry == null) emptyMap() else exercise.parts.withIndex()
            .filter { it.value.length > 1 || entry.sign == "暴" && it.value == "水" }.associate { (index, part) ->
                part to componentShape(model, entry.strokesFor(index))
            }
    }
    val vertical = exercise.structure == HanziStructure.TopBottom || exercise.structure == HanziStructure.ThreeDown
    val slot: @Composable (Int, Modifier) -> Unit = { index, layout ->
        Column(layout, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(labels[index], style = MaterialTheme.typography.labelSmall)
            Surface(
                color = if (index == pending) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
            ) {
                Box(Modifier.widthIn(min = 58.dp).heightIn(min = 50.dp).padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center) {
                    ConstructorGlyph(if (index in visible) exercise.parts[index] else "□", shapes)
                }
            }
        }
    }
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (clue.isNotBlank()) Text(clue, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Text(exercise.structure.label, style = MaterialTheme.typography.bodySmall)
        if (vertical) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            exercise.parts.indices.forEach { slot(it, Modifier.widthIn(min = 72.dp, max = 160.dp)) }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            exercise.parts.indices.forEach { slot(it, Modifier.weight(1f)) }
        }
        val feedback = when {
            pending == null -> "Знак собран"
            incorrect -> "Этот компонент сюда не подходит"
            else -> "Выбери компонент · ${labels[pending].lowercase()}"
        }
        Text(feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        if (pending != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                exercise.choices.forEach { choice ->
                    OutlinedButton(onClick = {
                        val active = exercise.toFill.getOrNull(filled) ?: return@OutlinedButton
                        if (choice == exercise.parts[active]) {
                            filled++
                            incorrect = false
                        } else {
                            incorrect = true
                            firstTry = false
                        }
                    }) { ConstructorGlyph(choice, shapes) }
                }
            }
            TextButton(onClick = onSkip) { Text("Пропустить") }
        } else Button(enabled = !finishing, onClick = {
            if (!finishing) {
                finishing = true
                onComplete(firstTry)
            }
        }) { Text(actionLabel) }
    }
}
