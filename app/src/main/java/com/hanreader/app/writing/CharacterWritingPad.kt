package com.hanreader.app.writing

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

data class AcceptedStrokeVisual(
    val strokeIndex: Int,
    val shape: AndroidPath,
    val startOffsetX: Float,
    val startOffsetY: Float,
)

/** Writing state: raw input is temporary, an accepted stroke snaps to the model stroke. */
@Stable
class WritingPadState internal constructor() {
    var acceptedStrokes by mutableStateOf<List<List<StrokePoint>>>(emptyList())
        private set
    var acceptedStrokeShapes by mutableStateOf<List<AcceptedStrokeVisual>>(emptyList())
        private set
    internal var activeStroke by mutableStateOf<List<StrokePoint>>(emptyList())
        private set
    internal var rejectedStroke by mutableStateOf<List<StrokePoint>>(emptyList())
        private set

    var dataStatus by mutableStateOf(StrokeDataStatus.Idle)
        private set
    var expectedStrokeIndex by mutableIntStateOf(0)
        private set
    var totalStrokes by mutableIntStateOf(0)
        private set
    var mistakeCount by mutableIntStateOf(0)
        private set
    var consecutiveMistakes by mutableIntStateOf(0)
        private set
    var lastEvaluation by mutableStateOf<StrokeEvaluation?>(null)
        private set
    var hintVisible by mutableStateOf(false)
        private set
    var hintSerial by mutableIntStateOf(0)
        private set
    var acceptedSerial by mutableIntStateOf(0)
        private set
    var rejectedSerial by mutableIntStateOf(0)
        private set

    private var loadedTarget by mutableStateOf("")
    private var medians: List<List<StrokePoint>> = emptyList()
    private var strokeShapes: List<AndroidPath> = emptyList()
    private var acceptedStrokeIndices: List<Int> = emptyList()
    private var remainingStrokeIndices: List<Int> = emptyList()

    val completedStrokeCount: Int
        get() = acceptedStrokeIndices.size
    val strokeCount: Int
        get() = completedStrokeCount + if (activeStroke.isEmpty()) 0 else 1
    val canUndo: Boolean
        get() = acceptedStrokeIndices.isNotEmpty() || activeStroke.isNotEmpty()
    val isComplete: Boolean
        get() = dataStatus == StrokeDataStatus.Ready &&
            totalStrokes > 0 && remainingStrokeIndices.isEmpty()
    val canDraw: Boolean
        get() = dataStatus == StrokeDataStatus.Ready && !isComplete
    val expectedMedian: List<StrokePoint>?
        get() = medians.getOrNull(expectedStrokeIndex)
    val expectedShape: AndroidPath?
        get() = strokeShapes.getOrNull(expectedStrokeIndex)
    val guideShapes: List<AndroidPath>
        get() = strokeShapes

    internal fun prepareLoading(target: String) {
        if (loadedTarget == target && dataStatus != StrokeDataStatus.Idle) return
        loadedTarget = target
        dataStatus = StrokeDataStatus.Loading
        resetForNewTarget()
    }

    internal fun installData(
        target: String,
        data: HanziCharacterData?,
        failed: Boolean = false,
    ) {
        if (target != loadedTarget) return
        medians = data?.medians.orEmpty()
        strokeShapes = data?.strokeShapes.orEmpty()
        totalStrokes = minOf(medians.size, strokeShapes.size)
        remainingStrokeIndices = (0 until totalStrokes).toList()
        expectedStrokeIndex = remainingStrokeIndices.firstOrNull() ?: totalStrokes
        dataStatus = when {
            failed -> StrokeDataStatus.Error
            totalStrokes == 0 -> StrokeDataStatus.Missing
            else -> StrokeDataStatus.Ready
        }
    }

    internal fun begin(point: StrokePoint) {
        if (!canDraw) return
        activeStroke = listOf(point)
        rejectedStroke = emptyList()
        lastEvaluation = null
    }

    internal fun append(point: StrokePoint) {
        if (!canDraw || activeStroke.isEmpty()) return
        val previous = activeStroke.last()
        val dx = point.x - previous.x
        val dy = point.y - previous.y
        if (dx * dx + dy * dy >= MIN_INPUT_POINT_DISTANCE_SQUARED) {
            activeStroke = activeStroke + point
        }
    }

