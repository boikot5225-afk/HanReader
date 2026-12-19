package com.hanreader.app.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.hanreader.app.Appearance
import com.hanreader.app.AppearanceStore
import com.hanreader.app.LexiconIcons
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.ReadingProfile
import com.hanreader.app.WordFont
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Full-screen reading: system bars hidden while reading, screen kept on, reader brightness. */
@Composable
internal fun ImmersiveEffects(hideBars: Boolean, keepOn: Boolean, brightness: Float) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    DisposableEffect(window, hideBars) {
        val w = window
        if (w != null) {
            val c = WindowCompat.getInsetsController(w, view)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hideBars) c.hide(WindowInsetsCompat.Type.systemBars()) else c.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { w?.let { WindowCompat.getInsetsController(it, view).show(WindowInsetsCompat.Type.systemBars()) } }
    }
    DisposableEffect(view, keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(window, brightness) {
        window?.let { w ->
            val lp = w.attributes
            lp.screenBrightness = if (brightness < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness.coerceIn(0.02f, 1f)
            w.attributes = lp
        }
        onDispose {
            window?.let { w ->
                val lp = w.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                w.attributes = lp
            }
        }
    }
}

/** The time, updated each minute: reading full screen hides the phone's own clock. */
@Composable
internal fun ReaderClock(modifier: Modifier = Modifier) {
    val spec = LocalThemeSpec.current
    val context = LocalContext.current
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000 - value % 60_000)
        }
    }
    // The phone's own format: 21:05, or 9:05 PM.
    val text = remember(now) { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(now)) }
    Text(text, modifier, color = spec.muted, fontFamily = spec.display, fontSize = 12.sp, maxLines = 1)
}

/** «← Вернуться» after a jump by contents, search, bookmark or slider. */
@Composable
internal fun ReturnPill(onReturn: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = scheme.inverseSurface, contentColor = scheme.inverseOnSurface, shadowElevation = 4.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReturn) { Text("← Вернуться", color = scheme.inverseOnSurface) }
            IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, contentDescription = "Не возвращаться", tint = scheme.inverseOnSurface, modifier = Modifier.size(18.dp)) }
        }
    }
}

/** «Трудная глава: знакомо 74%» with a way to prepare its words first. */
@Composable
internal fun HardChapterPill(percent: Int, onPrepare: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = scheme.inverseSurface, contentColor = scheme.inverseOnSurface, shadowElevation = 4.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
            Text("Трудная глава: знакомо $percent%", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = onPrepare) { Text("Подготовиться", color = scheme.inverseOnSurface, fontWeight = FontWeight.SemiBold) }
            IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, contentDescription = "Скрыть", tint = scheme.inverseOnSurface, modifier = Modifier.size(18.dp)) }
        }
    }
}

/** Keep the profile next to the chapter position, out of the book text and the crowded top bar. */
@Composable
private fun ReadingProfileMenu(current: ReadingProfile?, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.semantics {
                contentDescription = "Режим чтения"
                stateDescription = current?.title ?: "Мои настройки"
            }
        ) {
            Text(current?.title ?: "Режим чтения", Modifier.weight(1f, fill = false))
            Icon(LexiconIcons.ChevronDown, null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("Режим чтения", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            (ReadingProfile.entries + listOf<ReadingProfile?>(null)).forEach { option ->
                if (option == null) HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(option?.title ?: "Мои настройки") },
                    modifier = Modifier.semantics { selected = current == option },
                    onClick = {
                        open = false
                        AppearanceStore.selectProfile(option)
                    },
                    trailingIcon = {
                        if (current == option) Icon(LexiconIcons.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                )
            }
        }
    }
}

