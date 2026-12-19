package com.hanreader.app.media

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hanreader.app.LexiconIcons
import com.hanreader.app.reader.RecordingNavigationDialog
import com.hanreader.app.reader.VoiceNavigation

/** The recording above the text: the picture for a video, then the time line and the phrase buttons. */
@Composable
internal fun MediaPanel(playback: MediaPlayback, video: Boolean, maxVideoHeight: androidx.compose.ui.unit.Dp,
               onRelink: () -> Unit, onUserSeek: () -> Unit, modifier: Modifier = Modifier,
               originalTranscript: String? = null, voiceNav: VoiceNavigation? = null) {
    var showNavigation by remember { mutableStateOf(false) }
    if (showNavigation && voiceNav != null) {
        RecordingNavigationDialog(voiceNav) { showNavigation = false }
    }
    var showOriginal by remember(originalTranscript) { mutableStateOf(false) }
    if (showOriginal && originalTranscript != null) {
        val pieces = remember(originalTranscript) { originalTranscript.split("\n\n") }
        AlertDialog(onDismissRequest = { showOriginal = false }, title = { Text("Исходная расшифровка") }, text = {
            SelectionContainer {
                LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(pieces) { Text(it) }
                }
            }
        }, confirmButton = { TextButton(onClick = { showOriginal = false }) { Text("Закрыть") } })
    }
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Column {
            if (video && playback.error == null) {
                val ratio = if (playback.videoWidth > 0 && playback.videoHeight > 0) playback.videoWidth.toFloat() / playback.videoHeight else 16f / 9f
                Box(Modifier.fillMaxWidth().heightIn(max = maxVideoHeight).background(Color.Black), contentAlignment = Alignment.Center) {
                    VideoSurface(playback, Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1.4f))
                }
            }
            playback.error?.let { message ->
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRelink) { Text("Указать файл") }
                }
            }
            var dragging by remember { mutableStateOf<Float?>(null) }
            val total = playback.duration.coerceAtLeast(1)
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Transcript.clock(dragging?.toLong() ?: playback.position), style = MaterialTheme.typography.labelSmall)
                Slider(
                    value = (dragging ?: playback.position.toFloat()).coerceIn(0f, total.toFloat()),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = { dragging?.let { playback.seekTo(it.toLong()); onUserSeek() }; dragging = null },
                    valueRange = 0f..total.toFloat(),
                    enabled = playback.ready,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                )
                Text(Transcript.clock(playback.duration), style = MaterialTheme.typography.labelSmall)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = { playback.previous(); onUserSeek() }, enabled = playback.ready) {
                    Icon(LexiconIcons.SkipBack, contentDescription = "Предыдущая фраза")
                }
                IconButton(onClick = playback::toggle, enabled = playback.ready) {
                    Icon(if (playback.playing) LexiconIcons.Pause else LexiconIcons.Play,
                        contentDescription = if (playback.playing) "Пауза" else "Слушать исходную запись", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { playback.next(); onUserSeek() }, enabled = playback.ready) {
                    Icon(LexiconIcons.SkipForward, contentDescription = "Следующая фраза")
                }
                IconButton(onClick = { playback.loop = !playback.loop }) {
                    Icon(LexiconIcons.Repeat,
                        contentDescription = if (playback.loop) "Повтор фразы включён" else "Повторять фразу",
                        tint = if (playback.loop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                }
                TextButton(onClick = { playback.pauseAfter = !playback.pauseAfter }, modifier = Modifier.weight(1f)) {
                    Text("Пауза\nпосле фразы", style = MaterialTheme.typography.labelSmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        color = if (playback.pauseAfter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = {
                    val i = MediaPlayback.SPEEDS.indexOf(playback.speed)
                    playback.setRate(MediaPlayback.SPEEDS[(i + 1) % MediaPlayback.SPEEDS.size])
                }, modifier = Modifier.width(64.dp)) {
                    Text(playback.speed.toString().removeSuffix(".0") + "×")
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (voiceNav != null) TextButton(onClick = { showNavigation = true }, modifier = Modifier.weight(1f)) {
                    Icon(LexiconIcons.Settings, "Звук и текст")
                    Text(voiceNav.source, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium)
                }
                if (originalTranscript != null) TextButton(onClick = { showOriginal = true }, modifier = Modifier.weight(1f)) {
                    Text("Исходная расшифровка", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun VideoSurface(playback: MediaPlayback, modifier: Modifier) {
    AndroidView(modifier = modifier, factory = { context ->
        TextureView(context).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                private var surface: Surface? = null
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    surface = Surface(texture).also(playback::setSurface)
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    playback.setSurface(null)
                    surface?.release()
                    surface = null
                    return true
                }
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
            }
        }
    })
}
