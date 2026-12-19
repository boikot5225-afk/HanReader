package com.hanreader.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val DEVELOPER_EMAIL = "boikot5225@gmail.com"
const val DEVELOPER_TELEGRAM = "@SainJust"

/** Each share has its own immutable file. Never replace a prior recipient's URI. */
internal fun diagnosticFile(context: Context, snapshot: String): File {
    val dir = File(context.cacheDir, "shared").apply { mkdirs() }
    val now = System.currentTimeMillis()
    dir.listFiles()?.filter { it.name.startsWith("amauta-log-") && now - it.lastModified() > 86_400_000L }
        ?.forEach { it.delete() }
    return File.createTempFile("amauta-log-", ".txt", dir).apply { writeText(snapshot) }
}

private fun diagnosticIntent(context: Context, title: String, snapshot: String): Intent {
    val file = diagnosticFile(context, snapshot)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_EMAIL, arrayOf(DEVELOPER_EMAIL))
    }
}

@Composable
private fun DiagnosticPreview(speech: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val title = BuildConfig.APP_NAME + if (speech) " · Журнал озвучки" else " · Отчёты о сбоях"
    val snapshot by produceState<String?>(null, speech) {
        value = withContext(Dispatchers.IO) {
            runCatching { if (speech) TtsLog.text(context) else CrashLog.text(context) }.getOrDefault("")
        }
    }
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val body = snapshot
    val lines = remember(body) { body?.lines().orEmpty() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Ниже весь файл. Выбери получателя в меню Android. Для почты указан $DEVELOPER_EMAIL.",
                    style = MaterialTheme.typography.bodySmall)
                if (failed) Text("Не удалось открыть меню отправки.", color = MaterialTheme.colorScheme.error)
                when {
                    body == null -> Text("Готовим просмотр…")
                    body.isBlank() -> Text("Нет записей для отправки.")
                    else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(lines) { line ->
                            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !body.isNullOrBlank() && !sending, onClick = {
                if (body.isNullOrBlank() || sending) return@TextButton
                sending = true
                scope.launch {
                    try {
                        val intent = withContext(Dispatchers.IO) { diagnosticIntent(context, title, body) }
                        context.startActivity(Intent.createChooser(intent, title))
                        close()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        sending = false
                    }
                }
            }) { Text("Отправить") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Закрыть") } }
    )
}

@Composable
internal fun rememberTtsLogPreview(): () -> Unit {
    var showing by remember { mutableStateOf(false) }
    if (showing) DiagnosticPreview(speech = true) { showing = false }
    return { showing = true }
}

@Composable
fun CrashReportsSection() {
    val context = LocalContext.current
    var count by remember { mutableIntStateOf(CrashLog.reports(context).size) }
    var showing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Overline("Отчёты о сбоях")
        Text(
            if (count == 0) "Нет сохранённых отчётов." else "Сохранено отчётов: $count. Проверь данные устройства и описание ошибок перед отправкой.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        if (count > 0) {
            Row {
                TextButton(onClick = { showing = true }) { Text("Посмотреть") }
                TextButton(onClick = { CrashLog.clear(context); count = CrashLog.reports(context).size }) { Text("Удалить") }
            }
        }
    }
    if (showing) DiagnosticPreview(speech = false) { showing = false }
}

@Composable
fun TtsLogSection() {
    val preview = rememberTtsLogPreview()
    var count by remember { mutableIntStateOf(TtsLog.lines().size) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Overline("Журнал озвучки")
        Text(
            "События плеера, настройки устройства и длина фраз. Записей: $count. Посмотри журнал перед отправкой.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        Row {
            TextButton(onClick = preview) { Text("Посмотреть") }
            TextButton(onClick = { TtsLog.clear(); count = 0 }) { Text("Очистить") }
        }
    }
}

@Composable
fun CrashPrompt() {
    val context = LocalContext.current
    val pending = remember { CrashLog.reports(context).filter { it.name.startsWith("crash-") } }
    var open by remember { mutableStateOf(pending.isNotEmpty()) }
    var preview by remember { mutableStateOf(false) }
    if (!open) return
    fun done() {
        open = false
        CrashLog.markSeen(pending)
    }
    if (preview) {
        DiagnosticPreview(speech = false, close = ::done)
        return
    }
    AlertDialog(
        onDismissRequest = ::done,
        title = { Text("Приложение закрылось с ошибкой") },
        text = { Text("Проверь отчёты и при желании отправь их разработчику. После закрытия отчёты останутся в настройках.") },
        confirmButton = { TextButton(onClick = { preview = true }) { Text("Посмотреть") } },
        dismissButton = { TextButton(onClick = ::done) { Text("Не надо") } }
    )
}