/** The bottom half of the menu: position in the chapter, time left, chapters, brightness. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderBottomPanel(
    progress: ReadingProgress,
    chapterIndex: Int,
    chapterCount: Int,
    coverage: KnownCoverage?,
    appearance: Appearance,
    onJump: (Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onToc: () -> Unit,
    onPrepare: () -> Unit,
    onListening: (() -> Unit)? = null
) {
    val scheme = MaterialTheme.colorScheme
    var dragging by remember { mutableStateOf<Float?>(null) }
    Column(
        Modifier.fillMaxWidth().background(scheme.surface)
            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        HorizontalDivider(color = scheme.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val shown = (dragging?.toInt() ?: progress.position) + 1
            Column(Modifier.weight(1f)) {
                Text(
                    "Раздел ${chapterIndex + 1} из $chapterCount · " + (if (progress.pages) "стр. $shown из ${progress.count}" else "абзац $shown из ${progress.count}"),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (progress.minutesLeft > 0) {
                    Text("≈ ${progress.minutesLeft} мин", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            ReadingProfileMenu(appearance.profile, Modifier.weight(1f))
        }
        if (progress.count > 1) {
            Slider(
                value = dragging ?: progress.position.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { onJump(it.toInt()) }; dragging = null },
                valueRange = 0f..(progress.count - 1).toFloat()
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPrevChapter, enabled = chapterIndex > 0) { Text("← Раздел") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onToc) { Text("Оглавление") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onNextChapter, enabled = chapterIndex < chapterCount - 1) { Text("Раздел →") }
        }
        if (coverage != null && coverage.total > 0) {
            Text("Знакомо ${coverage.percent}% · незнакомых слов: ${coverage.unknownDistinct}",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onListening != null) TextButton(onClick = onListening) {
                Icon(LexiconIcons.Headphones, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Аудирование")
            }
            if (coverage != null && coverage.unknownDistinct > 0) TextButton(onClick = onPrepare) { Text("Подготовиться") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(LexiconIcons.Sun, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            val system = appearance.brightness < 0f
            Slider(
                value = if (system) 0.5f else appearance.brightness,
                onValueChange = { v -> AppearanceStore.update { it.copy(brightness = v.coerceIn(0.02f, 1f)) } },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Яркость" }
            )
            FilterChip(
                selected = system,
                onClick = { AppearanceStore.update { it.copy(brightness = if (system) 0.5f else -1f) } },
                label = { Text("Как в системе") }
            )
        }
    }
}

@Composable
internal fun ReaderTopBar(
    title: String,
    subtitle: String,
    pinyinMode: PinyinMode,
    onBack: () -> Unit,
    onToc: () -> Unit,
    onPinyin: (PinyinMode) -> Unit,
    appearanceOpen: Boolean,
    onAppearance: () -> Unit,
    bookmarked: Boolean = false,
    onBookmark: () -> Unit = {},
    reading: Boolean = false,
    onReadAloud: () -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) { Icon(LexiconIcons.Back, contentDescription = "Назад в библиотеку") }
        Column(Modifier.weight(1f).clickable(onClick = onToc).padding(vertical = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onReadAloud) {
            Icon(
                LexiconIcons.Headphones,
                contentDescription = if (reading) "Остановить чтение вслух" else "Читать вслух",
                tint = if (reading) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(onClick = onBookmark) {
            Icon(
                if (bookmarked) LexiconIcons.BookmarkFilled else LexiconIcons.BookmarkLine,
                contentDescription = if (bookmarked) "Убрать закладку" else "Добавить закладку",
                tint = if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(onClick = onToc) { Icon(LexiconIcons.ListBullets, contentDescription = "Оглавление, закладки, поиск") }
        if (com.hanreader.app.lang.Languages.current.readingTitle != null) PinyinMenu(pinyinMode, onPinyin)
        TextButton(onClick = onAppearance) {
            Text("Aa", fontFamily = WordFont, color = if (appearanceOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun PinyinMenu(mode: PinyinMode, onPick: (PinyinMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(
                // Japanese: furigana, «ふり».
                (if (com.hanreader.app.lang.Languages.current == com.hanreader.app.lang.Languages.JAPANESE) "ふり" else "pīn") + when (mode) {
                    PinyinMode.ALL, PinyinMode.OFF -> ""
                    PinyinMode.UNKNOWN -> "·?"
                    PinyinMode.RECOMMENDED -> "·★"
                },
                color = if (mode == PinyinMode.OFF) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                fontWeight = if (mode == PinyinMode.OFF) FontWeight.Normal else FontWeight.Bold
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                (com.hanreader.app.lang.Languages.current.readingTitle ?: "пиньинь").replaceFirstChar { it.uppercase() },
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PinyinMode.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.title) },
                    onClick = { open = false; onPick(option) },
                    trailingIcon = {
                        if (option == mode) Icon(LexiconIcons.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                )
            }
        }
    }
}

@Composable
internal fun ChapterFooter(
    chapter: ChapterContent,
    matcher: KnownMatcher,
    names: Set<String>,
    engine: com.hanreader.app.lang.LanguageModule?,
    count: Int,
    engineMs: Long?,
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    val coverage = remember(chapter, matcher, names) { KnownCoverage.of(chapter, matcher, names, engine) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onPrev, enabled = chapter.index > 0) { Text("← Назад") }
            OutlinedButton(onClick = onNext, enabled = chapter.index < count - 1) { Text("Дальше →") }
        }
        Spacer(Modifier.height(12.dp))
        if (coverage.total > 0) {
            Text(
                "Знакомо ${coverage.percent}% слов раздела · незнакомых разных слов: ${coverage.unknownDistinct}",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(4.dp))
        }
        Text(
            "Раздел ${chapter.index + 1} из $count · ${chapter.chars} знаков · разбор ${chapter.parseMs} мс" +
                (engineMs?.let { " · словарь $it мс" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Playback controls in the reader's reserved header. */
