package com.hanreader.app.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.epub.BookFiles
import com.hanreader.app.lang.BookLanguages
import com.hanreader.app.lang.LanguageInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Recognition of a recording that does not depend on any screen: it runs in [MediaTranscribeService]
 * (a foreground service, so Android keeps the app alive with the screen off or another app in front),
 * while the reader goes on reading. Its progress is on disk ([MediaJob]): after the app is closed,
 * killed or restarted it continues from the last recognised piece.
 */
object MediaTranscription {
    private val _state = MutableStateFlow<MediaImportState>(MediaImportState.Idle)
    val state: StateFlow<MediaImportState> = _state.asStateFlow()

    /** One start of the job; its flags belong to it, so a late end of an old run changes nothing. */
    private class Run(val job: Job) {
        /** Set by «Отменить»: the stopped job is deleted instead of kept for «Продолжить». */
        @Volatile var discard = false
        /** Why the system stopped the job, shown instead of the generic message. */
        @Volatile var stopReason: String? = null
    }

    @Volatile private var run: Run? = null

    /** Busy until the run has really ended (a cancelled one still cleans up). */
    val running: Boolean get() = run?.job?.isCompleted == false

    fun job(context: Context) = MediaJob(File(context.applicationContext.noBackupFilesDir, "media-job"))

    fun start(context: Context, uri: Uri, title: String, language: LanguageInfo, reviewText: Boolean = false) {
        if (running) return
        val app = context.applicationContext
        // The player opens the same file later, after restarts: keep the permission to read it.
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        job(app).create(MediaJob.Spec(uri.toString(), title, language.tag, language.sentenceEnd, reviewText))
        _state.value = MediaImportState.Working("Готовлю запись…", null, title)
        MediaTranscribeService.start(app)
    }

    /** Goes on with a stopped job: only the pieces not recognised yet are sent. */
    fun resume(context: Context, skipReview: Boolean = false) {
        val app = context.applicationContext
        val j = job(app)
        if (running || !j.exists) return
        val reviewing = j.canSkipReview()
        if (skipReview) {
            if (!reviewing) return
            j.skipReview()
        }
        j.clearFailure()
        val stage = when {
            skipReview -> "Собираю текст…"
            reviewing -> "Продолжаю проверку текста…"
            else -> "Продолжаю распознавание…"
        }
        _state.value = MediaImportState.Working(stage, null, j.spec()?.title.orEmpty())
        MediaTranscribeService.start(app)
    }

    /**
     * When the app opens. A job cut off by the system (the app was killed, the language switched)
     * goes on by itself; one stopped by an error waits for «Продолжить».
     */
    fun restore(context: Context) {
        val app = context.applicationContext
        val j = job(app)
        if (running || !j.exists || _state.value is MediaImportState.Working) return
        val failure = j.failure()
        if (failure == null) runCatching { resume(app) }
        else _state.value = MediaImportState.Failed(failure, true, j.spec()?.title.orEmpty(), j.canSkipReview())
    }

    /** «Отменить» / «Удалить»: stops and forgets the job and its recognised pieces. */
    fun cancel(context: Context) {
        val r = run
        if (r != null && !r.job.isCompleted) {
            r.discard = true
            r.job.cancel()
            _state.value = MediaImportState.Working("Останавливаю…", null, (_state.value as? MediaImportState.Working)?.title.orEmpty())
        } else {
            job(context).delete()
            _state.value = MediaImportState.Idle
        }
    }

    /** Closes the message of a finished job. */
    fun clear() {
        if (!running && _state.value !is MediaImportState.Working) _state.value = MediaImportState.Idle
    }

    /** The system ends the service: keep the pieces, say why, wait for «Продолжить». */
    internal fun interrupt(context: Context, reason: String) {
        val r = run ?: return
        if (r.job.isCompleted || r.discard) return
        r.stopReason = reason
        val j = job(context)
        j.markFailed(reason)
        r.job.cancel()
        _state.value = MediaImportState.Failed(reason, j.exists, (_state.value as? MediaImportState.Working)?.title.orEmpty(), j.canSkipReview())
    }

