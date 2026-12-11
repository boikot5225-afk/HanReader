package com.hanreader.app.writing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal sealed interface RecallData {
    data object Typing : RecallData
    data object Loading : RecallData
    data object Unavailable : RecallData
    data class Ready(val characters: List<HanziCharacterData>) : RecallData
}

internal suspend fun loadRecallData(word: String, script: WritingScript = WritingScript.CHINESE,
    load: suspend (String) -> HanziCharacterData?): RecallData {
    val target = word.trim()
    if (!script.recallable(target)) return RecallData.Unavailable
    return try {
        RecallData.Ready(target.map { load(it.toString()) ?: return RecallData.Unavailable })
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { RecallData.Unavailable }
}

@Composable
internal fun rememberRecallData(word: String, enabled: Boolean, script: WritingScript = WritingScript.CHINESE): RecallData {
    if (!enabled) return RecallData.Typing
    val context = LocalContext.current
    return key(word, context, script) {
        val result by produceState<RecallData>(RecallData.Loading) {
            value = loadRecallData(word, script, HanziStrokeDataRepository.get(context, script)::load)
        }
        result
    }
}

/** One assessment for the entire word. Corrected slips still count if no hint was shown. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WritingRecallInput(characters: List<HanziCharacterData>, onFinished: (remembered: Boolean) -> Unit) {
    var index by remember(characters) { mutableIntStateOf(0) }
    var previousHint by remember(characters) { mutableStateOf(false) }
    val finish by rememberUpdatedState(onFinished)
    val character = characters.getOrNull(index) ?: return
    key(index, character) {
        val state = rememberWritingPadState(character.character)
        LaunchedEffect(state.isComplete) {
            if (!state.isComplete) return@LaunchedEffect
            delay(300)
            val usedHint = previousHint || state.hintSerial > 0
            index++
            previousHint = usedHint
            if (index == characters.size) finish(!usedHint)
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                characters.forEachIndexed { position, item ->
                    Surface(shape = RoundedCornerShape(6.dp), color = if (position == index)
                        MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                            if (position < index) Text(item.character, fontFamily = WordFont)
                        }
                    }
                }
            }
            Text(if (state.isComplete) "Знак принят" else strokeFeedbackText(state), style = MaterialTheme.typography.bodySmall)
            StrokeProgress(state)
            CharacterWritingPad(character.character, state,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().semantics { contentDescription = "Поле для письма" },
                preparedData = character)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { state.revealHint() }, enabled = state.canDraw) { Text("Подсказка") }
                TextButton(onClick = { state.undo() }, enabled = state.canDraw && state.canUndo) { Text("Отменить черту") }
            }
        }
    }
}

/**
 * «Не знаю»: the word is traced over its model, one character after another, to remember
 * how it is written. Practice only: nothing here is reported or graded.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WritingTraceInput(characters: List<HanziCharacterData>) {
    var index by remember(characters) { mutableIntStateOf(0) }
    var round by remember(characters) { mutableIntStateOf(0) }
    val finished = index >= characters.size
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Обведи по образцу, чтобы запомнить. Это не засчитывается.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            characters.forEachIndexed { position, item ->
                Surface(shape = RoundedCornerShape(6.dp), color = if (position == index)
                    MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                        Text(item.character, fontFamily = WordFont)
                    }
                }
            }
        }
        if (finished) {
            TextButton(onClick = { index = 0; round++ }) { Text("Обвести ещё раз") }
            return@Column
        }
        val character = characters[index]
        key(round, index, character) {
            val state = rememberWritingPadState(character.character)
            LaunchedEffect(state.isComplete) {
                if (!state.isComplete) return@LaunchedEffect
                delay(400)
                index++
            }
            StrokeProgress(state)
            CharacterWritingPad(character.character, state, showGuide = true,
                modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth().semantics { contentDescription = "Поле для обводки" },
                preparedData = character)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { state.undo() }, enabled = state.canDraw && state.canUndo) { Text("Отменить черту") }
            }
        }
    }
}
