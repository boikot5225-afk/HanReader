package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.hanreader.app.BookEntity
import com.hanreader.app.media.MediaPlayback
import com.hanreader.app.media.MediaTimeline
import kotlinx.coroutines.launch

/** A button promises the chosen route. The player's live status separately reports fallback. */
internal fun Kokoro.Choice.bookLabel(): String {
    val name = voice?.substringAfter('_')?.replaceFirstChar { it.uppercase() } ?: return "Android"
    return when (mode) {
        Kokoro.Mode.ANDROID -> "Android"
        Kokoro.Mode.STRICT -> "Kokoro · $name"
        Kokoro.Mode.AUTO -> "Kokoro · $name → Android"
    }
}

internal class VoiceNavigation(
    val reader: ReadAloud,
    val playback: MediaPlayback,
    val source: String,
    val goToVoice: (() -> Unit)?,
    val listenHere: (() -> Unit)?
) {
    val bookSource get() = reader.bookSource
    val follow get() = reader.followVoice
}

/** Jump once without changing the saved follow preference, or move sound to the visible text. */
@Composable
internal fun voiceNavigation(
    reader: ReadAloud,
    playback: MediaPlayback,
    timeline: MediaTimeline?,
    mediaBlocks: List<Int>,
    chapter: ChapterContent?,
    visible: List<WikiVisibleSpan>,
    book: BookEntity,
    scroll: (suspend (Int, Int) -> Unit)?,
    open: (Int, Int, Int) -> Unit,
    hideChrome: () -> Unit
): VoiceNavigation {
    val scope = rememberCoroutineScope()
    val recording = timeline?.takeUnless { reader.active }
    val cue = recording?.sentences?.getOrNull(playback.sentence)
    val spoken = reader.current?.takeIf { reader.active }
    fun move(ch: Int, block: Int, char: Int) {
        hideChrome()
        if (ch != chapter?.index) open(ch, block, char)
        else scope.launch { scroll?.invoke(block, char) }
    }
    val jump: (() -> Unit)? = when {
        cue != null && playback.ready -> {
            {
                val block = if (chapter?.index == cue.chapter) mediaBlocks.getOrNull(cue.paragraph) else cue.paragraph
                if (block != null) move(cue.chapter, block, playback.followOffset ?: cue.span.start)
            }
        }
        spoken != null -> {
            { move(spoken.chapter, spoken.block, reader.confirmedOffset ?: spoken.start) }
        }
        else -> null
    }
    val first = visible.firstOrNull { recording == null || mediaBlocks.binarySearch(it.block) >= 0 }
    val saved = book.takeIf { it.chapterIndex == chapter?.index }
    val block = first?.block ?: saved?.blockIndex ?: 0
    val char = first?.start ?: saved?.charOffset ?: 0
    val listen: (() -> Unit)? = when {
        chapter == null -> null
        recording != null -> {
            val sentence = remember(recording, chapter.index, mediaBlocks, block, char) {
                val paragraph = mediaBlocks.binarySearch(block)
                if (paragraph < 0) -1 else recording.sentenceFor(chapter.index, paragraph, char)
            }
            if (!playback.ready || sentence < 0) null else ({
                hideChrome()
                playback.playSentence(sentence)
            })
        }
        else -> {
            {
                hideChrome()
                if (playback.playing) playback.pause()
                if (reader.playing) reader.pause()
                reader.start(chapter, block, char)
            }
        }
    }
    return VoiceNavigation(reader, playback, if (recording == null) reader.bookSource else "Исходная запись", jump, listen)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoiceNavigationActions(nav: VoiceNavigation, onDismiss: () -> Unit) {
    Text(nav.source, style = MaterialTheme.typography.titleSmall)
    Row(
        Modifier.fillMaxWidth().toggleable(value = nav.follow, role = Role.Switch, onValueChange = {
            nav.reader.changeFollow(it)
            if (it && !nav.reader.playing && !nav.playback.playing) nav.goToVoice?.invoke()
        }),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Следовать за голосом", Modifier.weight(1f))
        Switch(checked = nav.follow, onCheckedChange = null)
    }
    Text(
        if (nav.follow) "Текст движется вместе со звуком." else "Можно листать текст независимо от звука.",
        style = MaterialTheme.typography.bodySmall
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(enabled = nav.goToVoice != null, onClick = { onDismiss(); nav.goToVoice?.invoke() }) {
            Text("К голосу")
        }
        TextButton(enabled = nav.listenHere != null, onClick = { onDismiss(); nav.listenHere?.invoke() }) {
            Text("Слушать отсюда")
        }
    }
}

@Composable
internal fun RecordingNavigationDialog(nav: VoiceNavigation, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Звук и текст") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                VoiceNavigationActions(nav, onDismiss)
                val playback = nav.playback
                TextButton(enabled = !nav.reader.active && playback.canListenWithoutText, onClick = {
                    if (!nav.reader.active) {
                        onDismiss()
                        playback.listenWithoutText()
                    }
                }) { Text("Скрыть текст и слушать запись") }
                if (!playback.canListenWithoutText) Text(
                    playback.error ?: if (!playback.ready) "Подготовка записи…" else "В записи нет разметки фраз.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } }
    )
}

@Composable
internal fun ReadAloudMessage(reader: ReadAloud, modifier: Modifier = Modifier) {
    if (reader.message.isBlank()) return
    val context = LocalContext.current
    Snackbar(modifier, actionOnNewLine = true, action = {
        Row {
            TextButton(onClick = {
                reader.logState("ОТЧЁТ после сообщения")
                com.hanreader.app.shareTtsLog(context)
            }) { Text("Журнал", color = MaterialTheme.colorScheme.inversePrimary) }
            if (reader.canRetry) TextButton(onClick = reader::resume) {
                Text("Повторить", color = MaterialTheme.colorScheme.inversePrimary)
            }
        }
    }) { Text(reader.message) }
}
