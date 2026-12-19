package com.hanreader.app.media

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconIcons

/** The same player and cue list as MediaPanel, without a video surface or the transcript. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordingListeningScreen(playback: MediaPlayback, onReturn: (Int, Int, Int) -> Unit) {
    val sentences = playback.timeline?.sentences.orEmpty()
    val index = playback.listeningSentence
    val cue = sentences.getOrNull(index)
    fun leave() {
        if (!playback.audioOnly) return
        val heard = sentences.getOrNull(playback.listeningSentence)
        val offset = if (playback.listeningSentence == playback.sentence) playback.followOffset else null
        playback.closeAudioOnly()
        if (heard != null) onReturn(heard.chapter, heard.paragraph, offset ?: heard.span.start)
    }
    BackHandler(onBack = ::leave)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::leave) { Icon(LexiconIcons.Back, "Вернуться к тексту") }
                Text("Исходная запись", style = MaterialTheme.typography.titleLarge)
            }
            if (cue == null || !playback.canListenWithoutText) {
                Text(playback.error ?: "Для аудирования нужна запись с разметкой фраз.")
                TextButton(onClick = ::leave) { Text("К книге") }
                return@Column
            }
            Text("Раздел ${cue.chapter + 1} · фраза ${index + 1} из ${sentences.size}",
                style = MaterialTheme.typography.titleMedium)
            RecordingTime(playback)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = playback::toggle) {
                    Icon(if (playback.playing) LexiconIcons.Pause else LexiconIcons.Play, null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (playback.playing) "Пауза" else "Продолжить")
                }
                OutlinedButton(onClick = playback::replay) { Text("Ещё раз без текста") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = index > 0, onClick = { playback.playSentence(index - 1) }) { Text("← Предыдущая") }
                TextButton(enabled = index < sentences.lastIndex, onClick = { playback.playSentence(index + 1) }) {
                    Text("Следующая →")
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = playback.loop, onClick = {
                    playback.loop = !playback.loop
                    if (playback.loop) playback.pauseAfter = false
                }, label = { Text("Повтор фразы") })
                FilterChip(selected = playback.pauseAfter, onClick = {
                    playback.pauseAfter = !playback.pauseAfter
                    if (playback.pauseAfter) playback.loop = false
                }, label = { Text("Пауза после фразы") })
            }
            Text("Скорость")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (rate in MediaPlayback.SPEEDS) FilterChip(selected = playback.speed == rate,
                    onClick = { playback.setRate(rate) }, label = { Text(rate.toString().removeSuffix(".0") + "×") })
            }
            OutlinedButton(onClick = ::leave) { Text("К месту звучания в тексте") }
        }
    }
}

@Composable
private fun RecordingTime(playback: MediaPlayback) {
    Text("${Transcript.clock(playback.position)} / ${Transcript.clock(playback.duration)}",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
