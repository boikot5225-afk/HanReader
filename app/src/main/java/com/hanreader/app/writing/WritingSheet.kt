package com.hanreader.app.writing

import android.graphics.Matrix
import android.graphics.Path as AndroidPath
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hanreader.app.LexiconIcons
import com.hanreader.app.WordFont
import kotlinx.coroutines.CancellationException

/** One character of the word the reader wants to write. */
data class WritingChar(val char: String, val pinyin: String?, val gloss: String?)

enum class WritingMode(val label: String) { WATCH("Смотреть"), TRACE("Обвести"), RECALL("Сам") }

/**
 * Writing as a quiet continuation of reading: the reader met a word in the book and is
 * curious how it is written. Watch the strokes, trace them, then write without the model.
 * Nothing is graded or stored, mistakes only bring the next stroke back into view.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WritingSheet(word: String, chars: List<WritingChar>, onDismiss: () -> Unit) {
    if (chars.isEmpty()) return
    var index by remember(word) { mutableIntStateOf(0) }
    var mode by remember(word) { mutableStateOf(WritingMode.WATCH) }
    val current = chars[index.coerceIn(chars.indices)]
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(word, Modifier.weight(1f), fontFamily = WordFont, fontSize = 26.sp)
                    IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, contentDescription = "Закрыть") }
                }
                if (chars.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        chars.forEachIndexed { k, c ->
                            FilterChip(
                                selected = k == index,
                                onClick = { index = k; mode = WritingMode.WATCH },
                                label = { Text(c.char, fontFamily = WordFont, fontSize = 20.sp) },
                            )
                        }
                    }
                }
                Text(
                    listOfNotNull(current.pinyin?.takeIf { it.isNotBlank() }, current.gloss?.takeIf { it.isNotBlank() }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WritingMode.entries.forEach { m ->
                        FilterChip(selected = m == mode, onClick = { mode = m }, label = { Text(m.label) })
                    }
                }
                val padModifier = Modifier.widthIn(max = 420.dp).fillMaxWidth()
                key(current.char, mode) {
                    when (mode) {
                        WritingMode.WATCH -> WatchStrokes(current.char, padModifier, onReady = { mode = WritingMode.TRACE })
                        WritingMode.TRACE, WritingMode.RECALL -> WriteStrokes(
                            char = current.char,
                            guide = mode == WritingMode.TRACE,
                            modifier = padModifier,
                            nextLabel = when {
                                mode == WritingMode.TRACE -> "Сам, без образца"
                                index < chars.lastIndex -> "Следующий: ${chars[index + 1].char}"
                                else -> null
                            },
                            onNext = {
                                if (mode == WritingMode.TRACE) mode = WritingMode.RECALL
                                else if (index < chars.lastIndex) { index++; mode = WritingMode.WATCH }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun WatchStrokes(char: String, modifier: Modifier, onReady: () -> Unit) {
    var replay by remember { mutableIntStateOf(0) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StrokeOrderAnimation(char, modifier, replay)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = { replay++ }) { Text("Ещё раз") }
            OutlinedButton(onClick = onReady) { Text("Обвести") }
        }
    }
}

@Composable
private fun WriteStrokes(char: String, guide: Boolean, modifier: Modifier, nextLabel: String?, onNext: () -> Unit) {
    val state = rememberWritingPadState(char)
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            gentleFeedback(state, guide),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CharacterWritingPad(target = char, state = state, modifier = modifier, showGuide = guide)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.isComplete) {
                TextButton(onClick = { state.clear() }) { Text("Ещё раз") }
                if (nextLabel != null) OutlinedButton(onClick = onNext) { Text(nextLabel) }
            } else {
                TextButton(onClick = { state.revealHint() }, enabled = state.canDraw) { Text("Подсказка") }
                TextButton(onClick = { state.undo() }, enabled = state.canUndo) { Text("Назад") }
                TextButton(onClick = { state.clear() }, enabled = state.canUndo) { Text("Заново") }
            }
        }
    }
}

/** Never «неверно»: a miss only points to what to try next. */
internal fun gentleFeedback(state: WritingPadState, guide: Boolean): String = when {
    state.dataStatus != StrokeDataStatus.Ready -> strokeFeedbackText(state)
    state.isComplete -> if (state.hintSerial == 0) "Получилось" else "Получилось с подсказкой"
    state.hintVisible -> strokeFeedbackText(state)
    state.completedStrokeCount == 0 && state.lastEvaluation == null ->
        if (guide) "Веди по серому образцу · ${state.totalStrokes} черт" else "Напиши по памяти · ${state.totalStrokes} черт"
    state.lastEvaluation?.issue == StrokeIssue.Correct || state.lastEvaluation == null ->
        "Черта ${state.expectedStrokeIndex + 1} из ${state.totalStrokes}"
    else -> strokeFeedbackText(state)
}

/** Draws the strokes one after another, the brush following each stroke's median. */
@Composable
fun StrokeOrderAnimation(char: String, modifier: Modifier = Modifier, replay: Int = 0) {
    val context = LocalContext.current
    val result by produceState<Result<HanziCharacterData?>?>(null, char) {
        value = try { Result.success(HanziStrokeDataRepository.get(context).load(char)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val data = result?.getOrNull()
    val progress = remember(char) { Animatable(0f) }
    val strokes = data?.strokeShapes?.size ?: 0
    LaunchedEffect(data, replay) {
        if (strokes == 0) return@LaunchedEffect
        progress.snapTo(0f)
        progress.animateTo(strokes.toFloat(), tween(durationMillis = strokes * 650, easing = LinearEasing))
    }
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    val ghost = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
    val ink = MaterialTheme.colorScheme.onSurface
    val brush = MaterialTheme.colorScheme.primary
    Box(modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp)).background(surface), contentAlignment = Alignment.Center) {
        val d = data
        if (d == null) {
            val message = when {
                result == null -> "Загружаю порядок черт…"
                result?.isFailure == true -> "Не удалось открыть локальную базу черт."
                else -> "Для этого знака нет данных о порядке черт."
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(char, fontFamily = WordFont, fontSize = 100.sp, color = ink)
                Text(message, Modifier.padding(horizontal = 12.dp), textAlign = TextAlign.Center)
            }
        } else {
            Canvas(Modifier.fillMaxSize()) {
                drawWritingGrid(grid)
                d.strokeShapes.forEach { drawNormalizedShape(it, ghost) }
                val done = progress.value.toInt()
                for (k in 0 until minOf(done, strokes)) drawNormalizedShape(d.strokeShapes[k], ink)
                if (done < strokes) {
                    val part = progress.value - done
                    val median = d.medians.getOrNull(done).orEmpty()
                    val clip = AndroidPath(d.strokeShapes[done]).apply {
                        transform(Matrix().apply { setScale(size.width, size.height) })
                    }.asComposePath()
                    clipPath(clip) {
                        drawSmoothStrokePath(StrokeGeometry.partial(median, part), brush, size.minDimension * 0.16f)
                    }
                }
            }
        }
    }
}
