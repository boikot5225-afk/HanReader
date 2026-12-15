package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hanreader.app.ai.AiSettingsDialog
import com.hanreader.app.ai.GeneratedText
import com.hanreader.app.ai.TextGenre
import com.hanreader.app.ai.TextLength
import com.hanreader.app.ai.TextModel
import com.hanreader.app.ai.TextSpec
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun GeneratedTextSheet(vm: ReaderViewModel, onOpen: (Long, Int) -> Unit, onDismiss: () -> Unit,
    practice: com.hanreader.app.ai.StoryWords? = null) {
    val language = Languages.current
    val library by vm.library.collectAsState()
    val mark by vm.levelMark.collectAsState()
    val ai = vm.contextAi
    val config by ai.settings.config.collectAsState()
    val usage by ai.repository.usage.collectAsState()
    val generation by vm.textGeneration.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            ai.repository.refreshUsage()
            delay(30_000)
        }
    }
    LaunchedEffect(generation) {
        (generation as? TextGeneration.Saved)?.let {
            vm.clearTextGeneration()
            onOpen(it.id, it.chapter)
        }
    }
    var showSettings by remember { mutableStateOf(false) }
    var continuing by rememberSaveable { mutableStateOf(false) }
    var bookId by rememberSaveable { mutableStateOf<Long?>(null) }
    val levels = remember(language, mark.system) { GeneratedText.levels(language.tag, mark.system) }
    var level by rememberSaveable(language.tag, mark.system) { mutableStateOf(levels.getOrElse(mark.level - 1) { levels.first() }) }
    var genre by rememberSaveable { mutableStateOf(TextGenre.STORY) }
    var length by rememberSaveable { mutableStateOf(TextLength.SHORT) }
    var model by rememberSaveable { mutableStateOf(if (practice == null) TextModel.PRO else TextModel.FLASH) }
    var topic by rememberSaveable { mutableStateOf("") }
    val busy = generation == TextGeneration.Running
    val stories = remember(library) { library.filter { GeneratedBook.isGenerated(it.fileName) } }
    val otherChapter = if (continuing) stories.firstOrNull { it.id == bookId } else null
    val connected = config.enabled && config.consent && config.hasKey
    val hasQuota = usage.requests < config.limit

    if (showSettings) AiSettingsDialog { showSettings = false }
    ModalBottomSheet(
        onDismissRequest = { if (!busy) { vm.clearTextGeneration(); onDismiss() } },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !busy })
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Создать текст", style = MaterialTheme.typography.titleLarge)
            Text(language.title, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (practice != null) {
                Text("Слова для рассказа", style = MaterialTheme.typography.titleSmall)
                practice.targets.forEach { (word, meaning) -> Text("$word — $meaning") }
                if (practice.familiar.isNotEmpty()) Text("Знакомые слова · " + practice.familiar.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (practice == null && stories.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!continuing, { continuing = false; vm.clearTextGeneration() }, { Text("Новый текст") }, enabled = !busy)
                    FilterChip(continuing, { continuing = true; vm.clearTextGeneration() }, { Text("Продолжение") }, enabled = !busy)
                }
            }
            if (continuing) {
                for (book in stories) {
                    FilterChip(bookId == book.id, { bookId = book.id; vm.clearTextGeneration() },
                        { Text(book.title, maxLines = 2) }, enabled = !busy)
                }
                Text("Следующая глава сохранит язык, уровень и жанр текста.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Уровень", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    levels.forEach { value -> FilterChip(level == value, { level = value }, { Text(value) }, enabled = !busy) }
                }
                Text("Жанр", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextGenre.entries.forEach { value -> FilterChip(genre == value, { genre = value }, { Text(value.label) }, enabled = !busy) }
                }
                Text("Длина", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextLength.entries.forEach { value -> FilterChip(length == value, { length = value }, { Text(value.label) }, enabled = !busy) }
                }
                OutlinedTextField(topic, { if (it.length <= GeneratedText.TOPIC_LIMIT) topic = it },
                    Modifier.fillMaxWidth(), enabled = !busy, label = { Text("Тема (по желанию)") }, maxLines = 3)
            }
            Text("Модель", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextModel.entries.forEach { value -> FilterChip(model == value, { model = value }, { Text(value.label) }, enabled = !busy) }
            }
            Text(if (practice != null) "DeepSeek получит параметры, тему, показанные слова и значения. Запрос оплачивается с твоего API-баланса."
                else if (continuing) "DeepSeek получит конспект и конец предыдущей главы. Запрос оплачивается с твоего API-баланса."
                else "DeepSeek получит выбранные параметры и тему. Запрос оплачивается с твоего API-баланса.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!connected) TextButton({ showSettings = true }, enabled = !busy) { Text("Настроить DeepSeek") }
            if (connected && !hasQuota) Text("Дневной лимит запросов исчерпан.", style = MaterialTheme.typography.bodySmall)
            (generation as? TextGeneration.Failed)?.let { Text(it.message, color = MaterialTheme.colorScheme.error) }

            Button(
                onClick = {
                    val spec = if (!continuing) TextSpec(language.tag, level, genre, length, topic.trim(), practice) else null
                    vm.requestGeneratedText(spec, otherChapter?.id, model)
                },
                enabled = connected && hasQuota && !busy && (!continuing || otherChapter != null),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(if (busy) "Готовлю текст…" else if (continuing) "Создать следующую главу" else "Создать и читать")
                }
            }
        }
    }
}
