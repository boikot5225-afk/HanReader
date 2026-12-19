package com.hanreader.app.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.Appearance
import com.hanreader.app.AppearanceStore
import androidx.compose.foundation.horizontalScroll
import com.hanreader.app.GlossMode
import com.hanreader.app.ScriptMode
import com.hanreader.app.ToneColors
import com.hanreader.app.HanFont
import com.hanreader.app.LexiconIcons
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.ReaderTheme
import com.hanreader.app.ReadingMode
import com.hanreader.app.ReadingProfile
import com.hanreader.app.TextAlignMode
import com.hanreader.app.WordFont
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.lang.Languages
import com.hanreader.app.zh.TokenKind
import java.util.Locale
import kotlin.math.roundToInt

/** Sample paragraph written for the preview; pinyin over the words a learner may not know. */
private val SAMPLE = ReaderBlock.Text(
    Languages.CHINESE.appearanceSample,
    heading = false,
    tokens = listOf(
        t("那天", 0), t("晚上", 2), t("一直", 4), t("在", 6), t("下雨", 7), p("。", 9),
        t("街灯", 10, "jiēdēng"), t("很", 12), t("暗", 13, "àn"), p("，", 14), t("他", 15), t("站", 16),
        t("在", 17), t("门口", 18), p("，", 20), t("等", 21), t("一个", 22), t("不会", 24), t("来", 26),
        t("的", 27), t("人", 28), p("。", 29)
    )
)

/** Japanese: words as the reader splits them, furigana over the kanji only. */
private val JAPANESE_SAMPLE = ReaderBlock.Text(
    Languages.JAPANESE.appearanceSample,
    heading = false,
    tokens = listOf(
        j("その", 0), j("夜", 2, "よる"), j("は", 3), j("雨", 4, "あめ"), j("が", 5), j("ずっと", 6), j("降っていた", 9, "ふ"), p("。", 14),
        j("街灯", 15, "がいとう"), j("は", 17), j("暗く", 18, "くら"), p("、", 20), j("彼", 21, "かれ"), j("は", 22), j("来る", 23, "く"),
        j("はず", 25), j("の", 27), j("ない", 28), j("人", 30, "ひと"), j("を", 31), j("戸口", 32, "とぐち"), j("で", 34),
        j("待っていた", 35, "ま"), p("。", 40)
    )
)

private fun j(w: String, at: Int, kanji: String = "") = RToken(w, w, TokenKind.HAN, at, at + w.length, true,
    ruby = if (kanji.isEmpty()) emptyList() else listOf(Ruby(0, w.indexOfLast(com.hanreader.app.ja.JaScript::isKanji) + 1, kanji)))

/** A language's own preview, without needing its dictionary. */
private fun spacedSample(language: LanguageInfo): ReaderBlock.Text {
    val text = language.appearanceSample
    val tokens = Regex("[\\p{L}\\p{M}]+(?:['’‐-][\\p{L}\\p{M}]+)*|\\s+|[^\\p{L}\\p{M}\\s]").findAll(text).map { m ->
        val kind = when { m.value[0].isLetter() -> TokenKind.HAN; m.value[0].isWhitespace() -> TokenKind.SPACE; else -> TokenKind.PUNCT }
        RToken(m.value, "", kind, m.range.first, m.range.last + 1, kind == TokenKind.HAN)
    }.toList()
    return ReaderBlock.Text(text, heading = false, tokens = tokens)
}

/** Chinese settings (pinyin, tones, characters) are shown only when reading Chinese. */
private val chinese: Boolean get() = Languages.current == Languages.CHINESE

