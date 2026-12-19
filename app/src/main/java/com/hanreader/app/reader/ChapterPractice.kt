package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random

/** Order in the book is verifiable locally. It need not match the chronology of the plot. */
internal fun orderedExcerpts(chapter: ChapterContent): List<String> {
    val pieces = chapter.blocks.asSequence().filterIsInstance<ReaderBlock.Text>()
        .filterNot { it.heading }
        .flatMap { it.shown.lineSequence() }
        .flatMap { it.splitToSequence(Regex("(?<=[。！？!?])|(?<=\\.)\\s+")) }
        .map { it.trim() }
        .filter { it.length in 8..220 && it.count(Char::isLetter) >= 5 }
        .take(2000).toList()
    val counts = pieces.groupingBy { it }.eachCount()
    val unique = pieces.filter { counts[it] == 1 }
    return when {
        unique.size < 3 -> unique.take(1)
        else -> listOf(unique.first(), unique[unique.size / 2], unique.last())
    }
}

internal fun shuffledExcerpts(parts: List<String>, random: Random = Random.Default): List<String> {
    if (parts.size < 2) return parts
    val result = parts.shuffled(random)
    return if (result == parts) parts.drop(1) + parts.first() else result
}

@Composable
internal fun ChapterPractice(chapter: ChapterContent, language: String) {
    var showing by remember(chapter, language) { mutableStateOf(false) }
    // Closing the dialog must not make the same excerpts eligible for scoring again.
    var orderRevealed by remember(chapter, language) { mutableStateOf(false) }
    OutlinedButton(onClick = { showing = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Проверить понимание и пересказать")
    }
    if (!showing) return
    key(chapter, language) {
        PracticeDialog(chapter, language, orderRevealed, onReveal = { orderRevealed = true }) { showing = false }
    }
}

@Composable
private fun PracticeDialog(
    chapter: ChapterContent,
    language: String,
    orderRevealed: Boolean,
    onReveal: () -> Unit,
    close: () -> Unit
) {
    var plot by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val excerpts by produceState<List<String>?>(null, chapter) {
        value = withContext(Dispatchers.Default) { orderedExcerpts(chapter) }
    }
    val pieces = excerpts.orEmpty()
    val variants = remember(pieces) { shuffledExcerpts(pieces) }
    var selected by remember { mutableStateOf(listOf<String>()) }
    var checked by remember { mutableStateOf(false) }
    var stage by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf(setOf<Int>()) }
    val prompts = listOf("Что произошло? Кто участвовал?", "Почему это случилось?", "Что изменилось в результате?")
    val scroll = rememberScrollState()
    LaunchedEffect(stage) { scroll.scrollTo(0) }
    Dialog(onDismissRequest = { if (plot) plot = false else close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 20.dp)) {
                Row {
                    TextButton(onClick = close) { Text("Закрыть") }
                    if (plot) TextButton(onClick = { plot = false }) { Text("К пересказу") }
                }
                if (plot) PlotPractice(chapter, language, onReveal)
                else Column(Modifier.verticalScroll(scroll).padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(chapter.title, style = MaterialTheme.typography.titleMedium)
                    when (stage) {
                        0 -> {
                            Text("Перескажи по памяти", style = MaterialTheme.typography.headlineSmall)
                            prompts.forEach { Text(it) }
                            Text("Устно или письменно, на любом языке. Черновик исчезнет при закрытии. Для проверки выбери главу, которую уже дочитал.",
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(draft, { draft = it.take(4000) }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("Черновик, по желанию") }, minLines = 3, maxLines = 8)
                            Button(enabled = excerpts != null, onClick = { stage = if (pieces.size == 3) 1 else 2 }) {
                                Text(if (pieces.size == 3) "Восстановить порядок" else "Сверить пересказ")
                            }
                            if (pieces.size == 3) TextButton(onClick = { stage = 2 }) { Text("Сразу к самооценке") }
                        }
                        1 -> {
                            Text("В каком порядке шли эти отрывки в главе?", style = MaterialTheme.typography.titleLarge)
                            if (orderRevealed && !checked) Text("Порядок уже был показан. Можно потренироваться без записи в статистику.",
                                style = MaterialTheme.typography.bodySmall)
                            if (!checked) {
                                variants.forEach { part ->
                                    val index = selected.indexOf(part)
                                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                        selected = if (index < 0) selected + part else selected - part
                                    }) { Text(if (index < 0) part else "${index + 1}. $part") }
                                }
                                Text("Нажми по очереди. Повторное нажатие снимает выбор.", style = MaterialTheme.typography.bodySmall)
                                Button(enabled = selected.size == 3, onClick = {
                                    if (!checked) {
                                        checked = true
                                        if (!orderRevealed) {
                                            onReveal()
                                            TransferStore.change(context, language) {
                                                it.copy(totals = it.totals.sequence(selected == pieces))
                                            }
                                        }
                                    }
                                }) { Text("Проверить порядок") }
                            } else {
                                Text(if (selected == pieces) "Порядок верный" else "Правильный порядок в книге")
                                pieces.forEachIndexed { i, part -> Text("${i + 1}. $part") }
                            }
                            TextButton(onClick = { stage = 2 }) { Text(if (checked) "К самооценке" else "Пропустить") }
                        }
                        2 -> {
                            Text("Сверь пересказ", style = MaterialTheme.typography.headlineSmall)
                            if (draft.isNotBlank()) Text(draft)
                            if (pieces.isNotEmpty()) {
                                if (pieces.size == 3 && !orderRevealed) SideEffect(onReveal)
                                Text("Опорные отрывки", style = MaterialTheme.typography.titleMedium)
                                pieces.forEach { Text(it) }
                            }
                            Text("Что удалось передать до сверки? Если вопрос к тексту не подходит, можно выйти без самооценки.")
                            prompts.forEachIndexed { index, prompt ->
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(checked = index in notes, onCheckedChange = { on ->
                                        notes = if (on) notes + index else notes - index
                                    })
                                    Text(prompt)
                                }
                            }
                            Button(onClick = {
                                if (stage == 2) {
                                    TransferStore.change(context, language) {
                                        it.copy(totals = it.totals.retell(0 in notes, 1 in notes, 2 in notes))
                                    }
                                    stage = 3
                                }
                            }) { Text("Сохранить самооценку") }
                        }
                        else -> {
                            Text("Самооценка сохранена · ${notes.size} из 3")
                            Text("Теперь попробуй ещё раз, добавив недостающую деталь. Результат не изменит карточки.")
                            Button(onClick = close) { Text("К главе") }
                        }
                    }
                    if (stage == 0 || stage == 2) {
                        TextButton(onClick = { plot = true }) { Text("Факт, причина или догадка?") }
                    }
                }
            }
        }
    }
}

/** A voluntary choice about the next action. No grade or inference about a person's level. */
@Composable
internal fun ChapterResponse(onContinue: () -> Unit, onHelp: () -> Unit, onChange: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Как читалось?") }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Как читалось?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Выбери, что сделать дальше. Уровень и отметки слов сохранятся.")
                OutlinedButton(onClick = { open = false; onContinue() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Легко следить за событиями · читать дальше")
                }
                OutlinedButton(onClick = { open = false; onHelp() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Нужны пояснения · показать подсказки на 15 секунд")
                }
                OutlinedButton(onClick = { open = false; onChange() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Хочу сменить тему · выбрать другую книгу")
                }
                Text("Показываются только включённые виды подсказок. При выборе другой книги место сохранится.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Закрыть") } }
    )
}
