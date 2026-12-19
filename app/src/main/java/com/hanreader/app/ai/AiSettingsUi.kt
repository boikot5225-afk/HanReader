package com.hanreader.app.ai

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AiSettingsSection() {
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = true }) { Text("Сервер Amauta · DeepSeek и Kokoro") }
    if (show) AiSettingsDialog { show = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSettingsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val ai = remember(context) { ContextAi.get(context) }
    val c by ai.settings.config.collectAsState()
    val usage by ai.repository.usage.collectAsState()
    LaunchedEffect(Unit) { ai.repository.refreshUsage() }
    val busy by ai.repository.busy.collectAsState()
    val appearance by com.hanreader.app.AppearanceStore.appearance.collectAsState()
    val message by ai.repository.message.collectAsState()
    val scope = rememberCoroutineScope()
    // Never save this field in savedInstanceState or copy a stored key back into the UI.
    var secret by remember { mutableStateOf("") }
    var model by remember(c.model) { mutableStateOf(c.model) }
    var limit by remember(c.limit) { mutableStateOf(c.limit.toString()) }
    var localMessage by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var journal by remember { mutableStateOf<List<String>>(emptyList()) }
    var showJournal by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { journal = withContext(Dispatchers.IO) { ai.repository.journal.entries() } }
    fun action(work: suspend () -> Unit) {
        scope.launch {
            saving = true
            try { work() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: AiFailure) { localMessage = e.userMessage }
            catch (_: Exception) { localMessage = "Не удалось сохранить настройки или подключиться к серверу Amauta." }
            finally { saving = false }
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!saving) onClose() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 760.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Сервер Amauta", style = MaterialTheme.typography.titleLarge)
            Text("amauta.saintjust.space · DeepSeek и Kokoro", style = MaterialTheme.typography.bodySmall)
            if (c.hasKey) {
                val number = ai.settings.deviceId?.let { " №$it" }.orEmpty()
                Text("Устройство$number привязано. Настройки DeepSeek и голоса выбираются отдельно.")
                var access by remember(number) { mutableStateOf<String?>(null) }
                var checking by remember(number) { mutableStateOf(false) }
                OutlinedButton(enabled = !saving && !checking && !busy, onClick = {
                    checking = true
                    access = null
                    scope.launch {
                        try {
                            access = withContext(Dispatchers.IO) { AmautaDevice.checkAccess(ai.settings) }
                        } finally { checking = false }
                    }
                }) { Text(if (checking) "Проверяю доступ…" else "Проверить доступ бесплатно") }
                access?.let {
                    Text(it)
                    Text("Проверка касается только доступа к шлюзу. Для проверки ответа DeepSeek есть платная кнопка ниже. Для проверки Kokoro прослушай голос в читалке.",
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled = !saving && !busy && !checking, onClick = {
                    action {
                        val revoked = withContext(Dispatchers.IO) { AmautaDevice.unpair(ai.settings) }
                        localMessage = if (revoked) "Устройство отключено."
                            else "Доступ удалён с телефона. Отзови токен устройства$number на VPS."
                    }
                }) { Text("Отключить устройство") }
            } else {
                Text("Введи код из личного кабинета amauta.saintjust.space/admin. Код действует 10 минут. При подключении старые ключи DeepSeek и Kokoro удалятся с телефона.")
                OutlinedTextField(secret, { secret = it.trim().uppercase() }, label = { Text("Одноразовый код") },
                    enabled = !saving, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = !saving && AmautaDevice.codePattern.matches(secret), onClick = {
                    val value = secret
                    secret = ""
                    action {
                        withContext(Dispatchers.IO) { AmautaDevice.pair(context.applicationContext, ai.settings, value) }
                        localMessage = "Устройство подключено. Для Kokoro выбери голос в разделе «Озвучка книг»."
                    }
                }) { Text(if (saving) "Подключение…" else "Подключить устройство") }
            }
            localMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider()
            Text("Контекстный ИИ", style = MaterialTheme.typography.titleMedium)
            Text("Сервер Amauta получит фрагменты книг и статей и передаст их в DeepSeek. При объяснении английского текста из книги добавляется до 700 символов из каждого соседнего абзаца. Запросы оплачиваются с баланса владельца сервера.")
            if (!ai.settings.owner) Text("Дневной лимит действует и для генерации текстов в библиотеке.", style = MaterialTheme.typography.bodySmall)
            Row {
                Checkbox(c.consent, enabled = c.hasKey && !saving, onCheckedChange = { ai.settings.update(c.copy(consent = it, enabled = c.enabled && it)) })
                Text("Согласен передавать фрагменты и оплачивать запросы", Modifier.weight(1f))
            }
            Row {
                Switch(c.enabled, onCheckedChange = { ai.settings.update(c.copy(enabled = it)) }, enabled = !saving && c.consent && c.hasKey)
                Text("Включить ИИ", Modifier.padding(12.dp))
            }
            Text("Режим")
            Row {
                FilterChip(!c.automatic, { ai.settings.update(c.copy(automatic = false)) }, label = { Text("По нажатию") })
                Spacer(Modifier.width(8.dp))
                FilterChip(c.automatic, { ai.settings.update(c.copy(automatic = true)) }, label = { Text("Автоматически") })
            }
            Text("При чтении проверяются незнакомые слова, а при воспроизведении — ещё и ближайшие реплики. При включённой подсветке новых значений проверяются и некоторые знакомые китайские иероглифы с несколькими значениями. Уверенные исправления появляются над текстом. Сомнительные остаются в карточке слова.", style = MaterialTheme.typography.bodySmall)
            Text("Перевод подсказок", style = MaterialTheme.typography.titleSmall)
            Row {
                Switch(c.useIndependent, enabled = c.model == "deepseek-flash",
                    onCheckedChange = { ai.settings.update(c.copy(independentFlash = it)) })
                Text("Независимый перевод Flash", Modifier.padding(12.dp))
            }
            Text("Для английского, испанского и китайского Flash переведёт слово или выражение по контексту. Словарный перевод в этот запрос не входит. У каждого режима свой кэш, поэтому при переключении возможны новые платные запросы.",
                style = MaterialTheme.typography.bodySmall)
            if (c.model != "deepseek-flash") {
                Text("Для независимого перевода сохрани модель deepseek-flash.", style = MaterialTheme.typography.bodySmall)
            }
            if (c.useIndependent) {
                Text("Проверка расхождений", style = MaterialTheme.typography.titleSmall)
                val choices = listOf("Только Flash", "V4 Pro выборочно", "V4 Pro для всех расхождений в пакете")
                val selected = when {
                    c.useSelectivePro -> 1
                    c.useIndependentPro -> 2
                    else -> 0
                }
                Column(Modifier.selectableGroup()) {
                    choices.forEachIndexed { index, label ->
                        Row(Modifier.fillMaxWidth().selectable(
                            selected = selected == index, role = Role.RadioButton,
                            onClick = {
                                if (selected != index) ai.settings.update(c.copy(
                                    independentPro = index != 0, selectivePro = index == 1))
                            }
                        ).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected == index, onClick = null)
                            Text(label, Modifier.padding(start = 12.dp))
                        }
                    }
                }
                Text("V4 Pro получает контекст и оба перевода. Тариф выше, за одно действие или экран отправляется до одного дополнительного платного пакета в пределах дневного лимита. При выборочной проверке Pro получает только отмеченные приложением расхождения, например имена и выражения. Это может сэкономить токены, но часть ошибок останется.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Пропущенные слова можно проверить вручную. После перезапуска автопроверка пропустит их до конца дня. При отключении независимого перевода снова действуют настройки ниже.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Text(if (c.useIndependent) "Проверка по словарю · японский" else "Проверка по словарю",
                style = MaterialTheme.typography.titleSmall)
            Row {
                Switch(c.twoStage, onCheckedChange = { ai.settings.update(c.copy(twoStage = it)) })
                Text("Перепроверять сомнительные переводы при ручном запросе", Modifier.padding(12.dp))
            }
            Text("Перепроверка добавляет до одного платного запроса за проверку, в пределах дневного лимита. В автоматическом режиме она уже включена. Если ИИ оставил сомнительную подсказку без изменений, приложение может перепроверить её один раз, даже если ответ уже сохранён. Неполный ответ на первый запрос может потребовать отдельного платного повтора.", style = MaterialTheme.typography.bodySmall)
            Row {
                Switch(c.hybridReview, enabled = c.canUseHybridReview,
                    onCheckedChange = { ai.settings.update(c.copy(hybridReview = it)) })
                Text("Перепроверять через DeepSeek V4 Pro", Modifier.padding(12.dp))
            }
            Text("Если включить, Flash выполнит первую проверку, а Pro перепроверит спорные ответы в обоих режимах. " +
                "Токены Pro дороже. Дневной лимит ограничивает число запросов. Сумма списаний зависит от объёма текста и тарифа.",
                style = MaterialTheme.typography.bodySmall)
            if (!c.canUseHybridReview) {
                Text("Для V4 Pro выбери модель deepseek-flash и включи перепроверку при ручном запросе.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (appearance.gloss == com.hanreader.app.GlossMode.OFF) {
                TextButton(onClick = { com.hanreader.app.AppearanceStore.update { it.copy(gloss = com.hanreader.app.GlossMode.UNKNOWN) } }) { Text("Показать переводы над незнакомыми словами") }
            }
            Text("Модель DeepSeek")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (name in AiSettings.MODELS) {
                    FilterChip(model == name, { model = name }, label = {
                        Text(if (name == "deepseek-flash") "Flash" else "V4 Pro")
                    })
                }
            }
            if (ai.settings.owner) Text("Владелец · без дневных ограничений Amauta") else OutlinedTextField(limit, { limit = it }, label = { Text("Лимит запросов в день (1–${AiSettings.MAX_LIMIT})") }, singleLine = true)
            TextButton(enabled = model in AiSettings.MODELS && (ai.settings.owner || (limit.toIntOrNull() ?: 0) in 1..AiSettings.MAX_LIMIT),
                onClick = { ai.settings.update(c.copy(model = model, limit = limit.toInt())); localMessage = "Настройки сохранены." }) { Text("Сохранить модель и лимит") }
            Row {
                Switch(c.shareBookInfo, onCheckedChange = { ai.settings.update(c.copy(shareBookInfo = it)) })
                Text("Передавать DeepSeek название и автора книги при проверке переводов и объяснении текста", Modifier.padding(12.dp))
            }
            Row {
                Switch(c.indicators, onCheckedChange = { ai.settings.update(c.copy(indicators = it)) })
                Text("Отмечать исправления точкой", Modifier.padding(12.dp))
            }
            DailyAiUsage(usage, c.limit)
            Text("Счётчик общий для проверки, объяснений и генерации. Он обнуляется в полночь. Один запрос на проверку охватывает до ${AiContext.BATCH} видимых слов.", style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = c.enabled && c.hasKey && c.consent && !busy && !saving,
                onClick = { localMessage = null; action { ai.repository.probe() } }) { Text(if (busy) "Проверяю…" else "Проверить подключение (платный запрос)") }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider()
            TextButton(enabled = !busy && !saving, onClick = { action { ai.repository.clear(false); localMessage = "Кеш проверок очищен. Принятые исправления и отказы сохранены." } }) { Text("Очистить кеш проверок") }
            TextButton(enabled = !busy && !saving, onClick = { confirmClear = true }) { Text("Удалить все результаты ИИ…") }
            HorizontalDivider()
            Text("Журнал неудачных ответов", style = MaterialTheme.typography.titleSmall)
            Text(if (journal.isEmpty()) "Неудачных ответов DeepSeek не было."
                else "Сохранено: ${journal.size}. В каждом — запрос с фрагментом текста и ответ DeepSeek, без ключа. Отправь разработчику, чтобы ошибки можно было исправить.",
                style = MaterialTheme.typography.bodySmall)
            if (journal.isNotEmpty()) Row {
                TextButton(onClick = { showJournal = true }) { Text("Посмотреть") }
                TextButton(onClick = { shareJournal(context, journal) }) { Text("Отправить") }
                TextButton(onClick = { action { withContext(Dispatchers.IO) { ai.repository.journal.clear() }; journal = emptyList() } }) { Text("Удалить") }
            }
            HorizontalDivider()
            Text("Исправления книг сохраняются в резервной копии вместе с книгами. Статьи Википедии и их исправления пока хранятся только на этом устройстве. После восстановления подключи устройство к серверу заново.", style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = !saving, onClick = onClose) { Text("Готово") }
        }
    }
    if (showJournal) AlertDialog(onDismissRequest = { showJournal = false }, title = { Text("Неудачные ответы DeepSeek") },
        text = { Text(journal.joinToString("\n\n========\n\n").take(30_000), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp),
            modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { showJournal = false }) { Text("Закрыть") } })
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Удалить все результаты ИИ?") },
        text = { Text("Удалятся исправления, предложения и отказы. Ручные значения останутся. Повторная проверка потребует запросов.") },
        confirmButton = { TextButton(onClick = { confirmClear = false; action { ai.repository.clear(true); localMessage = "Результаты ИИ удалены." } }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } })
}

