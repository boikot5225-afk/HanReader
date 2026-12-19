package com.hanreader.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun CloudSection(vm: LexiconViewModel, enabled: Boolean, onBusy: (Boolean) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(busy) { onBusy(busy); onDispose { onBusy(false) } }
    var auto by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Long?>(null) }
    var status by remember { mutableStateOf(app.getSharedPreferences("cloud48",0).getString("status","").orEmpty()) }
    var count by remember { mutableIntStateOf(4) }
    val ready = enabled && !busy
    fun run(action: suspend (CloudSync) -> String) {
        busy = true
        status = "Подключение…"
        scope.launch {
            try {
                val cloud = withContext(Dispatchers.IO) { CloudSync(app) }
                val msg = withContext(Dispatchers.IO) { action(cloud) }
                auto = cloud.automatic
                info = withContext(Dispatchers.IO) { cloud.history() }
                status = msg
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                status = if (e is IllegalStateException) e.message.orEmpty() else "Проверь сеть, архив и свободное место."
            } finally { busy = false }
        }
    }
    Overline("Облако Amauta")
    Text("Вход и код подключения — в кабинете. Введи код в настройках Amauta. Без подключения всё хранится на телефоне.",
        style=MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://amauta.saintjust.space/admin"))) }
            .onFailure { status = "Открой amauta.saintjust.space/admin в браузере." }
    }) { Text("Личный кабинет") }
    OutlinedButton(enabled=ready,onClick={ run { "Список обновлён" } }) { Text("Проверить облачные копии") }
    if (status.isNotEmpty()) Text(status,style=MaterialTheme.typography.bodySmall)
    val prefs = app.getSharedPreferences("cloud48",0)
    if (auto || prefs.contains("auto")) TextButton(enabled=ready,onClick={
        app.getSystemService(android.app.job.JobScheduler::class.java).cancel(48001)
        prefs.edit().remove("auto").apply()
        auto = false
        status = "Автокопирование выключено"
    }) { Text("Отключить автокопирование") }
    info?.let { remote ->
        val rev = remote.getLong("revision")
        Text("Профиль №" + remote.getLong("profile") + " · " + remote.getString("role") +
            " · " + remote.getLong("storage")/1048576 + " МБ в облаке")
        Text("На сервер уйдут книги, карточки с картинками, история, настройки чтения, прогресс и записи из резервной копии. Срок хранения предыдущих версий — 30 дней.",
            style=MaterialTheme.typography.bodySmall)
        if (remote.optBoolean("requested")) Text("Запрошена свежая копия")
        OutlinedButton(enabled=ready,onClick={ confirm = 0L }) { Text("Сохранить телефон в облако") }
        if (!auto) TextButton(enabled=ready,onClick={ confirm = -1L }) { Text("Включить копирование каждые 6 ч") }
        if (!auto && rev>0) TextButton(enabled=ready,onClick={ confirm = -2L }) { Text("Двусторонняя синхронизация") }
        val versions = remote.getJSONArray("versions")
        repeat(minOf(count,versions.length())) { index ->
            val v = versions.getJSONObject(index)
            val id = v.getLong("version")
            TextButton(enabled=ready,onClick={ confirm = id }) {
                Text("Восстановить №$id · " + DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
                    .format(Date(v.getLong("time")*1000)) + " · устройство №" + v.getLong("device"))
            }
        }
        if (count < versions.length()) TextButton(onClick={ count += 8 }) { Text("Более ранние копии") }
        confirm?.let { id ->
            AlertDialog(onDismissRequest={ confirm=null },
                title={ Text(when { id>0 -> "Заменить данные телефона?"; id<0 -> "Фоновые копии?"; else -> "Создать версию №${rev+1}?" }) },
                text={ Text(when {
                    id>0 -> "Облачная версия №$id заменит местную библиотеку, карточки, настройки чтения и прогресс. Сначала сохрани несинхронизированные изменения в файл. Фоновые копии отключатся."
                    id == -2L -> "Каждые 6 часов при подходящих условиях Android отправит изменения или заменит библиотеку новой версией из облака. Замена возможна только в фоновом процессе до открытия читалки, если телефон полностью совпадает с предыдущей копией. При конфликте потребуется твой выбор."
                    id<0 -> "Android будет отправлять изменения при достаточном заряде в безлимитной сети. Если есть новая версия с другого устройства, отправка приостановится."
                    else -> "Данные телефона станут последней версией профиля №" + remote.getLong("profile") + ". Версии не объединяются."
                }) },
                confirmButton={ TextButton(onClick={
                    confirm=null
                    if (id<=0) run { cloud ->
                        check(cloud.history().getLong("profile")==remote.getLong("profile")) { "Профиль сменился. Обнови список." }
                        if (id<0) {
                            check(cloud.revision==rev) { "Сначала выбери копию или сохрани телефон в облако." }
                            cloud.schedule(true, id == -2L)
                            if (id == -2L) "Двусторонняя синхронизация включена" else "Автокопирование включено"
                        } else "Сохранена версия №" + cloud.push(rev)
                    } else {
                        busy=true
                        status="Загрузка и проверка…"
                        scope.launch {
                            var pending: Backup? = null
                            try {
                                val (client,backup) = withContext(Dispatchers.IO) {
                                    val c = CloudSync(app)
                                    check(c.history().getLong("profile")==remote.getLong("profile"))
                                    c.schedule(false)
                                    c to c.fetch(id).also { pending = it }
                                }
                                auto=false
                                pending = null // view model takes ownership, even if this screen closes
                                vm.restoreBackup(backup) { result ->
                                    busy=false
                                    status=result.fold({
                                        client.record(id)
                                        "Восстановлена версия №$id"
                                    },{ "Ошибка восстановления. Проверь файл и свободное место." })
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { busy=false; auto=false; status="Не удалось проверить копию. Обнови список." }
                            finally { pending?.let(vm::discardBackup) }
                        }
                    }
                }) { Text("Подтвердить") } },
                dismissButton={ TextButton(onClick={ confirm=null }) { Text("Отмена") } })
        }
    }
}