    internal fun finish(showGuide: Boolean = false) {
        val expected = remainingStrokeIndices.firstOrNull()
        if (!canDraw || activeStroke.isEmpty() || expected == null) return
        val submitted = activeStroke
        activeStroke = emptyList()
        val allowed = if (hintVisible) listOf(expected) else StrokeMatcher.possibleNextStrokeIndices(
            remainingStrokeIndices = remainingStrokeIndices,
            medians = medians,
        )
        val evaluation = StrokeMatcher.evaluate(
            userPoints = submitted,
            expectedStrokeIndex = expected,
            medians = medians,
            allowedStrokeIndices = allowed,
            remainingStrokeIndices = remainingStrokeIndices,
            tracing = hintVisible || showGuide,
        )
        lastEvaluation = evaluation

        if (evaluation.isCorrect) {
            val matched = evaluation.matchedStrokeIndex ?: expected
            val canonicalMedian = medians.getOrNull(matched)
            val canonicalShape = strokeShapes.getOrNull(matched)
            if (canonicalMedian != null && canonicalShape != null) {
                acceptedStrokes = acceptedStrokes + listOf(canonicalMedian)
                acceptedStrokeIndices = acceptedStrokeIndices + matched
                acceptedStrokeShapes = acceptedStrokeShapes + AcceptedStrokeVisual(
                    strokeIndex = matched,
                    shape = canonicalShape,
                    startOffsetX = centerOf(submitted).x - centerOf(canonicalMedian).x,
                    startOffsetY = centerOf(submitted).y - centerOf(canonicalMedian).y,
                )
                remainingStrokeIndices = remainingStrokeIndices.filterNot { it == matched }
                expectedStrokeIndex = remainingStrokeIndices.firstOrNull() ?: totalStrokes
                acceptedSerial += 1
            }
            rejectedStroke = emptyList()
            consecutiveMistakes = 0
            hintVisible = false
        } else {
            rejectedStroke = submitted
            rejectedSerial += 1
            mistakeCount += 1
            consecutiveMistakes += 1
            if (consecutiveMistakes >= AUTO_HINT_AFTER_ERRORS) revealHint()
        }
    }

    internal fun cancel() {
        activeStroke = emptyList()
    }

    fun revealHint() {
        if (!canDraw) return
        hintVisible = true
        hintSerial += 1
    }

    internal fun clearRejected(serial: Int) {
        if (serial == rejectedSerial) rejectedStroke = emptyList()
    }

    fun undo() {
        activeStroke = emptyList()
        rejectedStroke = emptyList()
        val removedIndex = acceptedStrokeIndices.lastOrNull() ?: return
        acceptedStrokeIndices = acceptedStrokeIndices.dropLast(1)
        acceptedStrokes = acceptedStrokes.dropLast(1)
        acceptedStrokeShapes = acceptedStrokeShapes.dropLast(1)
        remainingStrokeIndices = (remainingStrokeIndices + removedIndex).sorted()
        expectedStrokeIndex = remainingStrokeIndices.firstOrNull() ?: totalStrokes
        lastEvaluation = null
        consecutiveMistakes = 0
        hintVisible = false
    }

    /** Clear the whole character while keeping its already loaded vector data. */
    fun clear() {
        activeStroke = emptyList()
        rejectedStroke = emptyList()
        acceptedStrokes = emptyList()
        acceptedStrokeShapes = emptyList()
        acceptedStrokeIndices = emptyList()
        remainingStrokeIndices = (0 until totalStrokes).toList()
        expectedStrokeIndex = remainingStrokeIndices.firstOrNull() ?: totalStrokes
        mistakeCount = 0
        consecutiveMistakes = 0
        lastEvaluation = null
        hintVisible = false
    }

    private fun resetForNewTarget() {
        clear()
        totalStrokes = 0
        expectedStrokeIndex = 0
        remainingStrokeIndices = emptyList()
        medians = emptyList()
        strokeShapes = emptyList()
    }

    private companion object {
        const val AUTO_HINT_AFTER_ERRORS = 3
        const val MIN_INPUT_POINT_DISTANCE_SQUARED = 0.000004f
    }
}

@Composable
fun rememberWritingPadState(target: String): WritingPadState =
    remember(target) { WritingPadState() }

