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
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.platform.LocalView
import android.os.Build
import android.view.HapticFeedbackConstants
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
    private val active = mutableStateListOf<StrokePoint>()
    internal val activeStroke: List<StrokePoint>
        get() = active
    /** Where the pen will be about a frame from now, drawn ahead so the ink keeps up with it. */
    internal var predictedPoint by mutableStateOf<StrokePoint?>(null)
        private set
    private var lastTime = 0L
    private var velocityX = 0f
    private var velocityY = 0f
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
    // Both the progress display and the transition to the next character observe this list.
    private var remainingStrokeIndices by mutableStateOf<List<Int>>(emptyList())

    val completedStrokeCount: Int
        get() = totalStrokes - remainingStrokeIndices.size
    /** The pen is down; a plain flag so buttons do not recompose on every point of the stroke. */
    internal var drawing by mutableStateOf(false)
        private set
    val strokeCount: Int
        get() = completedStrokeCount + if (drawing) 1 else 0
    val canUndo: Boolean
        get() = completedStrokeCount > 0 || drawing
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

    internal fun begin(point: StrokePoint, time: Long = 0L) {
        if (!canDraw) return
        active.clear()
        active.add(point)
        drawing = true
        predictedPoint = null
        lastTime = time
        velocityX = 0f
        velocityY = 0f
        rejectedStroke = emptyList()
        lastEvaluation = null
    }

    internal fun append(point: StrokePoint, time: Long = 0L) {
        if (!canDraw || active.isEmpty()) return
        val previous = active.last()
        val dx = point.x - previous.x
        val dy = point.y - previous.y
        if (dx * dx + dy * dy < MIN_INPUT_POINT_DISTANCE_SQUARED) return
        val elapsed = time - lastTime
        if (elapsed in 1..100) {
            velocityX = velocityX * 0.4f + dx / elapsed * 0.6f
            velocityY = velocityY * 0.4f + dy / elapsed * 0.6f
        } else {
            velocityX = 0f
            velocityY = 0f
        }
        lastTime = time
        active.add(point)
        val aheadX = velocityX * PREDICTION_MS
        val aheadY = velocityY * PREDICTION_MS
        val ahead = kotlin.math.hypot(aheadX, aheadY)
        val scale = if (ahead > MAX_PREDICTION) MAX_PREDICTION / ahead else 1f
        predictedPoint = if (ahead < 0.001f) null else StrokePoint(point.x + aheadX * scale, point.y + aheadY * scale)
    }

    internal fun finish(showGuide: Boolean = false) {
        val expected = remainingStrokeIndices.firstOrNull()
        if (!canDraw || active.isEmpty() || expected == null) return
        val submitted = active.toList()
        cancel()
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
            // A hint shows where to go but must not make the check stricter than writing from memory.
            tracing = showGuide,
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
        active.clear()
        drawing = false
        predictedPoint = null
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
        cancel()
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
        cancel()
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
        const val PREDICTION_MS = 18f
        const val MAX_PREDICTION = 0.035f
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
    val script = LocalWritingScript.current
    val repository = remember(context, script) { HanziStrokeDataRepository.get(context, script) }
    val snapProgress = remember { Animatable(1f) }
    val rejectedAlpha = remember { Animatable(0f) }

    LaunchedEffect(target, state, preparedData) {
        state.prepareLoading(target)
        try { state.installData(target, preparedData ?: repository.load(target)) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { state.installData(target, data = null, failed = true) }
    }

    val view = LocalView.current
    LaunchedEffect(state.acceptedSerial) {
        if (state.acceptedSerial <= 0) return@LaunchedEffect
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
        )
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
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS,
        )
        // Long enough to see what was drawn next to where it should go.
        rejectedAlpha.snapTo(1f)
        rejectedAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(
                durationMillis = 300,
                delayMillis = 450,
                easing = CubicOut,
            ),
        )
        state.clearRejected(serial)
    }

    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    val guideColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
    val canonicalStrokeColor = MaterialTheme.colorScheme.onSurface
    val inkColor = MaterialTheme.colorScheme.onSurface
    val rejectedColor = MaterialTheme.colorScheme.error
    val nextShapeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
    val hintShapeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.36f)
    val markerColor = MaterialTheme.colorScheme.primary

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

        // The next stroke: lit up while tracing, and after a hint while writing from memory.
        if (state.canDraw && (showGuide || state.hintVisible)) {
            state.expectedShape?.let { shape ->
                drawNormalizedShape(shape, if (state.hintVisible) hintShapeColor else nextShapeColor)
            }
            state.expectedMedian?.let { median ->
                if (state.hintVisible) drawSmoothStrokePath(median, markerColor.copy(alpha = 0.88f), size.minDimension * 0.020f)
                drawStartArrow(median, markerColor)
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
                color = rejectedColor.copy(alpha = 0.85f * rejectedAlpha.value),
                width = size.minDimension * INK_WIDTH,
            )
        }

        if (state.activeStroke.isNotEmpty()) {
            drawInk(state.activeStroke, state.predictedPoint, inkColor, size.minDimension * INK_WIDTH)
        }
    }
}

