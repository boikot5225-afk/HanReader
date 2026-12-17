package com.hanreader.app.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.launch

@Composable
fun VoiceDialog(onDismiss: () -> Unit, onChanged: () -> Unit = {}) {
    if (Languages.current != Languages.CHINESE) {
        AlertDialog(onDismissRequest = onDismiss, title = { Text("Голос для чтения") },
            text = { Text("Для этого языка используется голос Android. Для работы без интернета скачайте голос на телефон.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Понятно") } })
        return
    }
    val app = LocalContext.current.applicationContext
    val current = remember { Kokoro.voice(app) }
    var selected by remember { mutableStateOf(current) }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Голос для китайского") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Kokoro отправляет текущее и до двух следующих предложений на amauta.saintjust.space. Звук сохраняется в кэше телефона. При сбое используется Android.")
                for (voice in listOf<String?>(null) + Kokoro.voices) {
                    TextButton(enabled = !busy, onClick = { selected = voice }, modifier = Modifier.fillMaxWidth()) {
                        val label = voice?.let { "Kokoro · " + it.substringAfter('_').replaceFirstChar { c -> c.uppercase() } } ?: "Android"
                        Text(if (voice == selected) "✓ $label" else label)
                    }
                }
                if (selected != null) OutlinedTextField(value = token, onValueChange = { token = it.trim(); error = false },
                    enabled = !busy, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(if (current == null) "Ключ сервера" else "Новый ключ (по желанию)") })
                if (error) Text("Не удалось сохранить настройки. Проверьте ключ сервера.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    Kokoro.configure(app, selected, token)
                    onChanged()
                    onDismiss()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { error = true }
                finally { busy = false }
            }
        }) { Text("Сохранить") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Отмена") } })
}
