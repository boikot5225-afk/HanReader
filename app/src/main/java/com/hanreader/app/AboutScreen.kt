package com.hanreader.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

/** The app's name: «汉读 HanReader» for the Chinese app, BuildConfig.APP_NAME for another. */
@Composable
internal fun appTitle(): String =
    if (com.hanreader.app.lang.Languages.default == com.hanreader.app.lang.Languages.CHINESE) "汉读 HanReader"
    else BuildConfig.APP_NAME

/** One source the app is built from: what it gives, who made it, its licence, the file with the details. */
internal data class Credit(val what: String, val source: String, val license: String, val file: String, val language: String? = null) {
    val assetPath: String get() = if ('/' in file) file else "licenses/$file"
}

internal val CREDITS = listOf(
    Credit("Китайско-английский словарь", "CC-CEDICT, MDBG", "CC BY-SA 4.0", "CC-CEDICT_NOTICE.txt", "zh"),
    Credit("Русские значения", "Русский Викисловарь (через kaikki.org)", "CC BY-SA 4.0", "RU_WIKTIONARY_NOTICE.txt", "zh"),
    Credit("Идиомы, пословицы и слова", "Английский Викисловарь (через kaikki.org)", "CC BY-SA 4.0", "EN_WIKTIONARY_NOTICE.txt", "zh"),
    Credit("Испанский словарь", "Русский и английский Викисловарь (через kaikki.org)", "CC BY-SA 4.0", "ES_WIKTIONARY_NOTICE.txt", "es"),
    Credit("Английский словарь", "Русский и английский Викисловарь (через kaikki.org)", "CC BY-SA 4.0", "en/NOTICE.txt"),
    Credit("Японский словарь", "JMdict, EDRDG (через jmdict-simplified)", "CC BY-SA 4.0", "ja/NOTICE.txt", "ja"),
    Credit("Японские слова, чтения и словарные формы", "Kuromoji 0.9.0, IPADIC", "Apache 2.0, лицензия IPADIC", "KUROMOJI_NOTICE.txt", "ja"),
    Credit("Порядок черт кандзи и каны, компоненты", "KanjiVG, Ulrich Apel", "CC BY-SA 3.0", "KANJIVG_NOTICE.txt", "ja"),
    Credit("Чтения и значения кандзи", "KANJIDIC2, EDRDG (через jmdict-simplified)", "CC BY-SA 4.0", "KANJIDIC_NOTICE.txt", "ja"),
    Credit("Машинный перевод значений на русский", "производная от CC-CEDICT и Викисловаря, перевод DeepSeek", "CC BY-SA 4.0", "RU_AI_NOTICE.txt", "zh"),
    Credit("Разбивка текста на слова", "Jieba 0.42.1", "MIT", "JIEBA_NOTICE.txt", "zh"),
    Credit("Имена собственные", "разметка словаря Jieba", "MIT", "NAMES_NOTICE.txt", "zh"),
    Credit("Чтения пиньинь", "pypinyin 0.53.0", "MIT", "PYPINYIN_NOTICE.txt", "zh"),
    Credit("Уровни HSK 3.0 и 2.0", "Complete HSK Vocabulary; hskhsk.com", "MIT", "HSK_LEVELS_NOTICE.txt", "zh"),
    Credit("Частоты слов HSK", "Complete HSK Vocabulary", "MIT", "HSK_FREQUENCY_NOTICE.txt", "zh"),
    Credit("Упрощённые и традиционные иероглифы", "OpenCC", "Apache 2.0", "OPENCC_NOTICE.txt", "zh"),
    Credit("Общие слова и знаки японского и китайского", "производная от JMdict, CC-CEDICT и OpenCC, сверено вручную", "CC BY-SA 4.0", "CJK_PAIRS_NOTICE.txt"),
    Credit("Порядок черт иероглифов", "Make Me a Hanzi", "Arphic Public License", "MAKEMEAHANZI_NOTICE.txt", "zh"),
    Credit("Графические компоненты иероглифов", "Make Me a Hanzi", "LGPL 3.0 или новее", "HANZI_COMPONENTS_NOTICE.txt", "zh"),
    Credit("Дополнительные разложения иероглифов", "CHISE IDS", "GPL 2.0 или новее", "CHISE_IDS_NOTICE.txt", "zh"),
    Credit("Шрифты", "Literata, Lora, Noto, LXGW WenKai, Zhuque Fangsong, Inter и др.", "SIL OFL 1.1", "FONTS_NOTICE.txt"),
    Credit("Библиотеки", "Kotlin, AndroidX, jsoup", "Apache 2.0, MIT", "LIBRARIES_NOTICE.txt"),
)

internal val LICENSE_TEXTS = listOf(
    "Apache License 2.0" to "APACHE-2.0.txt",
    "SIL Open Font License 1.1" to "OFL.txt",
    "GNU LGPL 3.0" to "MAKEMEAHANZI-LGPL-3.txt",
    "GNU GPL 3.0" to "MAKEMEAHANZI-GPL-3.txt",
    "GNU GPL 2.0" to "CHISE-GPL-2.txt"
)