    /**
     * The service could not run the job (Android refused a background start, the job is unreadable):
     * no endless «Распознаю…». The job stays on disk unmarked, so the next opening of the app goes on.
     */
    internal fun notStarted(context: Context, message: String) {
        if (running) return
        val j = job(context)
        val spec = j.spec()
        if (spec == null) { j.delete(); _state.value = MediaImportState.Idle; return }
        _state.value = MediaImportState.Failed(j.failure() ?: message, true, spec.title, j.canSkipReview())
    }

    /** Starts the saved job in [scope] unless it is running already; false: nothing to run. */
    internal fun launch(context: Context, scope: CoroutineScope, onFinish: (MediaImportState) -> Unit): Boolean {
        if (running) return true
        val app = context.applicationContext
        val j = job(app)
        val spec = j.spec()
        // A job stopped by an error goes on only after «Продолжить» (which clears the error).
        if (spec == null || j.failure() != null) return false
        var shown = -1
        val report: (MediaImportState.Working) -> Unit = { w ->
            val percent = w.progress?.let { (it * 100).toInt() } ?: -1
            if (percent != shown || (_state.value as? MediaImportState.Working)?.stage != w.stage) {
                shown = percent
                _state.value = w.copy(title = spec.title)
            }
        }
        lateinit var self: Run
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val result = try {
                perform(app, j, spec, report)
            } catch (e: CancellationException) {
                if (self.discard) { j.delete(); MediaImportState.Idle }
                else MediaImportState.Failed(self.stopReason ?: "Обработка записи прервана. Готовые части сохранены.",
                    j.exists, spec.title, j.canSkipReview())
            } catch (e: AiFailure) {
                ended(j, e.userMessage, spec.title)
            } catch (e: com.hanreader.app.epub.EpubException) {
                ended(j, e.message ?: "Не удалось сохранить текст записи.", spec.title)
            } catch (e: Exception) {
                ended(j, "Не удалось распознать запись.", spec.title)
            }
            if (run === self) {
                _state.value = result
                onFinish(result)
            }
        }
        self = Run(job)
        run = self
        job.start()
        return true
    }

    /** An error: kept for «Продолжить» once the sound is decoded (the error is the network, the key, the balance), else dropped. */
    private fun ended(j: MediaJob, message: String, title: String): MediaImportState.Failed {
        val canResume = j.layout() != null
        if (canResume) j.markFailed(message) else j.delete()
        return MediaImportState.Failed(message, canResume, title, canResume && j.canSkipReview())
    }

    private suspend fun perform(app: Context, j: MediaJob, spec: MediaJob.Spec, report: (MediaImportState.Working) -> Unit): MediaImportState.Done {
        val importer = MediaImporter(app, online = { awaitOnline(app, report) })
        val result = withContext(Dispatchers.IO) { importer.run(j, report) }
        val id = withContext(Dispatchers.IO + NonCancellable) { saveBook(app, result.book).also { j.delete() } }
        return MediaImportState.Done(id, (result.book.durationMs / 60_000).toInt(), result.costUsd, spec.title, spec.language)
    }

    /** The transcript as a book of the library of its language. */
    private suspend fun saveBook(app: Context, book: MediaBook): Long {
        val dir = File(app.filesDir, "books").apply { mkdirs() }
        val name = MediaBook.newFileName()
        val file = File(dir, name)
        book.write(file)
        try {
            val chapters = BookFiles.open(file).use { it.chapters.size }
            val id = LexiconDatabase.get(app).bookDao().insert(
                BookEntity(title = book.title, author = "MAI-Transcribe", fileName = name, chapterCount = chapters))
            BookLanguages.set(app, id, book.language)
            return id
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    /** Waits up to half an hour for a network with internet; false: still none. */
    private suspend fun awaitOnline(app: Context, report: (MediaImportState.Working) -> Unit): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        fun online() = runCatching {
            cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(true)
        if (online()) return true
        report(MediaImportState.Working("Нет интернета — жду связь. Готовые части сохранены.", null))
        val deadline = System.currentTimeMillis() + 30 * 60_000L
        while (!online()) {
            if (System.currentTimeMillis() > deadline) return false
            delay(3_000)
        }
        return true
    }
}

/**
 * Keeps recognition going with the screen off or the reader in another app: a foreground service
 * with a progress notification, a partial wake lock (the processor) and a Wi-Fi lock (the network
 * does not sleep during a long upload).
 */
class MediaTranscribeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            MediaTranscription.cancel(this)
            if (!MediaTranscription.running) finish(null)
            return START_NOT_STICKY
        }
        try {
            val n = progressNotification(MediaTranscription.state.value)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(PROGRESS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(PROGRESS_ID, n)
        } catch (e: Exception) {
            // Restarted by the system while the app is in the background, where Android 12+ forbids
            // a foreground start: the job stays on disk and goes on when the app is opened.
            MediaTranscription.notStarted(this, "Распознавание прервано. Готовые части сохранены.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!MediaTranscription.launch(this, scope) { finish(it) }) {
            MediaTranscription.notStarted(this, "Не удалось продолжить распознавание.")
            finish(null)
            return START_NOT_STICKY
        }
        acquireLocks()
        if (!watching) {
            watching = true
            scope.launch {
                MediaTranscription.state.collect { s ->
                    if (s is MediaImportState.Working && MediaTranscription.running) {
                        runCatching { getSystemService(NotificationManager::class.java)?.notify(PROGRESS_ID, progressNotification(s)) }
                        delay(1_000)
                    }
                }
            }
        }
        // Killed with the app: Android may start the service again, and the saved job goes on.
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 limits data transfers in the background to six hours a day.
        MediaTranscription.interrupt(this, "Android остановил долгую фоновую работу. Готовые части сохранены — нажми «Продолжить».")
        // Android wants the service out of the foreground within seconds, not when the work has wound down.
        finish(null)
    }

    override fun onDestroy() {
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    private fun finish(result: MediaImportState?) {
        releaseLocks()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        result?.let { r -> runCatching { resultNotification(r)?.let { getSystemService(NotificationManager::class.java)?.notify(RESULT_ID, it) } } }
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "amauta:transcribe")?.apply { setReferenceCounted(false) }
        // Released at the end; the time limit only guards against a lost release.
        wakeLock?.acquire(6 * 3_600_000L)
        if (wifiLock == null) wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "amauta:transcribe")?.apply { setReferenceCounted(false) }
        runCatching { wifiLock?.acquire() }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun openApp(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun progressNotification(s: MediaImportState): Notification {
        channels(this)
        val w = s as? MediaImportState.Working
        val cancel = PendingIntent.getService(this, 1, Intent(this, MediaTranscribeService::class.java).setAction(CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, PROGRESS_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(w?.title?.ifBlank { null } ?: "Обработка записи")
            .setContentText(w?.stage ?: "Готовлю запись…")
            .setProgress(100, ((w?.progress ?: 0f) * 100).toInt(), w?.progress == null)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Отменить", cancel).build())
            .build()
    }

    private fun resultNotification(s: MediaImportState): Notification? {
        val (title, text) = when (s) {
            is MediaImportState.Done -> "Текст готов: ${s.title}" to "Запись ${s.minutes} мин стала книгой. Нажми, чтобы открыть библиотеку."
            is MediaImportState.Failed -> (if (s.canSkipReview) "Проверка текста остановлена" else "Распознавание остановлено") to s.message
            else -> return null
        }
        return Notification.Builder(this, RESULT_CHANNEL)
            .setSmallIcon(if (s is MediaImportState.Done) android.R.drawable.stat_sys_upload_done else android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
    }

    companion object {
        private const val CANCEL = "com.hanreader.app.transcribe.CANCEL"
        private const val PROGRESS_CHANNEL = "transcribe"
        private const val RESULT_CHANNEL = "transcribe-result"
        private const val PROGRESS_ID = 4101
        private const val RESULT_ID = 4102

        fun start(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(RESULT_ID)
            try {
                context.startForegroundService(Intent(context, MediaTranscribeService::class.java))
            } catch (e: Exception) {
                MediaTranscription.notStarted(context, "Android не дал запустить распознавание в фоне. Нажми «Продолжить».")
            }
        }

        private fun channels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(PROGRESS_CHANNEL) == null) manager.createNotificationChannel(
                NotificationChannel(PROGRESS_CHANNEL, "Распознавание записи", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            if (manager.getNotificationChannel(RESULT_CHANNEL) == null) manager.createNotificationChannel(
                NotificationChannel(RESULT_CHANNEL, "Распознавание готово", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