/** Ink of a brush pen: full where the pen slows down, thinner where it runs fast. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawInk(
    points: List<StrokePoint>,
    predicted: StrokePoint?,
    color: androidx.compose.ui.graphics.Color,
    width: Float,
) {
    if (points.size == 1 && predicted == null) {
        drawCircle(color, width / 2f, points.first().toOffset(size.width, size.height))
        return
    }
    var factor = 1f
    var previous = points.first()
    val all = if (predicted != null) points + predicted else points
    for (index in 1 until all.size) {
        val point = all[index]
        val step = kotlin.math.hypot(point.x - previous.x, point.y - previous.y)
        factor = factor * 0.7f + (1.15f - step * 14f).coerceIn(0.65f, 1.15f) * 0.3f
        drawLine(
            color = color,
            start = previous.toOffset(size.width, size.height),
            end = point.toOffset(size.width, size.height),
            strokeWidth = width * factor,
            cap = StrokeCap.Round,
        )
        previous = point
    }
}

/** A dot where the stroke begins and an arrow along its first stretch. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStartArrow(
    median: List<StrokePoint>,
    color: androidx.compose.ui.graphics.Color,
) {
    val start = median.firstOrNull()?.toOffset(size.width, size.height) ?: return
    val unit = size.minDimension
    drawCircle(color, unit * 0.026f, start)
    val length = StrokeGeometry.length(median)
    if (length < 0.02f) return
    val ahead = StrokeGeometry.partial(median, (0.09f / length).coerceAtMost(0.5f)).last().toOffset(size.width, size.height)
    val dx = ahead.x - start.x
    val dy = ahead.y - start.y
    val norm = kotlin.math.hypot(dx, dy).takeIf { it > 1f } ?: return
    val ux = dx / norm
    val uy = dy / norm
    val tip = Offset(start.x + ux * unit * 0.10f, start.y + uy * unit * 0.10f)
    val from = Offset(start.x + ux * unit * 0.035f, start.y + uy * unit * 0.035f)
    val wing = unit * 0.03f
    val arrow = unit * 0.008f
    drawLine(color, from, tip, arrow, StrokeCap.Round)
    drawLine(color, tip, Offset(tip.x - ux * wing - uy * wing * 0.8f, tip.y - uy * wing + ux * wing * 0.8f), arrow, StrokeCap.Round)
    drawLine(color, tip, Offset(tip.x - ux * wing + uy * wing * 0.8f, tip.y - uy * wing - ux * wing * 0.8f), arrow, StrokeCap.Round)
}

private const val INK_WIDTH = 0.038f

/** Capture the stroke before the parent scrollable sees the movement. */
internal fun Modifier.captureWritingStrokes(
    state: WritingPadState,
    showGuide: Boolean = false,
): Modifier = capturePenStrokes(state, showGuide, { state.canDraw }, state::begin, state::append,
    { state.finish(showGuide) }, state::cancel)

internal fun Modifier.capturePenStrokes(
    owner: Any,
    mode: Any?,
    canDraw: () -> Boolean,
    begin: (StrokePoint, Long) -> Unit,
    append: (StrokePoint, Long) -> Unit,
    finish: () -> Unit,
    cancel: () -> Unit,
): Modifier = pointerInput(owner, mode) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
        if (!canDraw() || size.width == 0 || size.height == 0) return@awaitEachGesture
        val width = size.width.toFloat()
        val height = size.height.toFloat()
        down.consume()
        begin(down.position.normalized(width, height), down.uptimeMillis)
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val stroke = event.changes.firstOrNull { it.id == down.id } ?: break
                if (stroke.isConsumed) break
                // A palm or another finger resting on the screen does not break the stroke.
                event.changes.forEach { if (it.id != down.id) it.consume() }
                stroke.historical.forEach { append(it.position.normalized(width, height), it.uptimeMillis) }
                append(stroke.position.normalized(width, height), stroke.uptimeMillis)
                stroke.consume()
                if (!stroke.pressed) {
                    finish()
                    break
                }
            }
        } finally {
            cancel()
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

/** Drawing happens on the main thread only, so one paint serves every shape. */
private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNormalizedShape(
    path: AndroidPath,
    color: androidx.compose.ui.graphics.Color,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
) {
    drawIntoCanvas { canvas ->
        val paint = shapePaint.apply { this.color = color.toArgb() }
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
