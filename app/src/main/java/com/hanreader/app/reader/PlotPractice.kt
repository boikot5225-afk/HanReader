package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** This exercise is intentionally transient. No text, responses or grades leave the dialog. */
@Composable
internal fun PlotPractice(chapter: ChapterContent, language: String, onReveal: () -> Unit) {
    val stories = PlotBank.forLanguage(language)
    var training by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(training) { scroll.scrollTo(0) }
    Column(Modifier.verticalScroll(scroll).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (training) "Учебная история" else "Проверка по главе", style = MaterialTheme.typography.titleLarge)
        Text("По желанию · без сохранения ответов и оценок", style = MaterialTheme.typography.bodySmall)
        if (stories.isNotEmpty()) {
            OutlinedButton(onClick = { training = !training }) {
                Text(if (training) "Вернуться к главе для сверки" else "Попробовать на учебной истории")
            }
        }
        if (training) PlotExercise(stories) else ChapterEvidence(chapter, onReveal)
    }
}

@Composable
private fun ChapterEvidence(chapter: ChapterContent, onReveal: () -> Unit) {
    val parts by produceState<List<String>?>(null, chapter) {
        value = withContext(Dispatchers.Default) { plotPassages(chapter) }
    }
    Text(chapter.title, style = MaterialTheme.typography.titleMedium)
    val passages = parts
    if (passages == null) {
        Text("Подбираем отрывки…")
        return
    }
    if (passages.isEmpty()) {
        Text("В этой главе нет текста для сверки.")
        return
    }
    var index by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    if (!revealed) {
        Text("Вспомни событие из уже прочитанной главы. Что произошло? Почему? Что ты только предполагаешь?")
        Text("При сверке можно просмотреть всю главу, включая концовку.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { onReveal(); revealed = true }) { Text("Сверить с текстом главы") }
        return
    }
    Text("Найди место, которое подтверждает или меняет твой ответ. Можно сверить несколько отрывков.")
    if (passages.size > 1) {
        Text("Отрывок ${index + 1} из ${passages.size}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = index > 0, onClick = { index = (index - 1).coerceAtLeast(0) }) { Text("Раньше") }
            OutlinedButton(enabled = index < passages.lastIndex,
                onClick = { index = (index + 1).coerceAtMost(passages.lastIndex) }) { Text("Дальше") }
        }
        if (passages.size > 4) {
            Slider(modifier = Modifier.semantics { contentDescription = "Выбрать отрывок главы" }, value = index.toFloat(), onValueChange = {
                index = (it + 0.5f).toInt().coerceIn(passages.indices)
            }, valueRange = 0f..passages.lastIndex.toFloat())
        }
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(passages[index], modifier = Modifier.padding(14.dp))
    }
    Text("Самопроверка", style = MaterialTheme.typography.titleMedium)
    Text("Отметь, что удалось проверить. Если пункт не подходит, свободно пропусти его.")
    val statements = listOf(
        "Факт · нашёл слова автора о том, что произошло.",
        "Причина · отличил прямое объяснение от вывода по деталям.",
        "Догадка · заметил, чего по тексту пока нельзя узнать."
    )
    var marked by remember { mutableStateOf(emptySet<Int>()) }
    statements.forEachIndexed { i, statement ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = i in marked, role = Role.Checkbox,
            onValueChange = { checked -> marked = if (checked) marked + i else marked - i }
        ), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(checked = i in marked, onCheckedChange = null)
            Text(statement, modifier = Modifier.padding(start = 12.dp))
        }
    }
    if (marked.isNotEmpty()) Text("Попробуй пересказать событие ещё раз. Для догадки добавь «возможно».")
}

@Composable
private fun PlotExercise(stories: List<PlotStory>) {
    var number by remember { mutableIntStateOf(0) }
    val story = stories[number]
    var step by remember(story) { mutableIntStateOf(0) }
    val claim = story.claims[step]
    var answer by remember(claim) { mutableStateOf<PlotBasis?>(null) }
    Text("Пример ${number + 1} из ${stories.size} · составлен для тренировки отдельно от книги.",
        style = MaterialTheme.typography.bodySmall)
    Text(story.text, style = MaterialTheme.typography.titleMedium)
    Text("Утверждение ${step + 1} из ${story.claims.size}")
    Text(claim.text)
    if (answer == null) {
        Text("Найди опору в тексте. Как проверить это утверждение?")
        PlotBasis.entries.forEach { basis ->
            OutlinedButton(onClick = { if (answer == null) answer = basis }, modifier = Modifier.fillMaxWidth()) {
                Text(basis.label)
            }
        }
    } else {
        if (answer == claim.basis) Text("Верно · ${claim.basis.label}")
        else {
            Text("Твой ответ · ${answer?.label}")
            Text("Разбор · ${claim.basis.label}", style = MaterialTheme.typography.titleMedium)
        }
        Text(claim.explanation)
    }
    val last = step == story.claims.lastIndex
    Button(onClick = {
        if (last) number = (number + 1) % stories.size
        else step = (step + 1).coerceAtMost(story.claims.lastIndex)
    }) {
        Text(when {
            answer == null -> "Пропустить"
            !last -> "Следующее утверждение"
            number == stories.lastIndex -> "Повторить с начала"
            else -> "Другая история"
        })
    }
}
