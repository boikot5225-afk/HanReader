package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class ReadingScene(val fragment: String, val names: List<String>, val cues: List<String>)

// Cues, not inferred relationships. A word like "left" alone can be a verb.
private val placeCue = Regex(
    """(?iu)\b(?:to the (?:left|right) of|in front of|next to|behind|between|across from|a la (?:derecha|izquierda) de|delante de|detrás de|al lado de|enfrente de)\b|左边|右边|左邊|右邊|前面|后面|後面|旁边|旁邊|对面|對面|の(?:前|後ろ|左|右|隣|向かい|そば)"""
)

/** Use only ranges actually on the screen. No lookup in later chapters, network or saved history. */
internal fun readingScene(chapter: ChapterContent, visible: List<WikiVisibleSpan>, names: Set<String>): ReadingScene {
    val text = StringBuilder()
    val seen = linkedSetOf<String>()
    for (span in visible.distinct().sortedWith(compareBy({ it.block }, { it.start }))) {
        if (text.length >= 600) break
        val block = chapter.blocks.getOrNull(span.block) as? ReaderBlock.Text ?: continue
        val start = span.start.coerceAtLeast(0)
        var end = minOf(block.shown.length, span.end)
        if (end <= start) continue
        end = start + minOf(end - start, 600 - text.length)
        if (block.shown[end - 1].isHighSurrogate()) end--
        val safeStart = if (block.shown[start].isLowSurrogate()) start + 1 else start
        if (end <= safeStart) continue
        if (text.isNotEmpty()) text.append('\n')
        text.append(block.shown, safeStart, end)
        if (names.isNotEmpty()) {
            val first = block.tokens.binarySearchBy(safeStart) { it.start }.let { if (it < 0) -it - 1 else it }
            for (i in first until block.tokens.size) {
                val t = block.tokens[i]
                if (t.start >= end || seen.size >= 6) break
                if (t.end <= end && t.text in names) seen += t.display
            }
        }
    }
    return ReadingScene(text.toString().trim(), seen.toList(),
        placeCue.findAll(text).map { it.value }.distinct().take(6).toList())
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReaderSceneSheet(scene: ReadingScene, close: () -> Unit) {
    var first by remember(scene) { mutableStateOf("") }
    var second by remember(scene) { mutableStateOf("") }
    var relation by remember(scene) { mutableStateOf("") }
    var hideText by remember(scene) { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Разобрать сцену", style = MaterialTheme.typography.titleLarge)
            if (scene.fragment.isNotEmpty()) {
                if (!hideText) {
                    Text(scene.fragment, style = MaterialTheme.typography.bodyLarge)
                    if (scene.cues.isNotEmpty()) Text("Ориентиры в тексте · " + scene.cues.joinToString(" · "),
                        color = MaterialTheme.colorScheme.primary)
                }
                TextButton(onClick = { hideText = !hideText }) {
                    Text(if (hideText) "Сверить с текстом" else "Скрыть текст и вспомнить")
                }
            }
            Text("Кто где находится? Составь свою схему. Она останется на телефоне до закрытия окна.",
                style = MaterialTheme.typography.bodyMedium)
            if (!hideText && scene.names.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    scene.names.forEach { name ->
                        AssistChip(onClick = { if (first.isBlank()) first = name else second = name },
                            label = { Text(name) })
                    }
                }
            }
            OutlinedTextField(first, { first = it.take(60) }, label = { Text("Кто или что") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("слева от", "справа от", "перед", "за", "рядом с").forEach { label ->
                    FilterChip(relation == label, { relation = label }, label = { Text(label) })
                }
            }
            OutlinedTextField(second, { second = it.take(60) }, label = { Text("Ориентир") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (first.isNotBlank() && second.isNotBlank() && relation.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("$first $relation $second")
                        val reverse = relation == "справа от" || relation == "перед"
                        val a = if (reverse) second else first
                        val b = if (reverse) first else second
                        if (relation == "перед" || relation == "за") {
                            Text("Дальше · $a")
                            HorizontalDivider()
                            Text("Ближе · $b")
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(a, Modifier.weight(1f))
                                Text("↔")
                                Text(b, Modifier.weight(1f))
                            }
                        }
                    }
                }
                TextButton(onClick = { val old = first; first = second; second = old }) { Text("Поменять местами") }
            }
            Button(onClick = close) { Text("К чтению") }
            Spacer(Modifier.height(12.dp))
        }
    }
}