private fun t(w: String, at: Int, pinyin: String = "") = RToken(w, pinyin, TokenKind.HAN, at, at + w.length, true)
private fun p(w: String, at: Int) = RToken(w, "", TokenKind.PUNCT, at, at + w.length, false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadingProfilePicker(a: Appearance) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Section("Режим чтения")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReadingProfile.entries.forEach { profile ->
                FilterChip(
                    selected = a.profile == profile,
                    onClick = { AppearanceStore.selectProfile(profile) },
                    label = { Text(profile.title) }
                )
            }
        }
        val explanation = when (a.profile) {
            null -> "Сейчас действуют твои настройки. В каждом режиме можно настроить подсказки отдельно."
            ReadingProfile.FREE -> "Нажми на слово, чтобы узнать перевод. Можно просто читать дальше."
            ReadingProfile.ADAPTIVE -> when {
                a.gloss == GlossMode.OFF -> "Включи перевод над словами ниже, чтобы настроить подсказки по истории чтения."
                !a.glossFade -> "Подсказки не скрываются по истории чтения."
                !historyEnabled() -> "История встреч отключена. Подсказки учитывают карточки и твои отметки."
                else -> "Иногда перевод скрывается, чтобы ты мог его вспомнить. Нажми на слово, и подсказка вернётся при следующей встрече с этим значением."
            }
            ReadingProfile.INTENSIVE -> "Читай с подробными подсказками. Для разбора нажми на слово."
        }
        Text(explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (a.profile != null) {
            TextButton(onClick = { AppearanceStore.selectProfile(null) }) { Text("Мои настройки") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppearanceSheet(onDismiss: () -> Unit, levelText: String? = null, showChapterTools: Boolean = true,
    onVoice: (() -> Unit)? = null, onRevealHints: (() -> Unit)? = null) {
    val a by AppearanceStore.appearance.collectAsState()
    val language = Languages.current
    val sample = remember(language) { when (language) {
        Languages.CHINESE -> SAMPLE
        Languages.JAPANESE -> JAPANESE_SAMPLE
        else -> spacedSample(language)
    } }
    val spec = LocalThemeSpec.current
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 760.dp).verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Оформление", style = MaterialTheme.typography.titleLarge)

            if (onVoice != null) TextButton(onClick = onVoice) { Text("Озвучка книг · Android / Kokoro") }

            // Live preview
            val measurer = rememberTextMeasurer(cacheSize = 0)
            val han = WordFont
            val metrics = rememberRubyMetrics(measurer, a, spec, han)
            // Illustrate the two independent rows without opening a dictionary or recording an encounter.
            val sampleGlosses = remember(language, a.gloss) {
                val words = when (language) {
                    Languages.CHINESE -> mapOf("街灯" to "фонарь", "等" to "ждать")
                    Languages.JAPANESE -> mapOf("街灯" to "фонарь", "夜" to "ночь")
                    Languages.ENGLISH -> mapOf("waiting" to "ожидая", "night" to "ночь")
                    Languages.SPANISH -> mapOf("farola" to "фонарь", "noche" to "ночь")
                    else -> emptyMap()
                }
                when (a.gloss) {
                    GlossMode.OFF -> null
                    GlossMode.UNKNOWN -> words
                    GlossMode.RECOMMENDED -> words.entries.take(1).associate { it.toPair() }
                }
            }
            Box(
                Modifier.fillMaxWidth().background(spec.background).border(1.dp, spec.border, RoundedCornerShape(spec.corner))
                    .padding(horizontal = a.margin.coerceAtMost(28).dp, vertical = 14.dp)
            ) {
                RubyParagraph(
                    sample, metrics, showPinyin = language.readingTitle != null && a.pinyinMode != PinyinMode.OFF,
                    hidePinyinFor = language.appearanceKnownWords.takeIf { a.pinyinMode != PinyinMode.ALL },
                    saved = language.appearanceKnownWords, glossFor = sampleGlosses,
                    selection = null, colors = rubyColors(a, spec), onTap = {}
                )
            }

            if (showChapterTools) {
                ReadingProfilePicker(a)
                language.readingTitle?.let { reading ->
                    Text(reading.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PinyinMode.entries.forEach { mode ->
                            FilterChip(selected = a.pinyinMode == mode,
                                onClick = { AppearanceStore.update { it.copy(pinyinMode = mode) } },
                                label = { Text(if (mode == PinyinMode.OFF) "Выкл" else mode.title) })
                        }
                    }
                    if (a.profile == ReadingProfile.ADAPTIVE && a.pinyinMode == PinyinMode.UNKNOWN) {
                        SwitchRow("Возвращать чтение знакомого слова после ошибки", a.restoreFailedReading) { on ->
                            AppearanceStore.update { it.copy(restoreFailedReading = on) }
                        }
                        Text("После ошибки или подсказки в задании на произношение снова появится только это чтение. Перевод не изменится.",
                            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
                if (onRevealHints != null && (a.gloss != GlossMode.OFF ||
                    language.readingTitle != null && a.pinyinMode != PinyinMode.OFF)) {
                    TextButton(onClick = onRevealHints) { Text("Показать включённые подсказки на 15 секунд") }
                }
                SwitchRow("Краткий словарь по нажатию", a.compactDictionary) { on ->
                    AppearanceStore.update { it.copy(compactDictionary = on) }
                }
            }
            Section("Перемещение по тексту")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReadingMode.entries.forEach { m ->
                    FilterChip(selected = a.mode == m, onClick = { AppearanceStore.update { it.copy(mode = m) } }, label = { Text(m.title) })
                }
            }
            if (a.mode == ReadingMode.PAGES) {
                Text(
                    "Листание: свайп или касание по краю страницы; касание в центре — меню.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
                )
                SwitchRow("Листать кнопками громкости", a.volumeKeys) { on -> AppearanceStore.update { it.copy(volumeKeys = on) } }
            }
            SwitchRow("Не гасить экран при чтении", a.keepScreenOn) { on -> AppearanceStore.update { it.copy(keepScreenOn = on) } }

            Section("Подсказки в тексте")
            SwitchRow("Подчёркивать незнакомые слова", a.markUnknown) { on -> AppearanceStore.update { it.copy(markUnknown = on) } }
            if (showChapterTools && a.markUnknown) {
                SwitchRow("Менять цвет по истории встреч", a.colorUnknownByHistory) { on ->
                    AppearanceStore.update { it.copy(colorUnknownByHistory = on) }
                }
            }
            if (showChapterTools && a.markUnknown && a.colorUnknownByHistory) {
                val colors = rubyColors(a, spec)
                LineSample(colors.newHistoryLine, "красная — мало встреч или часто смотришь перевод")
                LineSample(colors.repeatedLine, "оранжевая — уже встречалось")
                LineSample(colors.familiarLine, "зелёная — три встречи без подсказки и словаря хотя бы за два дня")
            } else {
                LineSample(spec.unknownLine, "красная линия — слово ещё не знакомо")
            }
            SwitchRow("Подчёркивать рекомендуемые", a.markRecommended) { on -> AppearanceStore.update { it.copy(markRecommended = on) } }
            LineSample(spec.recommendedLine, "синяя линия — стоит выучить сейчас: часто в книге и чуть выше твоего уровня")
            if (a.markRecommended) {
                LabeledSlider("Рекомендуемых на раздел", "${a.recommendedPerChapter}",
                    a.recommendedPerChapter.toFloat(), Appearance.RECOMMENDED.first.toFloat()..Appearance.RECOMMENDED.last.toFloat()) { v ->
                    AppearanceStore.update { it.copy(recommendedPerChapter = v.roundToInt()) }
                }
                levelText?.let {
                    Text("Уровень: $it", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }

            if (showChapterTools) {
                SwitchRow("Подсвечивать новые значения знакомых слов", a.markContextSenses) { on ->
                    AppearanceStore.update { it.copy(markContextSenses = on) }
                }
                if (a.markContextSenses) {
                    Text("Синий пунктир — у знакомого слова здесь другое значение.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            Text("Перевод над словами", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlossMode.entries.forEach { m ->
                    FilterChip(selected = a.gloss == m, onClick = { AppearanceStore.update { it.copy(gloss = m) } }, label = { Text(m.title) })
                }
            }
            if (a.gloss != GlossMode.OFF) {
                if (showChapterTools) {
                    val fadeLabel = if (a.profile == ReadingProfile.ADAPTIVE)
                        "Учитывать историю встреч и обращений к словарю"
                    else "Убирать перевод после ${Appearance.GLOSS_REPEATS} встреч (от места, где начал читать)"
                    SwitchRow(fadeLabel, a.glossFade) { on -> AppearanceStore.update { it.copy(glossFade = on) } }
                }
                Text(
                    "Короткая подсказка может не подходить по смыслу. Нажми на слово, чтобы свериться со словарём.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
                )
            }

            if (showChapterTools) {
                SwitchRow("Итог главы и повторение в контексте", a.chapterSummary) { on ->
                    AppearanceStore.update { it.copy(chapterSummary = on) }
                }
            }
            if (language == Languages.SPANISH) {
                Text("Вариант испанского", style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.hanreader.app.es.EsVariant.entries.forEach { v ->
                        FilterChip(selected = a.esVariant == v, onClick = { AppearanceStore.update { it.copy(esVariant = v) } }, label = { Text(v.title) })
                    }
                }
                Text(
                    "Значения этих стран идут первыми: carro — «автомобиль» в Латинской Америке, ordenador — «компьютер» в Испании.",
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
                )
            }
            if (chinese) Text("Цвет тонов", style = MaterialTheme.typography.bodyLarge)
            if (chinese) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                ToneColors.entries.forEach { m ->
                    FilterChip(selected = a.tones == m, onClick = { AppearanceStore.update { it.copy(tones = m) } }, label = { Text(m.title) })
                }
            }
            if (chinese && a.tones != ToneColors.OFF) {
                val pal = if (spec.dark) Tones.DARK else Tones.LIGHT
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("1 mā", "2 má", "3 mǎ", "4 mà", "· ma").forEachIndexed { i, t ->
                        Text(t, color = pal[i], style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    }
                }
            }

            if (chinese) Text("Иероглифы", style = MaterialTheme.typography.bodyLarge)
            if (chinese) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                ScriptMode.entries.forEach { m ->
                    FilterChip(selected = a.script == m, onClick = { AppearanceStore.update { it.copy(script = m) } }, label = { Text(m.title) })
                }
            }
            if (chinese) Text(
                "Книгу в традиционных иероглифах словарь понимает всегда; здесь — как их показывать.",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant
            )

            Section("Тема")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(ReaderTheme.entries) { theme -> ThemeCard(theme, selected = a.theme == theme) { AppearanceStore.update { it.copy(theme = theme) } } }
            }

            Section(if (chinese) "Шрифт иероглифов" else "Шрифт")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val current = a.hanFontFor(spec)
                // Chinese faces for Chinese, book faces for Latin letters (Spanish); each language keeps its choice.
                HanFont.offered(chinese).forEach { f ->
                    FontRow(f, selected = current == f) { AppearanceStore.update { if (chinese) it.copy(hanFont = f) else it.copy(latinFont = f) } }
                }
                if ((if (chinese) a.hanFont else a.latinFont) != null) {
                    TextButton(onClick = { AppearanceStore.update { if (chinese) it.copy(hanFont = null) else it.copy(latinFont = null) } }) { Text("Шрифт по теме") }
                }
            }

            Section("Текст")
            Stepper("Размер", "${a.fontSize}",
                onMinus = { AppearanceStore.update { it.copy(fontSize = (it.fontSize - 1).coerceIn(Appearance.FONT_SIZES)) } },
                onPlus = { AppearanceStore.update { it.copy(fontSize = (it.fontSize + 1).coerceIn(Appearance.FONT_SIZES)) } })
            LabeledSlider("Интервал между строками", String.format(Locale.ROOT, "%.0f%%", a.lineSpacing * 100),
                a.lineSpacing, Appearance.LINE_SPACING) { v -> AppearanceStore.update { it.copy(lineSpacing = (v * 20).roundToInt() / 20f) } }
            LabeledSlider("Отступ между абзацами", "${a.paragraphSpacing}",
                a.paragraphSpacing.toFloat(), Appearance.PARAGRAPH_SPACING.first.toFloat()..Appearance.PARAGRAPH_SPACING.last.toFloat()) { v ->
                AppearanceStore.update { it.copy(paragraphSpacing = v.roundToInt()) }
            }
            LabeledSlider("Поля", "${a.margin}",
                a.margin.toFloat(), Appearance.MARGINS.first.toFloat()..Appearance.MARGINS.last.toFloat()) { v ->
                AppearanceStore.update { it.copy(margin = v.roundToInt()) }
            }
            LabeledSlider("Размер перевода над словами", String.format(Locale.ROOT, "%.0f%%", a.glossScale * 100),
                a.glossScale, Appearance.GLOSS_SCALE) { v -> AppearanceStore.update { it.copy(glossScale = (v * 50).roundToInt() / 50f) } }
            if (chinese) LabeledSlider("Размер пиньиня", String.format(Locale.ROOT, "%.0f%%", a.pinyinScale * 100),
                a.pinyinScale, Appearance.PINYIN_SCALE) { v -> AppearanceStore.update { it.copy(pinyinScale = (v * 50).roundToInt() / 50f) } }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextAlignMode.entries.forEach { m ->
                    FilterChip(selected = a.align == m, onClick = { AppearanceStore.update { it.copy(align = m) } }, label = { Text(m.title) })
                }
            }
            SwitchRow("Красная строка", a.indent) { on -> AppearanceStore.update { it.copy(indent = on) } }
            HorizontalDivider(color = scheme.outlineVariant)
            TextButton(onClick = {
                val defaults = Appearance()
                AppearanceStore.update { it.copy(
                    hanFont = defaults.hanFont, latinFont = defaults.latinFont, fontSize = defaults.fontSize,
                    lineSpacing = defaults.lineSpacing, paragraphSpacing = defaults.paragraphSpacing,
                    margin = defaults.margin, align = defaults.align, indent = defaults.indent, pinyinScale = defaults.pinyinScale,
                    glossScale = defaults.glossScale
                ) }
            }) { Text("Сбросить настройки текста") }
        }
    }
}

