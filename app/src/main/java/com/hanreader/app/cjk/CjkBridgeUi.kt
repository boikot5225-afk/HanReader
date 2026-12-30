package com.hanreader.app.cjk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.hanreader.app.HanFont
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.ja.JaEngine
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.reader.RToken
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.CancellationException

/** Null while it loads, when it is turned off or when the app has only one of the two languages. */
@Composable
internal fun rememberCjkBridge(enabled: Boolean): CjkBridge? {
    val context = LocalContext.current
    val wanted = enabled && CjkBridgeStore.applies()
    val bridge by produceState<CjkBridge?>(null, context, wanted) {
        value = if (!wanted) null else try {
            CjkBridgeStore.load(context)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null } // The card works without it.
    }
    return bridge
}

/** The pair of the word of a card. [token]: the word on the page when it is one token, for its reading there. */
internal fun CjkBridge.pairOf(engine: LanguageModule, word: String, token: RToken?): CjkPair? = when (engine) {
    is ZhEngine -> forChinese(word, token?.pinyin)
    is JaEngine -> if (!hasJapanese(word)) null else forJapanese(word, token?.let(engine::lemmaReading) ?: engine.reading(word))
    else -> null
}

/** What the Chinese usually say for the Japanese word of a card; nothing in a Chinese book. */
internal fun CjkBridge.usualOf(engine: LanguageModule, word: String, token: RToken?): List<UsualWord> =
    if (engine !is JaEngine || word !in usual) emptyList()
    else usualChinese(word, token?.let(engine::lemmaReading) ?: engine.reading(word))

/** The glyphs of the other language: 直 and 骨 have one code and two shapes. */
@Composable
internal fun otherScriptStyle(chinese: Boolean): SpanStyle =
    if (chinese) SpanStyle(fontFamily = LocalThemeSpec.current.defaultHanFont.family, localeList = LocaleList("zh-CN"))
    else SpanStyle(fontFamily = HanFont.SYSTEM.family, localeList = LocaleList("ja"))

/** «По-китайски 电话 diàn huà. Значение то же» under the meaning of the card. [sounds]: also the rule of the readings. */
@Composable
internal fun CjkBridgeNote(pair: CjkPair, japanese: Boolean, sounds: Boolean, context: String? = null, modifier: Modifier = Modifier) {
    val note = pair.note(japanese, context)
    val colors = MaterialTheme.colorScheme
    val script = otherScriptStyle(chinese = japanese)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (note.title != null) Text(note.title, style = MaterialTheme.typography.labelLarge, color = colors.error)
        Text(buildAnnotatedString {
            append(note.language + " ")
            withStyle(script) { append(note.word) }
            append(" " + note.reading)
        }, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
        Text(note.meaning, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (sounds) for (line in pair.soundNotes()) {
            Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

/** «По-китайски обычно 照片 zhào piàn», with the meanings when there are two words: 蓝 (синий), 绿 (зелёный). */
@Composable
internal fun UsualChineseNote(words: List<UsualWord>, modifier: Modifier = Modifier) {
    if (words.isEmpty()) return
    val script = otherScriptStyle(chinese = true)
    Text(buildAnnotatedString {
        append("По-китайски обычно ")
        words.forEachIndexed { i, w ->
            if (i > 0) append(", ")
            withStyle(script) { append(w.chinese) }
            append(" " + w.pinyin)
            if (words.size > 1) append(" (${w.meaning})")
        }
    }, modifier, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
}
