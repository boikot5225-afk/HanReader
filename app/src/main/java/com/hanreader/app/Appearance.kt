package com.hanreader.app

import android.content.Context
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.PinyinMode
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ---------------------------------------------------------------- fonts

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, vararg weights: FontWeight): FontFamily = FontFamily(
    weights.map { w -> Font(res, w, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight))) }
)

object AppFonts {
    val NotoSerifSc: FontFamily = variable(R.font.noto_serif_sc, FontWeight.Normal, FontWeight.SemiBold)
    val NotoSansSc: FontFamily = variable(R.font.noto_sans_sc, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)
    val WenKai: FontFamily = FontFamily(Font(R.font.lxgw_wenkai, FontWeight.Normal))
    val Fangsong: FontFamily = FontFamily(Font(R.font.zhuque_fangsong, FontWeight.Normal))
    val Oswald: FontFamily = variable(R.font.oswald, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)
    val PlexMono: FontFamily = FontFamily(
        Font(R.font.plex_mono_regular, FontWeight.Normal),
        Font(R.font.plex_mono_medium, FontWeight.Medium)
    )
    @OptIn(ExperimentalTextApi::class)
    val Cormorant: FontFamily = FontFamily(
        Font(R.font.cormorant, FontWeight.Medium, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
        Font(R.font.cormorant, FontWeight.SemiBold, FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
        Font(R.font.cormorant_italic, FontWeight.Medium, FontStyle.Italic, variationSettings = FontVariation.Settings(FontVariation.weight(500)))
    )
    val Inter: FontFamily = variable(R.font.inter, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)
    /** Book faces for languages written in Latin letters (Spanish). */
    val Literata: FontFamily = variable(R.font.literata, FontWeight.Normal, FontWeight.SemiBold)
    val Lora: FontFamily = variable(R.font.lora, FontWeight.Normal, FontWeight.SemiBold)
}

/**
 * The text faces: the four classic styles of Chinese type, book faces for Latin letters
 * ([latin], for Spanish), and the phone's own font (both).
 */
enum class HanFont(val title: String, val style: String, val sample: String, val latin: Boolean = false) {
    SERIF("Noto Serif SC", "宋体 · антиква", "雨夜的灯"),
    SANS("Noto Sans SC", "黑体 · гротеск", "雨夜的灯"),
    KAI("LXGW WenKai", "楷体 · кай", "雨夜的灯"),
    FANGSONG("Zhuque Fangsong", "仿宋 · фансун", "雨夜的灯"),
    LITERATA("Literata", "антиква для чтения", "La lluvia", latin = true),
    LORA("Lora", "мягкая антиква", "La lluvia", latin = true),
    INTER("Inter", "гротеск", "La lluvia", latin = true),
    SYSTEM("Системный", "как в телефоне", "雨夜的灯");

    /** The sample in the language being read. */
    fun sampleFor(language: LanguageInfo): String = when (language) {
        Languages.CHINESE -> sample
        Languages.JAPANESE -> "雨の夜"
        Languages.ENGLISH -> "Rain"
        else -> "Lluvia"
    }

    /** Faces offered for the language being read. */
    companion object {
        fun offered(language: LanguageInfo): List<HanFont> =
            if (language == Languages.JAPANESE) listOf(SYSTEM)
            else entries.filter { it == SYSTEM || it.latin == (language.readingTitle == null) }
    }

    val family: FontFamily
        get() = when (this) {
            SERIF -> AppFonts.NotoSerifSc
            SANS -> AppFonts.NotoSansSc
            KAI -> AppFonts.WenKai
            FANGSONG -> AppFonts.Fangsong
            LITERATA -> AppFonts.Literata
            LORA -> AppFonts.Lora
            INTER -> AppFonts.Inter
            SYSTEM -> FontFamily.Default
        }
}

// ---------------------------------------------------------------- themes

/** Kanji and Chinese characters share code points: the phone draws the Japanese shapes only when told the language. */
internal fun glyphLocale(language: LanguageInfo): LocaleList? =
    if (language == Languages.JAPANESE) LocaleList("ja") else null

/** Everything a theme decides: colours, Latin/Cyrillic type, corner radius. */
data class ThemeSpec(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val text: Color,
    val muted: Color,
    val border: Color,
    val accent: Color,
    /** Accent used as text (lighter on dark themes, for contrast). */
    val accentText: Color,
    val onAccent: Color,
    val selection: Color,
    val pinyin: Color,
    val saved: Color,
    /** Underline of words not known yet (red) and of words recommended for the reader's level (blue). */
    val unknownLine: Color,
    val recommendedLine: Color,
    /** Dark "hero" block used by the study screens and the main buttons. */
    val hero: Color,
    val onHero: Color,
    val display: FontFamily,
    val body: FontFamily,
    val pinyinFont: FontFamily,
    val pinyinItalic: Boolean,
    /** Pinyin size correction for fonts with a small x-height (Cormorant). */
    val pinyinBoost: Float = 1f,
    val corner: Dp,
    val defaultHanFont: HanFont,
    /** The theme's face for Latin-letter languages: a serif book face, or the grotesque for a sans theme. */
    val defaultLatinFont: HanFont = if (defaultHanFont == HanFont.SANS) HanFont.INTER else HanFont.LITERATA
)

enum class ReaderTheme(val title: String, val note: String) {
    NOIR("Нуар", "чёрно-белая, один красный акцент"),
    NEON("Неонуар", "ночной город, неон"),
    CLASSIC("Классика", "бумага, чернила, бордо"),
    PAPER("Бумага", "светлая, для дня"),
    AUTO("Авто", "днём «Бумага», ночью «Нуар»");

    /** The concrete theme: AUTO follows the system day/night setting. */
    fun resolve(systemDark: Boolean): ReaderTheme = if (this == AUTO) (if (systemDark) NOIR else PAPER) else this

    val spec: ThemeSpec
        get() = when (this) {
            NOIR, AUTO -> NoirSpec
            NEON -> NeonSpec
            CLASSIC -> ClassicSpec
            PAPER -> PaperSpec
        }
}

private val NoirSpec = ThemeSpec(
    dark = true,
    background = Color(0xFF0D0D0D), surface = Color(0xFF161616), surfaceHigh = Color(0xFF222222),
    text = Color(0xFFEDE9E2), muted = Color(0xFF9A968F), border = Color(0xFF333333),
    accent = Color(0xFFE0574A), accentText = Color(0xFFE0574A), onAccent = Color(0xFF0D0D0D),
    selection = Color(0xFF3B1513), pinyin = Color(0xFF9A968F), saved = Color(0xFFEDE9E2),
    unknownLine = Color(0xFFE0574A), recommendedLine = Color(0xFF6EA8FF),
    hero = Color(0xFFEDE9E2), onHero = Color(0xFF0D0D0D),
    display = AppFonts.Oswald, body = AppFonts.Inter, pinyinFont = AppFonts.Inter, pinyinItalic = false,
    corner = 0.dp, defaultHanFont = HanFont.SERIF
)

private val NeonSpec = ThemeSpec(
    dark = true,
    background = Color(0xFF0A0C14), surface = Color(0xFF11142A), surfaceHigh = Color(0xFF1A1F3A),
    text = Color(0xFFE7E4F2), muted = Color(0xFF8F93AD), border = Color(0xFF2E3355),
    accent = Color(0xFFFF4F9E), accentText = Color(0xFFFF6FB0), onAccent = Color(0xFF14050C),
    selection = Color(0xFF36182D), pinyin = Color(0xFF4FD8E6), saved = Color(0xFFF2B66B),
    unknownLine = Color(0xFFFF5C6C), recommendedLine = Color(0xFF6EA8FF),
    hero = Color(0xFFFF4F9E), onHero = Color(0xFF14050C),
    display = AppFonts.PlexMono, body = AppFonts.Inter, pinyinFont = AppFonts.PlexMono, pinyinItalic = false,
    corner = 14.dp, defaultHanFont = HanFont.SERIF
)

private val ClassicSpec = ThemeSpec(
    dark = false,
    background = Color(0xFFF3EDE1), surface = Color(0xFFFBF7EF), surfaceHigh = Color(0xFFE9E0CF),
    text = Color(0xFF1D1B18), muted = Color(0xFF6B6459), border = Color(0xFFCFC3AE),
    accent = Color(0xFF7A2E2A), accentText = Color(0xFF7A2E2A), onAccent = Color(0xFFFBF7EF),
    selection = Color(0xFFE6D3C2), pinyin = Color(0xFF6B6459), saved = Color(0xFF2E6B5E),
    unknownLine = Color(0xFFB3261E), recommendedLine = Color(0xFF1E5BB8),
    hero = Color(0xFF7A2E2A), onHero = Color(0xFFFBF7EF),
    display = AppFonts.Cormorant, body = AppFonts.Cormorant, pinyinFont = AppFonts.Cormorant, pinyinItalic = true, pinyinBoost = 1.15f,
    corner = 0.dp, defaultHanFont = HanFont.SERIF
)

private val PaperSpec = ThemeSpec(
    dark = false,
    background = Color(0xFFF7F5F0), surface = Color(0xFFFFFFFF), surfaceHigh = Color(0xFFEAE6DD),
    text = Color(0xFF1F1E1C), muted = Color(0xFF5F5B54), border = Color(0xFFDAD5CB),
    accent = Color(0xFF1F6F66), accentText = Color(0xFF1F6F66), onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFFD6EFEA), pinyin = Color(0xFF5F5B54), saved = Color(0xFF1F6F66),
    unknownLine = Color(0xFFC62828), recommendedLine = Color(0xFF1E5BB8),
    hero = Color(0xFF1F1E1C), onHero = Color(0xFFF7F5F0),
    display = AppFonts.Inter, body = AppFonts.Inter, pinyinFont = AppFonts.Inter, pinyinItalic = false,
    corner = 16.dp, defaultHanFont = HanFont.SANS
)

/** Material colours for the whole app, from the theme. */
fun ThemeSpec.colorScheme(): ColorScheme {
    val error = if (dark) Color(0xFFFFB4A6) else Color(0xFFA23B2A)
    return if (dark) darkColorScheme(
        primary = accentText, onPrimary = onAccent, primaryContainer = selection, onPrimaryContainer = text,
        secondary = accentText, onSecondary = onAccent, secondaryContainer = selection, onSecondaryContainer = text,
        background = background, onBackground = text, surface = surface, onSurface = text,
        surfaceVariant = surfaceHigh, onSurfaceVariant = muted,
        surfaceContainerLowest = background, surfaceContainerLow = surface, surfaceContainer = surfaceHigh,
        surfaceContainerHigh = surfaceHigh, surfaceContainerHighest = border,
        inverseSurface = hero, inverseOnSurface = onHero, outline = border, outlineVariant = border,
        error = error, onError = background, errorContainer = selection, onErrorContainer = text
    ) else lightColorScheme(
        primary = accent, onPrimary = onAccent, primaryContainer = selection, onPrimaryContainer = text,
        secondary = accent, onSecondary = onAccent, secondaryContainer = selection, onSecondaryContainer = text,
        background = background, onBackground = text, surface = surface, onSurface = text,
        surfaceVariant = surfaceHigh, onSurfaceVariant = muted,
        surfaceContainerLowest = surface, surfaceContainerLow = surface, surfaceContainer = surfaceHigh,
        surfaceContainerHigh = surfaceHigh, surfaceContainerHighest = border,
        inverseSurface = hero, inverseOnSurface = onHero, outline = border, outlineVariant = border,
        error = error, onError = surface, errorContainer = selection, onErrorContainer = text
    )
}

// ---------------------------------------------------------------- settings

enum class TextAlignMode(val title: String) { LEFT("По левому краю"), JUSTIFY("По ширине") }

enum class ReadingMode(val title: String) { PAGES("Страницы"), SCROLL("Прокрутка") }

/** Presets for learning aids. A null profile keeps the reader’s original individual choices. */
enum class ReadingProfile(val title: String) {
    FREE("Свободный"), ADAPTIVE("Адаптивный"), INTENSIVE("Интенсивный")
}

/** A short translation above the pinyin: none, over unknown words, or only over recommended ones. */
enum class GlossMode(val title: String) { OFF("Выкл"), UNKNOWN("Над незнакомыми"), RECOMMENDED("Над рекомендуемыми") }

/** Characters to draw: as the book has them, or converted (the dictionary always works in simplified). */
enum class ScriptMode(val title: String) { AS_BOOK("Как в книге"), SIMPLIFIED("Упрощённые"), TRADITIONAL("Традиционные") }

/** Colours by tone (1 red, 2 green, 3 blue, 4 purple, neutral grey), like study dictionaries. */
enum class ToneColors(val title: String, val pinyin: Boolean, val han: Boolean) {
    OFF("Выкл", false, false), PINYIN("Пиньинь", true, false), HAN("Иероглифы", false, true), BOTH("Оба", true, true)
}

/** Reader appearance, saved per device. Ranges are enforced on load. */
data class Appearance(
    val theme: ReaderTheme = ReaderTheme.AUTO,
    /** null: the theme's own default font. */
    val hanFont: HanFont? = null,
    /** The face for a Latin-letter language (Spanish), kept apart from the Chinese one; null: the theme's. */
    val latinFont: HanFont? = null,
    val fontSize: Int = 22,
    /** Extra space between lines, as a share of the character height. */
    val lineSpacing: Float = 0.35f,
    val paragraphSpacing: Int = 14,
    val margin: Int = 22,
    val align: TextAlignMode = TextAlignMode.JUSTIFY,
    val indent: Boolean = true,
    /** Pinyin size relative to the characters. */
    val pinyinScale: Float = 0.5f,
    val glossScale: Float = 0.42f,
    val mode: ReadingMode = ReadingMode.PAGES,
    /** Volume keys turn pages in page mode. */
    val volumeKeys: Boolean = true,
    val keepScreenOn: Boolean = true,
    /** Screen brightness while reading, 0..1; negative = the system setting. */
    val brightness: Float = -1f,
    /** Underline words not known yet (red line). */
    val markUnknown: Boolean = false,
    val colorUnknownByHistory: Boolean = false,
    val markContextSenses: Boolean = true,
    /** Underline words recommended for the reader's level (blue line). */
    val markRecommended: Boolean = false,
    /** How many recommended words a chapter shows at most. */
    val recommendedPerChapter: Int = 12,
    val gloss: GlossMode = GlossMode.OFF,
    val script: ScriptMode = ScriptMode.AS_BOOK,
    val tones: ToneColors = ToneColors.OFF,
    /** The translation over a word fades after its first [GLOSS_REPEATS] appearances in a chapter. */
    val glossFade: Boolean = true,
    /** At the end of a chapter: «Итог главы» with its words and phrases worth a second look. */
    val chapterSummary: Boolean = true,
    /** Spanish: the variant whose regional senses come first (Spain, Latin America) or none. */
    val esVariant: com.hanreader.app.es.EsVariant = com.hanreader.app.es.EsVariant.ANY,
    val profile: ReadingProfile? = null,
    val pinyinMode: PinyinMode = PinyinMode.ALL,
    /** Only a direct tap in the book. Range selections and notes keep the full sheet. */
    val compactDictionary: Boolean = profile != ReadingProfile.INTENSIVE,
    /** Optional exception to a known mark, only for a matching reading that needed help. */
    val restoreFailedReading: Boolean = false,
    /** Use the foreground ink for translation and uncoloured pronunciation rows. */
    val highContrastHints: Boolean = false,
    /** Japanese and Chinese: the word of the other language in the card, no translation over what is clear from Chinese. */
    val cjkBridge: Boolean = true
) {
    /** A temporary reveal expands only the channels the reader has enabled. */
    internal fun withTemporaryHelp() = copy(
        gloss = if (gloss == GlossMode.OFF) GlossMode.OFF else GlossMode.UNKNOWN,
        pinyinMode = if (pinyinMode == PinyinMode.OFF) PinyinMode.OFF else PinyinMode.ALL,
        glossFade = false
    )

    /**
     * Japanese is set in the phone's own Japanese face: the Chinese ones have no kana and lack a part of the kanji.
     * The faces chosen for Chinese and for the Latin-script languages stay as they are.
     */
    fun hanFontFor(spec: ThemeSpec, language: LanguageInfo = Languages.current): HanFont =
        if (language == Languages.JAPANESE) HanFont.SYSTEM
        else if (language.readingTitle != null) hanFont?.takeIf { !it.latin } ?: spec.defaultHanFont
        else latinFont?.takeIf { it.latin || it == HanFont.SYSTEM } ?: spec.defaultLatinFont

    internal fun withReaderFont(language: LanguageInfo, font: HanFont?): Appearance =
        if (language.readingTitle != null) copy(hanFont = font) else copy(latinFont = font)

    companion object {
        val FONT_SIZES = 16..34
        val LINE_SPACING = 0.1f..0.9f
        val PARAGRAPH_SPACING = 4..32
        val MARGINS = 8..44
        val PINYIN_SCALE = 0.38f..0.7f
        val GLOSS_SCALE = 0.38f..0.70f
        val RECOMMENDED = 3..40
        const val GLOSS_REPEATS = 3
    }
}

/** One process-wide appearance, observed by the app theme and the reader. */
object AppearanceStore {
    private val state = MutableStateFlow(Appearance())
    val appearance: StateFlow<Appearance> = state.asStateFlow()
    private val reading = MutableStateFlow(state.value.pinyinMode)
    internal val pinyinMode = reading.asStateFlow()
    private var settings: AppearancePreferences? = null

