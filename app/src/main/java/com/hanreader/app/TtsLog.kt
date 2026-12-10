package com.hanreader.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A journal of speech events (the voice engine, recordings, the player, audio focus, the screen),
 * kept on the phone so a hang can be traced after the fact, even if the app was closed since.
 * Sentences appear only as their first characters; nothing leaves the phone unless the reader sends it.
 */
object TtsLog {
    internal const val MAX_LINES = 5000
    private const val FILE_NAME = "tts-log.txt"
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    @Volatile private var file: File? = null
    private var io: ExecutorService? = null
    private var appended = 0
    private val time = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT) }

    fun install(context: Context) = install(File(context.applicationContext.filesDir, FILE_NAME))

    internal fun install(target: File) {
        val executor = synchronized(lock) {
            lines.clear()
            appended = 0
            file = target
            io ?: Executors.newSingleThreadExecutor { Thread(it, "tts-log").apply { isDaemon = true } }.also { io = it }
        }
        executor.execute {
            val saved = runCatching { if (target.exists()) target.readLines().takeLast(MAX_LINES) else emptyList() }.getOrDefault(emptyList())
            synchronized(lock) {
                if (file !== target) return@synchronized
                saved.asReversed().forEach { lines.addFirst(it) }
                while (lines.size > MAX_LINES) lines.removeFirst()
            }
        }
    }

    /** One event; [tag] says where it comes from (RA: reading aloud, SPK: cards, FOCUS, SCREEN...). */
    fun add(tag: String, event: String) {
        val line = "${time.get()!!.format(Date())} [$tag] ${event.replace('\n', ' ')}"
        val target: File
        val executor: ExecutorService
        val rewrite: List<String>?
        synchronized(lock) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
            target = file ?: return
            executor = io ?: return
            appended++
            // The file is cut back to the last lines now and then, so it does not grow without end.
            rewrite = if (appended >= MAX_LINES / 2) { appended = 0; lines.toList() } else null
        }
        executor.execute {
            runCatching {
                if (rewrite != null) target.writeText(rewrite.joinToString("\n", postfix = "\n"))
                else target.appendText(line + "\n")
            }
        }
    }

    /** The first characters of a sentence: enough to recognise it, not the book's text. */
    fun snippet(text: String?): String {
        text ?: return "∅"
        val cut = text.take(12)
        return "«$cut${if (text.length > cut.length) "…" else ""}» (${text.length})"
    }

    fun lines(): List<String> = synchronized(lock) { lines.toList() }

    /** Waits until the file has every line added so far. */
    internal fun awaitWrites() {
        synchronized(lock) { io }?.submit {}?.get()
    }

    /** The journal with the phone's speech setup, for sending. */
    fun text(context: Context): String {
        val app = context.applicationContext
        val version = runCatching {
            val p = app.packageManager.getPackageInfo(app.packageName, 0)
            "${p.versionName} (${if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()})"
        }.getOrDefault("?")
        val engine = runCatching {
            android.provider.Settings.Secure.getString(app.contentResolver, "tts_default_synth")
        }.getOrNull()
        val engineVersion = engine?.let { runCatching { app.packageManager.getPackageInfo(it, 0).versionName }.getOrNull() }
        val power = app.getSystemService(PowerManager::class.java)
        val header = buildString {
            append("${BuildConfig.APP_NAME} $version\n")
            append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n")
            append("Движок озвучки по умолчанию: ${engine ?: "?"} ${engineVersion.orEmpty()}\n")
            append("Скорость по умолчанию: ${runCatching { android.provider.Settings.Secure.getInt(app.contentResolver, "tts_default_rate") }.getOrNull() ?: "?"}\n")
            append("Без ограничений батареи: ${runCatching { power?.isIgnoringBatteryOptimizations(app.packageName) }.getOrNull() ?: "?"}, ")
            append("энергосбережение: ${power?.isPowerSaveMode ?: "?"}\n")
            append("Предел длины фразы: ${TextToSpeech.getMaxSpeechInputLength()}\n")
            append("Записано: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())}\n\n")
        }
        return header + lines().joinToString("\n")
    }

    fun clear() {
        val target: File?
        val executor: ExecutorService?
        synchronized(lock) {
            lines.clear()
            appended = 0
            target = file
            executor = io
        }
        executor?.execute { runCatching { target?.delete() } }
    }

    /** Names of [TextToSpeech] error codes, as the engine reports them. */
    fun errorName(code: Int): String = when (code) {
        TextToSpeech.ERROR_SYNTHESIS -> "ERROR_SYNTHESIS"
        TextToSpeech.ERROR_SERVICE -> "ERROR_SERVICE"
        TextToSpeech.ERROR_OUTPUT -> "ERROR_OUTPUT"
        TextToSpeech.ERROR_NETWORK -> "ERROR_NETWORK"
        TextToSpeech.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        TextToSpeech.ERROR_INVALID_REQUEST -> "ERROR_INVALID_REQUEST"
        TextToSpeech.ERROR_NOT_INSTALLED_YET -> "ERROR_NOT_INSTALLED_YET"
        TextToSpeech.ERROR -> "ERROR"
        else -> "код $code"
    }

    /** The voice the engine uses now: name, locale, whether it needs the network. */
    fun voice(engine: TextToSpeech?): String = runCatching {
        val v = engine?.voice ?: return "голос ∅"
        "голос ${v.name} ${v.locale.toLanguageTag()} сеть=${v.isNetworkConnectionRequired} " +
            "установлен=${TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty()}"
    }.getOrElse { "голос ? (${it.javaClass.simpleName})" }

    internal fun environment(context: Context): String {
        val network = runCatching {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val active = manager?.activeNetwork ?: return@runCatching "сеть=∅"
            val caps = manager.getNetworkCapabilities(active) ?: return@runCatching "сеть=?"
            val types = listOf(NetworkCapabilities.TRANSPORT_WIFI to "Wi-Fi",
                NetworkCapabilities.TRANSPORT_CELLULAR to "мобильная", NetworkCapabilities.TRANSPORT_VPN to "VPN",
                NetworkCapabilities.TRANSPORT_ETHERNET to "Ethernet")
            val transport = types.filter { caps.hasTransport(it.first) }.joinToString("+") { it.second }.ifEmpty { "другая" }
            "сеть=$transport интернет=${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)} " +
                "проверенаAndroid=${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)}"
        }.getOrDefault("сеть=?")
        val powerState = runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            "энергосбережение=${power?.isPowerSaveMode} экранВключён=${power?.isInteractive} " +
                "ограниченияБатареиОтключены=${power?.isIgnoringBatteryOptimizations(context.packageName)}"
        }.getOrDefault("питание=?")
        return "$network $powerState"
    }
}