@Composable
fun CharacterWritingPad(
    target: String,
    state: WritingPadState,
    modifier: Modifier = Modifier,
    showGuide: Boolean = false,
    preparedData: HanziCharacterData? = null,
) {
    val context = LocalContext.current
    val repository = remember(context) { HanziStrokeDataRepository.get(context) }
    val snapProgress = remember { Animatable(1f) }
    val rejectedAlpha = remember { Animatable(0f) }

    LaunchedEffect(target, state, preparedData) {
        state.prepareLoading(target)
        try { state.installData(target, preparedData ?: repository.load(target)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { state.installData(target, data = null, failed = true) }
    }

    LaunchedEffect(state.acceptedSerial) {
        if (state.acceptedSerial <= 0) return@LaunchedEffect
        snapProgress.snapTo(0f)
        snapProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = 750,
                easing = ElasticOut,
            ),
        )
    }

    LaunchedEffect(state.rejectedSerial) {
        val serial = state.rejectedSerial
        if (serial <= 0) return@LaunchedEffect
        rejectedAlpha.snapTo(1f)
        rejectedAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(
                durationMillis = 150,
                easing = CubicOut,
            ),
        )
        state.clearRejected(serial)
    }

    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    val guideColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
    val canonicalStrokeColor = MaterialTheme.colorScheme.onSurface
    val activeStrokeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.52f)
    val hintShapeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.36f)
    val hintTraceColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)

    Canvas(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(18.dp))
            .background(surfaceColor)
            .captureWritingStrokes(state, showGuide),
    ) {
        drawWritingGrid(gridColor)

        if (showGuide) {
            state.guideShapes.forEach { shape ->
                drawNormalizedShape(shape, guideColor)
            }
        }

        if (state.hintVisible) {
            state.expectedShape?.let { shape ->
                drawNormalizedShape(shape, hintShapeColor)
            }
            state.expectedMedian?.let { median ->
                drawSmoothStrokePath(
                    points = median,
                    color = hintTraceColor,
                    width = size.minDimension * 0.020f,
                )
                median.firstOrNull()?.let { start ->
                    drawCircle(
                        color = hintTraceColor,
                        radius = size.minDimension * 0.026f,
                        center = start.toOffset(size.width, size.height),
                    )
                }
            }
        }

        state.acceptedStrokeShapes.forEachIndexed { index, accepted ->
            val progress = if (index == state.acceptedStrokeShapes.lastIndex) {
                snapProgress.value
            } else {
                1f
            }
            drawNormalizedShape(
                path = accepted.shape,
                color = canonicalStrokeColor,
                offsetX = accepted.startOffsetX * (1f - progress),
                offsetY = accepted.startOffsetY * (1f - progress),
            )
        }

        if (state.rejectedStroke.isNotEmpty() && rejectedAlpha.value > 0f) {
            drawSmoothStrokePath(
                points = state.rejectedStroke,
                color = activeStrokeColor.copy(
                    alpha = activeStrokeColor.alpha * rejectedAlpha.value,
                ),
                width = size.minDimension * 0.028f,
            )
        }

        if (state.activeStroke.isNotEmpty()) {
            drawSmoothStrokePath(
                points = state.activeStroke,
                color = activeStrokeColor,
                width = size.minDimension * 0.028f,
            )
        }
    }
}

/** Capture the stroke before the parent scrollable sees the movement. */
internal fun Modifier.captureWritingStrokes(
    state: WritingPadState,
    showGuide: Boolean = false,
): Modifier = pointerInput(state, showGuide) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
        if (!state.canDraw || size.width == 0 || size.height == 0) return@awaitEachGesture
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        down.consume()
        state.begin(down.position.normalized(width, height))
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val stroke = event.changes.firstOrNull { it.id == down.id } ?: break
                if (stroke.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                stroke.historical.forEach { state.append(it.position.normalized(width, height)) }
                state.append(stroke.position.normalized(width, height))
                stroke.consume()
                if (!stroke.pressed) {
                    state.finish(showGuide)
                    break
                }
            }
        } finally {
            state.cancel()
        }
    }
}