    fun load(context: Context) {
        if (settings != null) return
        val preferences = AppearancePreferences(context.applicationContext)
        settings = preferences
        @Suppress("DEPRECATION")
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        publish(preferences.readAtLaunch(info?.firstInstallTime ?: 0L, info?.lastUpdateTime ?: 0L))
    }

    internal fun reload(context: Context) = publish(AppearancePreferences(context).read())

    private fun publish(value: Appearance) {
        state.value = value
        reading.value = value.pinyinMode
    }

    fun selectProfile(profile: ReadingProfile?) {
        val preferences = settings ?: return
        if (profile != state.value.profile) update { preferences.withProfile(it, profile) }
    }

    fun update(transform: (Appearance) -> Appearance) {
        val next = transform(state.value)
        settings?.write(next)
        publish(next)
    }
}

/** Unprefixed keys belong to the pre-profile reader. Switching modes never overwrites them. */
internal class AppearancePreferences(context: Context) {
    private val p = context.getSharedPreferences("reader_appearance", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("reader_settings", Context.MODE_PRIVATE)

    /** Seed only a verified new installation. A restore, update or unknown install date keeps the old defaults. */
    fun readAtLaunch(firstInstallTime: Long, lastUpdateTime: Long): Appearance {
        if (firstInstallTime > 0L && firstInstallTime == lastUpdateTime && p.all.isEmpty() && legacy.all.isEmpty()) {
            val initial = withProfile(Appearance(glossScale = 0.50f), ReadingProfile.ADAPTIVE)
            write(initial)
            return initial
        }
        return read()
    }

    fun read(): Appearance {
        val d = Appearance()
        val profile = ReadingProfile.entries.firstOrNull { it.name == p.getString("profile", null) }
        val common = Appearance(
            theme = ReaderTheme.entries.firstOrNull { it.name == p.getString("theme", null) } ?: d.theme,
            hanFont = HanFont.entries.firstOrNull { it.name == p.getString("hanFont", null) },
            latinFont = HanFont.entries.firstOrNull { it.name == p.getString("latinFont", null) },
            fontSize = p.getInt("fontSize", d.fontSize).coerceIn(Appearance.FONT_SIZES),
            lineSpacing = p.getFloat("lineSpacing", d.lineSpacing).coerceIn(Appearance.LINE_SPACING),
            paragraphSpacing = p.getInt("paragraphSpacing", d.paragraphSpacing).coerceIn(Appearance.PARAGRAPH_SPACING),
            margin = p.getInt("margin", d.margin).coerceIn(Appearance.MARGINS),
            align = TextAlignMode.entries.firstOrNull { it.name == p.getString("align", null) } ?: d.align,
            indent = p.getBoolean("indent", d.indent),
            pinyinScale = p.getFloat("pinyinScale", d.pinyinScale).coerceIn(Appearance.PINYIN_SCALE),
            glossScale = p.getFloat("glossScale", d.glossScale).coerceIn(Appearance.GLOSS_SCALE),
            highContrastHints = p.getBoolean("highContrastHints", d.highContrastHints),
            cjkBridge = p.getBoolean("cjkBridge", d.cjkBridge),
            mode = ReadingMode.entries.firstOrNull { it.name == p.getString("mode", null) } ?: d.mode,
            volumeKeys = p.getBoolean("volumeKeys", d.volumeKeys),
            keepScreenOn = p.getBoolean("keepScreenOn", d.keepScreenOn),
            brightness = p.getFloat("brightness", d.brightness).coerceAtMost(1f),
            script = ScriptMode.entries.firstOrNull { it.name == p.getString("script", null) } ?: d.script,
            esVariant = com.hanreader.app.es.EsVariant.entries.firstOrNull { it.name == p.getString("esVariant", null) } ?: d.esVariant
        )
        return withProfile(common, profile)
    }

    fun withProfile(common: Appearance, profile: ReadingProfile?): Appearance {
        val d = when (profile) {
            null -> Appearance(pinyinMode = PinyinMode.entries.firstOrNull { it.name == legacy.getString("pinyin", null) }
                ?: PinyinMode.ALL)
            ReadingProfile.FREE -> Appearance(pinyinMode = PinyinMode.OFF, markContextSenses = false,
                glossFade = false, chapterSummary = false)
            ReadingProfile.ADAPTIVE -> Appearance(gloss = GlossMode.UNKNOWN, pinyinMode = PinyinMode.UNKNOWN)
            ReadingProfile.INTENSIVE -> Appearance(gloss = GlossMode.UNKNOWN, glossFade = false, compactDictionary = false)
        }
        val prefix = profile?.let { "${it.name}." }.orEmpty()
        return common.copy(
            profile = profile,
            pinyinMode = PinyinMode.entries.firstOrNull { it.name == p.getString(prefix + "pinyin", null) } ?: d.pinyinMode,
            markUnknown = p.getBoolean(prefix + "markUnknown", d.markUnknown),
            colorUnknownByHistory = p.getBoolean(prefix + "colorUnknownByHistory", d.colorUnknownByHistory),
            markContextSenses = p.getBoolean(prefix + "markContextSenses", d.markContextSenses),
            markRecommended = p.getBoolean(prefix + "markRecommended", d.markRecommended),
            recommendedPerChapter = p.getInt(prefix + "recommendedPerChapter", d.recommendedPerChapter).coerceIn(Appearance.RECOMMENDED),
            gloss = GlossMode.entries.firstOrNull { it.name == p.getString(prefix + "gloss", null) } ?: d.gloss,
            tones = ToneColors.entries.firstOrNull { it.name == p.getString(prefix + "tones", null) } ?: d.tones,
            glossFade = p.getBoolean(prefix + "glossFade", d.glossFade),
            chapterSummary = p.getBoolean(prefix + "chapterSummary", d.chapterSummary),
            compactDictionary = p.getBoolean(prefix + "compactDictionary", d.compactDictionary),
            restoreFailedReading = p.getBoolean(prefix + "restoreFailedReading", d.restoreFailedReading)
        )
    }

    fun write(next: Appearance) {
        p.edit().apply {
            putString("theme", next.theme.name)
            if (next.hanFont == null) remove("hanFont") else putString("hanFont", next.hanFont.name)
            if (next.latinFont == null) remove("latinFont") else putString("latinFont", next.latinFont.name)
            putInt("fontSize", next.fontSize)
            putFloat("lineSpacing", next.lineSpacing)
            putInt("paragraphSpacing", next.paragraphSpacing)
            putInt("margin", next.margin)
            putString("align", next.align.name)
            putBoolean("indent", next.indent)
            putFloat("pinyinScale", next.pinyinScale)
            putFloat("glossScale", next.glossScale)
            putBoolean("highContrastHints", next.highContrastHints)
            putBoolean("cjkBridge", next.cjkBridge)
            putString("mode", next.mode.name)
            putBoolean("volumeKeys", next.volumeKeys)
            putBoolean("keepScreenOn", next.keepScreenOn)
            putFloat("brightness", next.brightness)
            putString("profile", next.profile?.name)
            val prefix = next.profile?.let { "${it.name}." }.orEmpty()
            putString(prefix + "pinyin", next.pinyinMode.name)
            putBoolean(prefix + "markUnknown", next.markUnknown)
            putBoolean(prefix + "colorUnknownByHistory", next.colorUnknownByHistory)
            putBoolean(prefix + "markContextSenses", next.markContextSenses)
            putBoolean(prefix + "markRecommended", next.markRecommended)
            putInt(prefix + "recommendedPerChapter", next.recommendedPerChapter)
            putString(prefix + "gloss", next.gloss.name)
            putString("script", next.script.name)
            putString(prefix + "tones", next.tones.name)
            putBoolean(prefix + "glossFade", next.glossFade)
            putBoolean(prefix + "chapterSummary", next.chapterSummary)
            putBoolean(prefix + "compactDictionary", next.compactDictionary)
            putBoolean(prefix + "restoreFailedReading", next.restoreFailedReading)
            putString("esVariant", next.esVariant.name)
            apply()
        }
    }
}

/** Volume-key page turns: the reader switches this on, MainActivity forwards the keys. */
object ReaderKeys {
    private val owners = HashSet<Any>()
    @Volatile var active: Boolean = false
        private set
    @Synchronized fun acquire(owner: Any) { owners += owner; active = true }
    @Synchronized fun release(owner: Any) { owners -= owner; active = owners.isNotEmpty() }
    val turns = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 8)
}

/** A book file another app asked HanReader to open (VIEW / SEND), waiting to be imported. */
object IncomingBooks {
    val pending = MutableStateFlow<android.net.Uri?>(null)
    /** Text shared or selected in another app, waiting in the paste window. */
    val text = MutableStateFlow<String?>(null)

    fun take(intent: android.content.Intent?) {
        intent ?: return
        // Selected text («Читать в HanReader») or shared text without a file.
        val shared = when (intent.action) {
            android.content.Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(android.content.Intent.EXTRA_PROCESS_TEXT)
            android.content.Intent.ACTION_SEND ->
                if (intent.hasExtra(android.content.Intent.EXTRA_STREAM)) null else intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)
            else -> null
        }
        if (!shared.isNullOrBlank()) { text.value = shared.toString(); return }
        val uri = when (intent.action) {
            android.content.Intent.ACTION_VIEW -> intent.data
            android.content.Intent.ACTION_SEND ->
                if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        pending.value = uri
    }
}
