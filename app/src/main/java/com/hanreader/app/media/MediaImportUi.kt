package com.hanreader.app.media

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hanreader.app.ai.AiKeyVault
import com.hanreader.app.reader.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * «Аудио или видео → текст»: pick a recording, see its length and price, send it. Recognition runs
 * in the background ([MediaTranscription]): the progress is a card here and a notification, the
 * reader goes on reading meanwhile; the finished book appears in the library.
 */
@Composable
fun MediaImportSection(vm: ReaderViewModel, onOpen: (Long) -> Unit) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf<Uri?>(null) }
    var askCancel by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) picked = uri }
    val state by MediaTranscription.state.collectAsState()
    val busy = state is MediaImportState.Working || (state as? MediaImportState.Failed)?.canResume == true
    TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("audio/*", "video/*")) }) { Text("Аудио или видео → текст с плеером") }
    when (val s = state) {
        is MediaImportState.Working -> MediaCard(s.title.ifBlank { "Распознаю запись" }) {
            Text(s.stage)
            val fraction = s.progress
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Идёт в фоне: можно читать, сворачивать приложение и выключать экран. Готовые части сохраняются — после обрыва связи распознавание продолжится с того же места.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { askCancel = true }) { Text("Отменить") }
            }
        }
        is MediaImportState.Done -> AlertDialog(
            onDismissRequest = MediaTranscription::clear,
            title = { Text("Текст готов") },
            text = {
                val other = com.hanreader.app.lang.Languages.AVAILABLE.firstOrNull { it.tag == s.language }
                    ?.takeIf { it != com.hanreader.app.lang.Languages.current }
                Text("Запись ${s.minutes} мин стала книгой. Сверху плеер, текст подсвечивается вслед за речью; нажми на слово — перевод." +
                    (s.costUsd?.let { "\nСтоимость распознавания: " + usd(it) } ?: "") +
                    (other?.let { "\nКнига в библиотеке языка «${it.title.lowercase()}»." } ?: ""))
            },
            confirmButton = {
                val sameLanguage = s.language.isEmpty() || s.language == com.hanreader.app.lang.Languages.current.tag
                if (sameLanguage) TextButton(onClick = { MediaTranscription.clear(); onOpen(s.bookId) }) { Text("Открыть") }
                else TextButton(onClick = MediaTranscription::clear) { Text("Понятно") }
            },
            dismissButton = { TextButton(onClick = MediaTranscription::clear) { Text("Позже") } }
        )
        is MediaImportState.Failed -> if (s.canResume) MediaCard(s.title.ifBlank { "Распознавание остановлено" }) {
            Text(s.message, color = MaterialTheme.colorScheme.error)
            Text(if (s.canSkipReview) "Распознавание завершено. Можно продолжить проверку DeepSeek или создать книгу из исходного текста."
                else "Уже распознанные части сохранены. «Продолжить» отправит оставшиеся.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (s.canSkipReview) TextButton(onClick = { MediaTranscription.resume(context, skipReview = true) }) {
                Text("Создать книгу без правок")
            } else ReplaceKey()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { askCancel = true }) { Text("Удалить") }
                TextButton(onClick = { MediaTranscription.resume(context) }) { Text("Продолжить") }
            }
        } else AlertDialog(
            onDismissRequest = MediaTranscription::clear,
            title = { Text("Не получилось") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = MediaTranscription::clear) { Text("Закрыть") } }
        )
        MediaImportState.Idle -> picked?.let { uri ->
            MediaImportDialog(vm, uri, onStart = { title, reviewText ->
                picked = null
                MediaTranscription.start(context, uri, title, com.hanreader.app.lang.Languages.current, reviewText)
            }, onClose = { picked = null })
        }
    }
    if (askCancel) AlertDialog(
        onDismissRequest = { askCancel = false },
        title = { Text("Остановить распознавание?") },
        text = { Text("Уже распознанные части будут удалены, а запись придётся отправить заново.") },
        confirmButton = { TextButton(onClick = { askCancel = false; MediaTranscription.cancel(context) }) { Text("Остановить") } },
        dismissButton = { TextButton(onClick = { askCancel = false }) { Text("Не останавливать") } }
    )
}

