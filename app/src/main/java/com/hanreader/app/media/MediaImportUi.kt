package com.hanreader.app.media

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.hanreader.app.reader.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** «Аудио или видео → текст»: pick a recording, see its length and price, send it, open the book. */
@Composable
fun MediaImportSection(vm: ReaderViewModel, onOpen: (Long) -> Unit) {
    var picked by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) picked = uri }
    val state by vm.mediaImport.collectAsState()
    TextButton(onClick = { picker.launch(arrayOf("audio/*", "video/*")) }) { Text("Аудио или видео → текст с плеером") }
    when (val s = state) {
        is MediaImportState.Working -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("Распознаю запись") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(s.stage)
                    val fraction = s.progress
                    if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Не закрывай приложение до конца. Отправленные части уже оплачены.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = vm::cancelMediaImport) { Text("Отменить") } }
        )
        is MediaImportState.Done -> AlertDialog(
            onDismissRequest = vm::clearMediaImport,
            title = { Text("Текст готов") },
            text = {
                Text("Запись ${s.minutes} мин стала книгой. Сверху плеер, текст подсвечивается вслед за речью; нажми на слово — перевод." +
                    (s.costUsd?.let { "\nСтоимость: " + usd(it) } ?: ""))
            },
            confirmButton = { TextButton(onClick = { vm.clearMediaImport(); onOpen(s.bookId) }) { Text("Открыть") } },
            dismissButton = { TextButton(onClick = vm::clearMediaImport) { Text("Позже") } }
        )
        is MediaImportState.Failed -> AlertDialog(
            onDismissRequest = vm::clearMediaImport,
            title = { Text("Не получилось") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = vm::clearMediaImport) { Text("Закрыть") } }
        )
        MediaImportState.Idle -> picked?.let { uri ->
            MediaImportDialog(vm, uri, onStart = { title -> picked = null; vm.importMedia(uri, title) }, onClose = { picked = null })
        }
    }
}

@Composable
private fun MediaImportDialog(vm: ReaderViewModel, uri: Uri, onStart: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vault = remember(context) { OpenRouterTranscriber.vault(context) }
    var hasKey by remember { mutableStateOf<Boolean?>(null) }
    var secret by remember { mutableStateOf("") }
    var keyMessage by remember { mutableStateOf<String?>(null) }
    var info by remember(uri) { mutableStateOf<MediaAudio.Info?>(null) }
    var problem by remember(uri) { mutableStateOf<String?>(null) }
    var title by remember(uri) { mutableStateOf(vm.mediaName(uri) ?: "Запись") }
    LaunchedEffect(uri) {
        hasKey = withContext(Dispatchers.IO) { vault.exists() }
        runCatching { withContext(Dispatchers.IO) { MediaAudio.info(context, uri) } }
            .onSuccess { info = it }
            .onFailure { problem = (it as? com.hanreader.app.ai.AiFailure)?.userMessage ?: "Не удалось открыть файл записи." }
    }
    val language = com.hanreader.app.lang.Languages.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Распознать запись") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Название книги") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val i = info
                when {
                    problem != null -> Text(problem!!, color = MaterialTheme.colorScheme.error)
                    i == null -> Text("Читаю файл…")
                    else -> {
                        Text((if (i.video) "Видео" else "Аудио") + " · " + Transcript.clock(i.durationMs) + " · язык: ${language.title.lowercase()}")
                        Text("Примерная стоимость: " + usd(MediaImporter.estimateUsd(i.durationMs)) + " (MAI-Transcribe через OpenRouter, с твоего баланса).",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Звук записи будет отправлен в OpenRouter для распознавания. Файл остаётся на телефоне; плеер играет его отсюда.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (hasKey == false) {
                    OutlinedTextField(secret, { secret = it }, label = { Text("API-ключ OpenRouter") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    TextButton(enabled = secret.isNotBlank(), onClick = {
                        val value = secret.trim(); secret = ""
                        scope.launch {
                            val saved = runCatching { withContext(Dispatchers.IO) { vault.save(value) } }.isSuccess
                            hasKey = saved
                            keyMessage = if (saved) "Ключ зашифрован и сохранён на устройстве." else "Ключ не подошёл по формату."
                        }
                    }) { Text("Сохранить ключ") }
                    Text("Ключ отдельный от DeepSeek: openrouter.ai → Keys.", style = MaterialTheme.typography.bodySmall)
                } else if (hasKey == true) {
                    TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { vault.delete() }; hasKey = false } }) {
                        Text("Удалить ключ OpenRouter")
                    }
                }
                keyMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = hasKey == true && info != null && problem == null && title.isNotBlank(),
                onClick = { onStart(title.trim()) }) { Text("Распознать") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } }
    )
}

private fun usd(value: Double) = "$" + String.format(Locale.ROOT, if (value < 0.1) "%.3f" else "%.2f", value)
