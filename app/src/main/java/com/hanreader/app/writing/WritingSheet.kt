package com.hanreader.app.writing

import android.graphics.Matrix
import android.graphics.Path as AndroidPath
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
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

/** The kanji and kana of a Japanese word for [WritingSheet]: readings and meaning from KANJIDIC2, kana by their romaji. */
@Composable
internal fun rememberJapaneseWritingChars(word: String): List<WritingChar> {
    val context = LocalContext.current
    val table by produceState<KanjiTable?>(null, context) {
        value = try { KanjiTable.load(context) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    return remember(word, table) {
        word.filter(com.hanreader.app.ja.JaScript::isJapanese).map { c ->
            val sign = c.toString()
            val info = table?.get(sign)
            val kana = Kana.clue(sign)
            if (info != null) WritingChar(sign, info.readings, info.meaning)
            else WritingChar(sign, kana?.substringBefore(" · "), kana?.substringAfter(" · ", ""))
        }
    }
}

enum class WritingMode(val label: String) { WATCH("Смотреть"), TRACE("Обвести"), RECALL("Сам") }

/**
 * Writing as a quiet continuation of reading: the reader met a word in the book and is
 * curious how it is written. Watch the strokes, trace them, then write without the model.
 * Nothing is graded or stored, mistakes only bring the next stroke back into view.
 * The square takes all the room the screen has, the controls sit under the thumb.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WritingSheet(
    word: String,
    chars: List<WritingChar>,
    example: com.hanreader.app.WordCard? = null,
    savedCards: List<com.hanreader.app.WordCard> = emptyList(),
    script: WritingScript = WritingScript.CHINESE,
    onDismiss: () -> Unit,
) {
    if (chars.isEmpty()) return
    var index by remember(word) { mutableIntStateOf(0) }
    var mode by remember(word) { mutableStateOf(WritingMode.WATCH) }
    var study by remember(word) { mutableStateOf(false) }
    val current = chars[index.coerceIn(chars.indices)]
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        if (study) {
            Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                HanziStudyScreen(initialSign = current.char, cards = savedCards + listOfNotNull(example), script = script,
                    onClose = { study = false })
            }
            return@Dialog
        }
        CompositionLocalProvider(LocalWritingScript provides script) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(
                    Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(word, fontFamily = WordFont, fontSize = 26.sp)
                            val meaning = listOfNotNull(current.pinyin?.takeIf { it.isNotBlank() }, current.gloss?.takeIf { it.isNotBlank() })
                                .joinToString(" · ")
                            if (meaning.isNotEmpty()) Text(
                                meaning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { study = true }) { Text("Изучить знак") }
                        IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, contentDescription = "Закрыть") }
                    }
                    if (chars.size > 1) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            chars.forEachIndexed { k, c ->
                                FilterChip(
                                    selected = k == index,
                                    onClick = { index = k; mode = WritingMode.WATCH },
                                    label = { Text(c.char, fontFamily = WordFont, fontSize = 20.sp) },
                                )
                            }
                        }
                    }
                    key(current.char, mode) {
                        val area = Modifier.weight(1f).fillMaxWidth()
                        when (mode) {
                            WritingMode.WATCH -> WatchStrokes(current.char, area, onReady = { mode = WritingMode.TRACE })
                            WritingMode.TRACE, WritingMode.RECALL -> WriteStrokes(
                                char = current.char,
                                guide = mode == WritingMode.TRACE,
                                modifier = area,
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
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        WritingMode.entries.forEachIndexed { k, m ->
                            SegmentedButton(
                                selected = m == mode,
                                onClick = { mode = m },
                                shape = SegmentedButtonDefaults.itemShape(k, WritingMode.entries.size),
                                label = { Text(m.label) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The biggest square that fits the space left between the header and the controls. */
@Composable
internal fun PadArea(modifier: Modifier, content: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, maxHeight, 560.dp)
        content(Modifier.size(side))
    }
}