@Composable
internal fun ReadAloudBar(r: ReadAloud, onSeek: () -> Unit, modifier: Modifier = Modifier,
                         onListening: (() -> Unit)? = null) {
    var voiceMenu by remember { mutableStateOf(false) }
    var practiceMenu by remember { mutableStateOf(false) }
    if (voiceMenu) ReaderVoiceSettings(r) { voiceMenu = false }
    if (practiceMenu) ReadAloudPracticeDialog(r, onDismiss = { practiceMenu = false },
        onVoice = { practiceMenu = false; voiceMenu = true }, onListening = onListening)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { r.previous(); onSeek() }) { Icon(LexiconIcons.SkipBack, contentDescription = "Предыдущее предложение") }
            IconButton(onClick = { if (r.playing) r.pause() else r.resume() }) {
                Icon(if (r.playing) LexiconIcons.Pause else LexiconIcons.Play,
                    contentDescription = when {
                        r.playing -> "Пауза"
                        r.sentenceFinished -> "Воспроизвести следующее предложение"
                        else -> "Продолжить"
                    }, tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = { r.next(); onSeek() }) { Icon(LexiconIcons.SkipForward, contentDescription = "Следующее предложение") }
            IconButton(onClick = r::toggleRepeat) {
                Icon(LexiconIcons.Repeat,
                    contentDescription = if (r.repeat) "Повтор предложения включён" else "Повторять предложение",
                    tint = if (r.repeat) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { practiceMenu = true }) {
                Icon(LexiconIcons.Settings, contentDescription = "Настройки озвучки", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                val left = sleepMinutesLeft(r)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (r.practicePause) "Пауза" else "${r.voiceStatus} · ${speechRateLabel(r.rate)}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(
                        "${(r.position + 1).coerceAtMost(r.total)}/${r.total}" + when {
                            left != null -> " · сон $left′"
                            r.sleepMinutes == ReadAloud.SLEEP_CHAPTER -> " · сон ⏹"
                            else -> ""
                        },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = r::stop) { Icon(LexiconIcons.Close, contentDescription = "Остановить чтение") }
        }
    }
}


@Composable
internal fun ReaderVoiceSettings(r: ReadAloud, onClose: () -> Unit) {
    var resumeAfterPreview by remember(r) { mutableStateOf(false) }
    VoiceDialog(
        onDismiss = {
            onClose()
            if (resumeAfterPreview && r.active && !r.playing) r.resume()
            resumeAfterPreview = false
        },
        onChanged = r::voiceChanged,
        onPreview = {
            if (r.playing) {
                r.pause()
                resumeAfterPreview = true
            }
        }
    )
}