/** A new OpenRouter key for a stopped job (a wrong key, an exhausted one), without losing its pieces. */
@Composable
private fun ReplaceKey() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    if (!open) TextButton(onClick = { open = true; message = null }) { Text("Сменить ключ OpenRouter") }
    else {
        OutlinedTextField(secret, { secret = it }, label = { Text("Новый API-ключ OpenRouter") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        TextButton(enabled = secret.isNotBlank(), onClick = {
            val value = secret.trim(); secret = ""
            scope.launch {
                val saved = runCatching { withContext(Dispatchers.IO) { OpenRouterTranscriber.vault(context).save(value) } }.isSuccess
                message = if (saved) "Ключ заменён. Нажми «Продолжить»." else "Ключ не подошёл по формату."
                if (saved) open = false
            }
        }) { Text("Сохранить ключ") }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun MediaCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun MediaImportDialog(vm: ReaderViewModel, uri: Uri, onStart: (String, Boolean) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vault = remember(context) { OpenRouterTranscriber.vault(context) }
    var hasKey by remember { mutableStateOf<Boolean?>(null) }
    var hasDeepSeek by remember(uri) { mutableStateOf(false) }
    var reviewText by remember(uri) { mutableStateOf(false) }
    var secret by remember { mutableStateOf("") }
    var keyMessage by remember { mutableStateOf<String?>(null) }
    var info by remember(uri) { mutableStateOf<MediaAudio.Info?>(null) }
    var problem by remember(uri) { mutableStateOf<String?>(null) }
    var title by remember(uri) { mutableStateOf(vm.mediaName(uri) ?: "Запись") }
    LaunchedEffect(uri) {
        hasDeepSeek = withContext(Dispatchers.IO) { AiKeyVault(context).exists() }
        reviewText = hasDeepSeek
        hasKey = withContext(Dispatchers.IO) { vault.exists() }
        runCatching { withContext(Dispatchers.IO) { MediaAudio.info(context, uri) } }
            .onSuccess { info = it }
            .onFailure { problem = (it as? com.hanreader.app.ai.AiFailure)?.userMessage ?: "Не удалось открыть файл записи." }
    }
    val language = com.hanreader.app.lang.Languages.current
    // Android 13+: the progress and «Текст готов» notifications need a permission; recognition runs either way.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onStart(title.trim(), reviewText) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Распознать запись") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Название книги") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val i = info
                when {
                    problem != null -> Text(problem!!, color = MaterialTheme.colorScheme.error)
                    i == null -> Text("Читаю файл…")
                    else -> {
                        Text((if (i.video) "Видео" else "Аудио") + " · " + Transcript.clock(i.durationMs) + " · язык: ${language.title.lowercase()}")
                        Text("Примерная стоимость распознавания: " + usd(MediaImporter.estimateUsd(i.durationMs)) + " (MAI-Transcribe через OpenRouter).",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Звук записи будет отправлен в OpenRouter для распознавания. Файл остаётся на телефоне; плеер играет его отсюда. Распознавание идёт в фоне — можно сразу читать.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(reviewText, { reviewText = it }, enabled = hasDeepSeek)
                    Text("Исправить текст и оформить диалоги через DeepSeek")
                }
                if (reviewText) Text("Перед созданием книги DeepSeek Flash получит текст записи. Проверка оплачивается отдельно с баланса DeepSeek.",
                    style = MaterialTheme.typography.bodySmall)
                else if (!hasDeepSeek) Text("Для проверки текста сохрани ключ DeepSeek в настройках.",
                    style = MaterialTheme.typography.bodySmall)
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
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else onStart(title.trim(), reviewText)
                }) { Text("Распознать") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } }
    )
}

private fun usd(value: Double) = "$" + String.format(Locale.ROOT, if (value < 0.1) "%.3f" else "%.2f", value)