/** Settings entry: the version (opens «О приложении») and the developer's contacts. */
@Composable
fun AboutSection() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val version = remember { appVersion(context) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Overline("О приложении")
        LinkRow(
            title = "${BuildConfig.APP_NAME} $version",
            subtitle = "Источники данных, лицензии, конфиденциальность",
            onClick = { open = true }
        )
        ContactRows()
    }
    if (open) AboutDialog(onClose = { open = false })
}

private fun appVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

/** A full-width row that opens something: left-aligned text that wraps, never clipped. */
@Composable
private fun LinkRow(title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Icon(LexiconIcons.ChevronDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp).graphicsLayer(rotationZ = -90f))
    }
}

/** E-mail and Telegram: a tap writes to the developer, the copy button copies the address. */
@Composable
fun ContactRows() {
    val context = LocalContext.current
    ContactRow(
        label = "Почта", value = DEVELOPER_EMAIL,
        open = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$DEVELOPER_EMAIL")).putExtra(Intent.EXTRA_SUBJECT, "${BuildConfig.APP_NAME} ${appVersion(context)}")
    )
    ContactRow(
        label = "Telegram", value = DEVELOPER_TELEGRAM,
        open = Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/" + DEVELOPER_TELEGRAM.removePrefix("@")))
    )
}

@Composable
private fun ContactRow(label: String, value: String, open: Intent) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).clickable {
                runCatching { context.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { Toast.makeText(context, "Нет приложения, чтобы открыть: адрес скопирован", Toast.LENGTH_SHORT).show(); clipboard.setText(AnnotatedString(value)) }
            }.padding(vertical = 6.dp)
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        }
        IconButton(onClick = {
            clipboard.setText(AnnotatedString(value))
            Toast.makeText(context, "Скопировано: $value", Toast.LENGTH_SHORT).show()
        }) { Icon(LexiconIcons.Copy, contentDescription = "Скопировать $value", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
fun AboutDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf<Pair<String, String>?>(null) }
    val version = remember { appVersion(context) }
    Dialog(onDismissRequest = { if (shown != null) shown = null else onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (shown != null) shown = null else onClose() }) { Icon(LexiconIcons.Back, contentDescription = "Назад") }
                Text(shown?.first ?: "О приложении", style = MaterialTheme.typography.titleMedium)
            }
            val doc = shown
            if (doc != null) {
                val text = remember(doc) {
                    runCatching { context.assets.open(doc.second).bufferedReader().use { it.readText() } }.getOrDefault("Файл не найден")
                }
                Text(
                    text, Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    fontFamily = if (doc.second.endsWith(".md")) null else FontFamily.Monospace,
                    fontSize = if (doc.second.endsWith(".md")) 15.sp else 12.sp
                )
                return@Column
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${appTitle()} $version", style = MaterialTheme.typography.headlineSmall, fontFamily = WordFont)
                Text(
                    "Читалка книг со словарём, подсказками и карточками. " +
                        (if (com.hanreader.app.lang.Languages.AVAILABLE.size > 1) "Языки книг: " else "Язык книг: ") +
                        com.hanreader.app.lang.Languages.AVAILABLE.joinToString(", ") { it.title.lowercase(java.util.Locale.ROOT) } +
                        ". Работает без интернета и не собирает личные данные.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Overline("Связь с разработчиком", Modifier.padding(top = 4.dp))
                ContactRows()
                Text(
                    "Сайт: boikot5225-afk.github.io/HanReader · исходный код и данные: github.com/boikot5225-afk/HanReader",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinkRow("Политика конфиденциальности", onClick = { shown = "Политика конфиденциальности" to "privacy_ru.md" })
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Overline("Источники данных")
                Text(
                    "Словари под лицензиями CC BY-SA входят в приложение в изменённом виде (сжатый формат, русский перевод) и распространяются под той же лицензией.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // Only the sources of the languages this app reads.
                CREDITS.filter { c -> c.language == null || com.hanreader.app.lang.Languages.AVAILABLE.any { it.tag.startsWith(c.language) } }.forEach { c ->
                    Column(Modifier.fillMaxWidth().clickable { shown = c.what to c.assetPath }.padding(vertical = 6.dp)) {
                        Text(c.what, style = MaterialTheme.typography.titleSmall)
                        Text("${c.source} · ${c.license}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Overline("Тексты лицензий")
                LICENSE_TEXTS.forEach { (name, file) ->
                    LinkRow(name, onClick = { shown = name to "licenses/$file" })
                }
                Text(
                    "CC BY-SA 4.0: creativecommons.org/licenses/by-sa/4.0 · CC BY-SA 3.0: creativecommons.org/licenses/by-sa/3.0 · MIT: условия приведены в файлах источников.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 24.dp)
                )
            }
        }
    }
}