@Composable
private fun WatchStrokes(char: String, modifier: Modifier, onReady: () -> Unit) {
    var replay by remember { mutableIntStateOf(0) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Смотри порядок черт", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PadArea(Modifier.weight(1f).fillMaxWidth()) { StrokeOrderAnimation(char, it, replay) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { replay++ }) { Text("Ещё раз") }
            Button(onClick = onReady) { Text("Обвести") }
        }
    }
}

@Composable
private fun WriteStrokes(char: String, guide: Boolean, modifier: Modifier, nextLabel: String?, onNext: () -> Unit) {
    val state = rememberWritingPadState(char)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            gentleFeedback(state, guide),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        StrokeProgress(state)
        PadArea(Modifier.weight(1f).fillMaxWidth()) {
            CharacterWritingPad(target = char, state = state, modifier = it, showGuide = guide)
        }
        if (state.isComplete) {
            Text(completionSummary(state), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { state.clear() }) { Text("Ещё раз") }
                if (nextLabel != null) Button(onClick = onNext) { Text(nextLabel) }
            }
        } else {
            PadActions(state)
        }
    }
}

/** Hint, undo and restart: large targets in reach of the thumb. */
@Composable
internal fun PadActions(state: WritingPadState) {
    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        PadAction(LexiconIcons.Hint, "Подсказка", state.canDraw) { state.revealHint() }
        PadAction(LexiconIcons.Undo, "Назад", state.canDraw && state.canUndo) { state.undo() }
        PadAction(LexiconIcons.Restart, "Заново", state.canUndo) { state.clear() }
    }
}

@Composable
private fun PadAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(52.dp)) {
            Icon(icon, contentDescription = label)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One dot per stroke: done, the one to write now, still ahead. */
@Composable
internal fun StrokeProgress(state: WritingPadState) {
    val total = state.totalStrokes
    if (total == 0) {
        Spacer(Modifier.height(10.dp))
        return
    }
    val done = state.completedStrokeCount
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.semantics { contentDescription = "Черт: $done из $total" }) {
        if (total <= 24) repeat(total) { k ->
            val color = when {
                k < done -> colors.primary
                k == done && !state.isComplete -> colors.primary.copy(alpha = 0.45f)
                else -> colors.outlineVariant
            }
            Box(Modifier.size(if (k == done && !state.isComplete) 10.dp else 8.dp).background(color, CircleShape))
        }
        Text("  $done / $total", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
}

internal fun completionSummary(state: WritingPadState): String = when {
    state.hintSerial > 0 -> "Готово, с подсказкой"
    state.mistakeCount == 0 -> "Без единой ошибки"
    else -> "Готово · поправок: ${state.mistakeCount}"
}

/** Never «неверно»: a miss only points to what to try next. */
internal fun gentleFeedback(state: WritingPadState, guide: Boolean): String = when {
    state.dataStatus != StrokeDataStatus.Ready -> strokeFeedbackText(state)
    state.isComplete -> if (state.hintSerial == 0) "Получилось" else "Получилось с подсказкой"
    state.hintVisible -> strokeFeedbackText(state)
    state.completedStrokeCount == 0 && state.lastEvaluation == null ->
        if (guide) "Веди от точки по стрелке" else "Напиши по памяти"
    state.lastEvaluation?.issue == StrokeIssue.Correct || state.lastEvaluation == null ->
        if (guide) "Следующая черта подсвечена" else "Дальше"
    else -> strokeFeedbackText(state)
}

/** Draws the strokes one after another, the brush following each stroke's median. */
@Composable
fun StrokeOrderAnimation(char: String, modifier: Modifier = Modifier, replay: Int = 0) {
    val context = LocalContext.current
    val script = LocalWritingScript.current
    val result by produceState<Result<HanziCharacterData?>?>(null, char, script) {
        value = try { Result.success(HanziStrokeDataRepository.get(context, script).load(char)) }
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
