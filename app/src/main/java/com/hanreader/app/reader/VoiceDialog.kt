package com.hanreader.app.reader

import android.media.MediaDataSource
import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hanreader.app.ai.AmautaDevice
import com.hanreader.app.lang.Languages

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun VoiceDialog(onDismiss: () -> Unit, onChanged: () -> Unit = {}, onPreview: () -> Unit = {}) {
    val language = Languages.current
    val voices = Kokoro.voicesFor(language)
    val app = LocalContext.current.applicationContext
    val current = remember(language) { Kokoro.choice(app, language) }
    var mode by remember(language) { mutableStateOf(current.mode) }
    var selected by remember(language) { mutableStateOf(current.voice ?: voices.firstOrNull()) }
    val paired = AmautaDevice.paired(app)
    var preview by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusVoice by remember { mutableStateOf<String?>(null) }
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
        statusVoice = null
        status = ""
        val ok = withContext(Dispatchers.IO) { Kokoro.clearCache(app) }
        status = if (ok) "Кэш озвучки очищен" else "Не удалось полностью очистить кэш"
        clearing = false
    }
    LaunchedEffect(preview) {
        val voice = preview ?: return@LaunchedEffect
        playing = false
        status = ""
        statusVoice = voice
        try {
            val audio = withContext(Dispatchers.IO) {
                Kokoro.audio(app, voice, Kokoro.sample(language)) { isActive }
            }
            if (withTimeoutOrNull(20_000L) { playKokoroAudio(audio) { playing = true } } != true)
                status = "Не удалось воспроизвести образец"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "Kokoro · ${Kokoro.failure(e).reason}"
        }
        preview = null
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Озвучка · ${language.title}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Книга и аудирование · " + Kokoro.Choice(mode, selected).bookLabel(),
                    style = MaterialTheme.typography.titleSmall)
                Text("Словарь и карточки · " + Kokoro.Choice(mode, selected).bookLabel(), style = MaterialTheme.typography.bodyMedium)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in Kokoro.Mode.entries) {
                        FilterChip(selected = mode == option,
                            enabled = option == Kokoro.Mode.ANDROID || paired && voices.isNotEmpty(),
                            onClick = { preview = null; status = ""; mode = option },
                            label = { Text(if (option == mode) "✓ ${option.label}" else option.label) })
                    }
                }
                Text(when (mode) {
                    Kokoro.Mode.ANDROID -> "Для чтения без сети скачай системный голос на телефон."
                    Kokoro.Mode.STRICT -> "Строгий режим. При сбое чтение остановится на текущей фразе. Можно повторить без перехода на Android."
                    Kokoro.Mode.AUTO -> "Если Kokoro недоступен, Android дочитает фразу. На следующей снова попробуем Kokoro."
                }, style = MaterialTheme.typography.bodySmall)
                if (!paired) Text("Для Kokoro подключи телефон в настройках «Сервер Amauta».")
                if (mode != Kokoro.Mode.ANDROID && paired) {
                    Text("В словаре и карточках на amauta.saintjust.space отправляется озвучиваемое слово или пример, в том числе при автоозвучке. В книге — текущее и до двух следующих предложений. «Слушать» использует пробную фразу и не меняет выбор.",
                        style = MaterialTheme.typography.bodySmall)
                    for (voice in voices) {
                        val accent = when (voice.first()) { 'a' -> "США"; 'b' -> "Британия"; else -> "Kokoro" }
                        val label = "$accent · " + voice.substringAfter('_').replaceFirstChar { it.uppercase() }
                        val failed = status.isNotEmpty() && statusVoice == voice
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { selected = voice; status = ""; preview = null }, modifier = Modifier.weight(1f)) {
                                Text(if (voice == selected) "✓ $label" else label)
                            }
                            val action = when {
                                failed -> "Повторить"
                                preview != voice -> "Слушать"
                                playing -> "Стоп"
                                else -> "Отмена"
                            }
                            TextButton(
                                modifier = Modifier.semantics { contentDescription = "$action · $label" },
                                enabled = !clearing && (preview == null || preview == voice),
                                onClick = {
                                    if (preview == voice) preview = null else {
                                        onPreview()
                                        status = ""
                                        playing = false
                                        preview = voice
                                    }
                                }
                            ) { Text(action) }
                        }
                        if (failed) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled = preview == null && !clearing, onClick = { clearing = true }) {
                        Text(if (clearing) "Очистка…" else "Очистить кэш Kokoro (до 64 МБ)")
                    }
                }
                if (status.isNotEmpty() && statusVoice == null) Text(status)
            }
        },
        confirmButton = { TextButton(enabled = mode == Kokoro.Mode.ANDROID || paired && selected != null, onClick = {
            if (mode != Kokoro.Mode.ANDROID && !AmautaDevice.paired(app)) {
                statusVoice = null
                status = "Требуется подключение к серверу Amauta"
                return@TextButton
            }
            Kokoro.configure(app, language, Kokoro.Choice(mode, selected))
            if (current != Kokoro.choice(app, language)) onChanged()
            onDismiss()
        }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } })
}

// Keep the sample in memory. Leaving the dialog releases the player even mid-prepare.
internal suspend fun playKokoroAudio(bytes: ByteArray, rate: Float = 1f, onStart: () -> Unit = {}): Boolean {
    val playback = kotlin.coroutines.coroutineContext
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
            if (!playback.isActive) return@setOnPreparedListener
            runCatching {
                it.start()
                if (rate != 1f) it.playbackParams = it.playbackParams.setSpeed(rate)
                onStart()
            }.onFailure { result.complete(false) }
        }
        player.prepareAsync()
        return result.await()
    } finally {
        player.release()
    }
}