fun strokeFeedbackText(state: WritingPadState): String = when (state.dataStatus) {
    StrokeDataStatus.Idle,
    StrokeDataStatus.Loading,
    -> "Загружаю порядок черт…"
    StrokeDataStatus.Missing -> "Для этого знака нет данных о порядке черт."
    StrokeDataStatus.Error -> "Не удалось открыть локальную базу черт."
    StrokeDataStatus.Ready -> when {
        state.isComplete -> "Готово"
        state.hintVisible -> when (state.lastEvaluation?.issue) {
            StrokeIssue.TooShort -> "Доведи черту до конца линии"
            StrokeIssue.WrongOrder, StrokeIssue.WrongDirection, StrokeIssue.WrongPosition -> "Начни с точки"
            else -> "Веди от точки по подсвеченной линии"
        }
        state.lastEvaluation?.issue == StrokeIssue.Correct ->
            "Черта ${state.expectedStrokeIndex + 1} из ${state.totalStrokes}"
        state.lastEvaluation?.issue == StrokeIssue.TooShort -> "Слишком коротко"
        state.lastEvaluation?.issue == StrokeIssue.WrongOrder -> "Сейчас нужна другая черта"
        state.lastEvaluation?.issue == StrokeIssue.WrongDirection -> "Проведи в другую сторону"
        state.lastEvaluation?.issue == StrokeIssue.WrongPosition -> "Начни в другом месте"
        state.lastEvaluation?.issue == StrokeIssue.WrongShape -> "Форма не совпала"
        else -> "Черта ${state.expectedStrokeIndex + 1} из ${state.totalStrokes}"
    }
}

private fun centerOf(points: List<StrokePoint>): StrokePoint {
    if (points.isEmpty()) return StrokePoint(0.5f, 0.5f)
    val left = points.minOf { it.x }
    val right = points.maxOf { it.x }
    val top = points.minOf { it.y }
    val bottom = points.maxOf { it.y }
    return StrokePoint(
        x = (left + right) / 2f,
        y = (top + bottom) / 2f,
    )
}

private fun Offset.normalized(width: Float, height: Float): StrokePoint = StrokePoint(
    x = x / max(width, 1f),
    y = y / max(height, 1f),
)

private fun StrokePoint.toOffset(width: Float, height: Float): Offset = Offset(
    x = x * width,
    y = y * height,
)

/** Dashed 米字格 guide lines, as on practice paper. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawWritingGrid(color: androidx.compose.ui.graphics.Color) {
    val effect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(12f, 12f))
    drawLine(color, Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), pathEffect = effect)
    drawLine(color, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), pathEffect = effect)
    drawLine(color, Offset.Zero, Offset(size.width, size.height), pathEffect = effect)
    drawLine(color, Offset(size.width, 0f), Offset(0f, size.height), pathEffect = effect)
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNormalizedShape(
    path: AndroidPath,
    color: androidx.compose.ui.graphics.Color,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
) {
    drawIntoCanvas { canvas ->
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb()
            style = Paint.Style.FILL
        }
        val translated = if (offsetX == 0f && offsetY == 0f) {
            path
        } else {
            AndroidPath(path).apply {
                transform(
                    Matrix().apply {
                        setTranslate(offsetX, offsetY)
                    },
                )
            }
        }
        canvas.nativeCanvas.save()
        canvas.nativeCanvas.scale(size.width, size.height)
        canvas.nativeCanvas.drawPath(translated, paint)
        canvas.nativeCanvas.restore()
    }
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSmoothStrokePath(
    points: List<StrokePoint>,
    color: androidx.compose.ui.graphics.Color,
    width: Float,
) {
    when (points.size) {
        0 -> Unit
        1 -> drawCircle(
            color = color,
            radius = width / 2f,
            center = points.first().toOffset(size.width, size.height),
        )
        2 -> {
            val start = points.first().toOffset(size.width, size.height)
            val end = points.last().toOffset(size.width, size.height)
            drawLine(
                color = color,
                start = start,
                end = end,
                strokeWidth = width,
                cap = StrokeCap.Round,
            )
        }
        else -> {
            val offsets = points.map { it.toOffset(size.width, size.height) }
            val path = ComposePath().apply {
                moveTo(offsets.first().x, offsets.first().y)
                for (index in 1 until offsets.lastIndex) {
                    val control = offsets[index]
                    val next = offsets[index + 1]
                    val midpoint = Offset(
                        x = (control.x + next.x) / 2f,
                        y = (control.y + next.y) / 2f,
                    )
                    quadraticTo(control.x, control.y, midpoint.x, midpoint.y)
                }
                lineTo(offsets.last().x, offsets.last().y)
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = width,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

/** Anime.js easeOutElastic(1, .6): the accepted stroke springs into its model shape. */
private val ElasticOut = Easing { fraction ->
    when (fraction) {
        0f, 1f -> fraction
        else -> 2f.pow(-10f * fraction) *
            sin((fraction - 0.15f) * (2f * PI.toFloat() / 0.6f)) + 1f
    }
}

private val CubicOut = Easing { fraction ->
    1f - (1f - fraction).pow(3)
}
