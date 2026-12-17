package com.hanreader.app.reader

import android.media.MediaDataSource
import android.media.MediaPlayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
fun VoiceDialog(onDismiss: () -> Unit, onChanged: () -> Unit = {}, onPreview: () -> Unit = {}) {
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
    var preview by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) preview = null
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(clearing) {
        if (!clearing) return@LaunchedEffect
        val ok = withContext(Dispatchers.IO) { Kokoro.clearCache(app) }
        status = if (ok) "Кэш озвучки очищен" else "Не удалось полностью очистить кэш"
        clearing = false
    }
    LaunchedEffect(preview) {
        val voice = preview ?: return@LaunchedEffect
        playing = false
        status = ""
        try {
            val audio = withContext(Dispatchers.IO) {
                Kokoro.audio(app, voice, "夜色渐深，窗外传来了轻轻的脚步声。") { isActive }
            }
            if (withTimeoutOrNull(20_000L) { playSample(audio) { playing = true } } != true)
                status = "Не удалось воспроизвести образец"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = "Образец недоступен. Проверь подключение к серверу Amauta."
        }
        preview = null
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Голос для китайского") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!paired) Text("Для Kokoro открой библиотеку, выбери «Сервер Amauta» и введи одноразовый код. Включать ИИ для озвучки не нужно.")
                else Text("Kokoro получает текущее и до двух следующих предложений через amauta.saintjust.space. Аудио сохраняется в кэше телефона. При сбое используется Android.")
                if (paired) Text("«Слушать» озвучит одну и ту же пробную фразу без текста книги.",
                    style = MaterialTheme.typography.bodySmall)
                for (voice in listOf<String?>(null) + Kokoro.voices) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = voice == null || paired, onClick = { selected = voice }, modifier = Modifier.weight(1f)) {
                            val label = voice?.let { "Kokoro · " + it.substringAfter('_').replaceFirstChar { c -> c.uppercase() } } ?: "Android"
                            Text(if (voice == selected) "✓ $label" else label)
                        }
                        if (paired && voice != null) TextButton(
                            enabled = !clearing && (preview == null || preview == voice),
                            onClick = {
                                if (preview == voice) preview = null else {
                                    onPreview()
                                    preview = voice
                                }
                            }
                        ) {
                            Text(when {
                                preview != voice -> "Слушать"
                                playing -> "Стоп"
                                else -> "Отмена"
                            })
                        }
                    }
                }
                if (status.isNotEmpty()) Text(status)
                TextButton(enabled = preview == null && !clearing, onClick = { clearing = true }) {
                    Text(if (clearing) "Очистка…" else "Очистить кэш Kokoro (до 64 МБ)")
                }
            }
        },
        confirmButton = { TextButton(onClick = {
            Kokoro.configure(app, selected.takeIf { AmautaDevice.paired(app) })
            if (current != Kokoro.voice(app)) onChanged()
            onDismiss()
        }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } })
}

// Keep the sample in memory. Leaving the dialog releases the player even mid-prepare.
private suspend fun playSample(bytes: ByteArray, onStart: () -> Unit): Boolean {
    val player = MediaPlayer()
    val result = CompletableDeferred<Boolean>()
    try {
        player.setAudioAttributes(ReadAloudMedia.ATTRIBUTES)
        player.setDataSource(object : MediaDataSource() {
            override fun getSize() = bytes.size.toLong()
            override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position < 0 || position >= bytes.size) return -1
                val start = position.toInt()
                val count = minOf(size, bytes.size - start)
                bytes.copyInto(buffer, offset, start, start + count)
                return count
            }
        })
        player.setOnErrorListener { _, _, _ -> result.complete(false); true }
        player.setOnCompletionListener { result.complete(true) }
        player.setOnPreparedListener {
            runCatching { it.start(); onStart() }.onFailure { result.complete(false) }
        }
        player.prepareAsync()
        return result.await()
    } finally {
        player.release()
    }
}