@Composable
private fun LineSample(color: androidx.compose.ui.graphics.Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(28.dp).height(3.dp).background(color))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ThemeCard(theme: ReaderTheme, selected: Boolean, onClick: () -> Unit) {
    val s = theme.resolve(isSystemInDarkTheme()).spec
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = s.background,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else s.border),
        modifier = Modifier.width(112.dp).height(118.dp)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (chinese) "hàn" else " ", color = s.pinyin, fontFamily = s.pinyinFont, fontSize = 11.sp)
            Text(if (chinese) "汉字" else "Aa", color = s.text, fontFamily = (if (chinese) s.defaultHanFont else s.defaultLatinFont).family, fontSize = 24.sp)
            Box(Modifier.width(28.dp).height(3.dp).background(s.accent))
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(theme.title, color = s.text, fontFamily = s.display, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                if (selected) Icon(LexiconIcons.Check, contentDescription = "Выбрана", tint = s.accentText, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun FontRow(font: HanFont, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .background(if (selected) scheme.secondaryContainer else scheme.surface, RoundedCornerShape(LocalThemeSpec.current.corner))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(font.sampleFor(chinese), fontFamily = font.family, fontSize = 24.sp, modifier = Modifier.widthIn(min = 112.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(font.title, style = MaterialTheme.typography.bodyLarge)
            Text(font.style, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        if (selected) Icon(LexiconIcons.Check, contentDescription = "Выбран", tint = scheme.primary)
    }
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        TextButton(onClick = onMinus) { Text("A−") }
        Text(value, Modifier.widthIn(min = 32.dp), style = MaterialTheme.typography.bodyLarge)
        TextButton(onClick = onPlus) { Text("A+") }
    }
}

@Composable
private fun LabeledSlider(label: String, value: String, current: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = current, onValueChange = onChange, valueRange = range)
    }
}