@Composable
private fun DailyAiUsage(usage: AiUsage, limit: Int) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("context_ai_usage", android.content.Context.MODE_PRIVATE) }
    var flash by remember { mutableStateOf(prefs.getString("rate_flash", "").orEmpty()) }
    var pro by remember { mutableStateOf(prefs.getString("rate_pro", "").orEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    val estimate = usage.estimate(flash, pro)
    Text("Сегодня на устройстве", style = MaterialTheme.typography.titleMedium)
    if (limit == Int.MAX_VALUE) Text("Запросов ${usage.requests} · без лимита") else Text("Запросов ${usage.requests} из $limit · осталось ${(limit - usage.requests).coerceAtLeast(0)}")
    Text("Токенов ${usage.tokens} · Flash ${usage.flash} · Pro ${usage.pro}")
    if (usage.unclassified > 0) Text("Без указания модели — ${usage.unclassified} токенов.")
    if (usage.unknown > 0) Text("Запросы с неизвестным расходом — ${usage.unknown}.")
    if (estimate != null) {
        val amount = if (estimate < 0.0001) "меньше 0,0001" else String.format(java.util.Locale.getDefault(), "около %.4f", estimate)
        Text("По средним ценам выходит $amount USD", style = MaterialTheme.typography.bodyMedium)
        if (usage.unknown > 0 || usage.unclassified > 0)
            Text("Оценка частичная. Учтены только токены с известной моделью.", style = MaterialTheme.typography.bodySmall)
    }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Скрыть расчёт" else "Оценить стоимость")
    }
    if (expanded) {
        Text("Введи свою среднюю цену за миллион токенов в долларах. Шлюз передаёт только общее число токенов. Средняя цена зависит от длины запросов и ответов, а также от попаданий в кеш. Точную сумму смотри в кабинете DeepSeek.",
            style = MaterialTheme.typography.bodySmall)
        RateInput("Flash", flash) {
            flash = it
            prefs.edit().putString("rate_flash", it).apply()
        }
        RateInput("Pro", pro) {
            pro = it
            prefs.edit().putString("rate_pro", it).apply()
        }
        if (estimate == null && usage.flash + usage.pro > 0)
            Text("Укажи положительную цену для каждой использованной модели.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun RateInput(name: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, { text ->
        if (text.length <= 12 && text.all { it in '0'..'9' || it == '.' || it == ',' } &&
            text.count { it == '.' || it == ',' } <= 1) onChange(text)
    }, label = { Text("$name · USD за 1 млн") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
}

/** The journal as text through the system share sheet (Telegram, mail...). */
private fun shareJournal(context: android.content.Context, entries: List<String>) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_SUBJECT, "${com.hanreader.app.BuildConfig.APP_NAME}: неудачные ответы DeepSeek")
        putExtra(android.content.Intent.EXTRA_EMAIL, arrayOf(com.hanreader.app.DEVELOPER_EMAIL))
        putExtra(android.content.Intent.EXTRA_TEXT, entries.joinToString("\n\n========\n\n").take(200_000))
    }
    runCatching { context.startActivity(android.content.Intent.createChooser(send, "Отправить журнал")
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
