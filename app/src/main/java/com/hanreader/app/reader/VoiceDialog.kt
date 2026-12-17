package com.hanreader.app.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.hanreader.app.ai.AmautaDevice
import com.hanreader.app.lang.Languages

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
    val paired = AmautaDevice.paired(app)
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Голос для китайского") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!paired) Text("Для Kokoro открой библиотеку, выбери «Сервер Amauta» и введи одноразовый код. Включать ИИ для озвучки не нужно.")
                else Text("Kokoro получает текущее и до двух следующих предложений через amauta.saintjust.space. Аудио сохраняется в кэше телефона. При сбое используется Android.")
                for (voice in listOf<String?>(null) + Kokoro.voices) {
                    TextButton(enabled = voice == null || paired, onClick = { selected = voice }, modifier = Modifier.fillMaxWidth()) {
                        val label = voice?.let { "Kokoro · " + it.substringAfter('_').replaceFirstChar { c -> c.uppercase() } } ?: "Android"
                        Text(if (voice == selected) "✓ $label" else label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = {
            Kokoro.configure(app, selected.takeIf { AmautaDevice.paired(app) })
            onChanged()
            onDismiss()
        }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } })
}
