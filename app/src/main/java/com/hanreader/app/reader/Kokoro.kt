package com.hanreader.app.reader

import android.content.Context
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.ai.AmautaDevice
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.json.JSONObject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object Kokoro {
    private val catalogue = mapOf(
        Languages.CHINESE to "zf_xiaobei zf_xiaoni zf_xiaoxiao zf_xiaoyi zm_yunjian zm_yunxi zm_yunxia zm_yunyang".split(" "),
        Languages.ENGLISH to "af_alloy af_aoede af_bella af_heart af_jessica af_kore af_nicole af_nova af_river af_sarah af_sky am_adam am_echo am_eric am_fenrir am_liam am_michael am_onyx am_puck am_santa bf_alice bf_emma bf_isabella bf_lily bm_daniel bm_fable bm_george bm_lewis".split(" "),
        Languages.SPANISH to "ef_dora em_alex em_santa".split(" "),
        Languages.JAPANESE to "jf_alpha jf_gongitsune jf_nezumi jf_tebukuro jm_kumo".split(" "),
    )
    fun voicesFor(language: LanguageInfo) = catalogue[language].orEmpty()
    fun sample(language: LanguageInfo) = when (language) {
        Languages.ENGLISH -> "Night fell, and I heard soft footsteps outside the window."
        Languages.SPANISH -> "Al caer la noche, oí pasos suaves junto a la ventana."
        Languages.JAPANESE -> "夜が深まり、窓の外で足音がした。"
        else -> "夜色渐深，窗外传来了轻轻的脚步声。"
    }
    fun supports(language: LanguageInfo, text: String): Boolean {
        if (text.length !in 1..180 || text.none { it.isLetterOrDigit() }) return false
        return text.filter { it.isLetter() }.all {
            when (language) {
                Languages.CHINESE -> it in '一'..'鿿'
                Languages.JAPANESE -> it in '一'..'鿿' || it in 'ぁ'..'ヿ' || it == '々'
                Languages.ENGLISH, Languages.SPANISH -> Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN
                else -> false
            }
        }
    }
    /** Preserve original UTF-16 offsets for seeking and highlighting in long sentences. */
    fun parts(sentence: Spoken): List<Spoken> {
        if (sentence.text.length <= 180) return listOf(sentence)
        val text = sentence.text
        val result = mutableListOf<Spoken>()
        var from = 0
        while (from < text.length) {
            var end = minOf(text.length, from + 180)
            if (end < text.length) {
                end = (end downTo from + 90).firstOrNull {
                    text[it - 1].isWhitespace() || text[it - 1] in "，、。；,;:!?"
                } ?: if (text[end - 1].isHighSurrogate()) end - 1 else end
            }
            result.add(sentence.copy(start = sentence.start + from, end = sentence.start + end,
                text = text.substring(from, end)))
            from = end
        }
        return result
    }

    private fun settings(context: Context) = context.getSharedPreferences("kokoro", Context.MODE_PRIVATE)
    internal fun key(language: LanguageInfo) = if (language == Languages.CHINESE) "voice" else "voice.${language.tag}"
    enum class Mode(val label: String) { ANDROID("Android"), STRICT("Kokoro"), AUTO("Авто") }
    data class Choice(val mode: Mode, val voice: String?)

    fun choice(context: Context, language: LanguageInfo): Choice {
        val prefs = settings(context)
        val key = key(language)
        val voice = prefs.getString(key, null)?.takeIf { it in voicesFor(language) }
        // Existing installations only saved a voice. Never opt them into fallback.
        val mode = when {
            voice == null -> Mode.ANDROID
            else -> Mode.entries.find { it.name == prefs.getString("mode.$key", null) } ?: Mode.STRICT
        }
        return Choice(mode, voice)
    }

    fun configure(context: Context, language: LanguageInfo, choice: Choice) {
        require(choice.mode == Mode.ANDROID || choice.voice in voicesFor(language) && AmautaDevice.paired(context))
        val key = key(language)
        settings(context).edit().putString(key, choice.voice).putString("mode.$key", choice.mode.name).apply()
    }

    class Failure(val reason: String, val retry: Boolean = false) : Exception(reason)

    fun httpError(code: Int) = when (code) {
        401, 403 -> Failure("доступ отклонён ($code). Подключи устройство заново")
        400, 413, 422 -> Failure("сервер отклонил голос или текст ($code)")
        429 -> Failure("очередь заполнена или достигнут лимит ($code). Проверь расход в кабинете", true)
        502 -> Failure("сервер Amauta не получил звук от Kokoro ($code)", true)
        503 -> Failure("сервер занят ($code). Повтори чуть позже", true)
        504 -> Failure("сервер не успел обработать фразу ($code)", true)
        else -> Failure("ошибка сервера HTTP $code", code in 500..599)
    }

    fun failure(e: Exception) = when (e) {
        is Failure -> e
        is java.net.SocketTimeoutException -> Failure("истекло время ожидания", true)
        is java.net.UnknownHostException -> Failure("адрес сервера недоступен. Проверь сеть", true)
        is java.net.ConnectException -> Failure("нет связи с сервером Amauta. Проверь сеть", true)
        is javax.net.ssl.SSLException -> Failure("ошибка защищённого соединения")
        is java.io.IOException -> Failure("соединение с сервером прервано", true)
        else -> Failure("не удалось получить аудио")
    }

    // The gateway has a single speech slot. Preview, seek and prefetch share it.
    private val slot = Mutex()
    private fun folder(context: Context) = File(context.cacheDir, "kokoro-v1")

    suspend fun clearCache(context: Context): Boolean = slot.withLock {
        val dir = folder(context)
        !dir.exists() || dir.listFiles()?.map { it.delete() }?.all { it } == true
    }

    // The trainer may inspect a clip that was just played, never start another synthesis.
    private fun clipFile(folder: File, voice: String, text: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest("$voice|$text".toByteArray())
        return File(folder, hash.joinToString("") { "%02x".format(it) })
    }

    // Writers publish by atomic rename. Reading an already complete local
    // clip must not wait for unrelated synthesis or a slow, cancelled request.
    private fun readClip(file: File): ByteArray? {
        if (file.length() !in 45L..5_000_000L) return null
        return runCatching { file.readBytes() }.getOrNull()?.takeIf(::validAudio)
    }

    fun cachedClip(context: Context, voice: String, text: String): ByteArray? =
        readClip(clipFile(folder(context), voice, text.trim()))

    // A local cache is keyed by voice and exact input, never by a public URL or book title.
    suspend fun audio(context: Context, voice: String, text: String, live: () -> Boolean): ByteArray {
        check(live())
        require(catalogue.values.any { voice in it })
        val folder = folder(context).apply { mkdirs() }
        val file = clipFile(folder, voice, text)
        fun hit(): ByteArray? = readClip(file)?.also {
            check(live())
            file.setLastModified(System.currentTimeMillis())
        }
        hit()?.let { return it }
        return slot.withLock {
            check(live())
            // Another request may have filled the cache while this one waited.
            hit() ?: synthesize(context, voice, text, file, folder, live)
        }
    }

    private suspend fun synthesize(context: Context, voice: String, text: String,
                                   file: File, folder: File, live: () -> Boolean): ByteArray {
        val token = AmautaDevice.token(context) ?: throw Failure("подключи устройство к серверу Amauta")
        check(live())
        val connection = URL(AmautaDevice.BASE + "/speech").openConnection() as HttpURLConnection
        connection.setRequestProperty("Authorization", "Bearer $token")
        val payload = JSONObject().put("voice", voice).put("text", text).toString().toByteArray()
        val bytes = download(connection, payload, live)
        if (live()) runCatching {
            val tmp = File.createTempFile("download-", ".tmp", folder)
            try { tmp.writeBytes(bytes); tmp.renameTo(file) } finally { tmp.delete() }
            var used = 0L
            folder.listFiles()?.filter { it.name.length == 64 }?.sortedByDescending { it.lastModified() }?.forEach {
                used += it.length()
                if (used > 64L * 1024 * 1024) it.delete()
            }
        }
        return bytes
    }

    internal suspend fun download(connection: HttpURLConnection, payload: ByteArray,
                                  live: () -> Boolean): ByteArray = withContext(Dispatchers.IO) {
        // A blocking responseCode/read doesn't observe Job cancellation. Close the socket
        // from another IO thread so the next card can acquire the single gateway slot.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { runCatching { connection.disconnect() } }
        }
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 6000
            connection.readTimeout = 85000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(payload.size)
            fun checkActive() {
                ensureActive()
                check(live())
            }
            checkActive()
            connection.outputStream.use {
                checkActive()
                it.write(payload)
            }
            checkActive()
            val code = connection.responseCode
            if (code != 200) throw httpError(code)
            checkActive()
            if (connection.contentType?.startsWith("audio/wav") != true) throw Failure("сервер не вернул WAV")
            val out = java.io.ByteArrayOutputStream()
            checkActive()
            connection.inputStream.use { input ->
                val buf = ByteArray(16384)
                while (true) {
                    checkActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    check(out.size() + n <= 5000000)
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray().also {
                if (!validAudio(it)) throw Failure("повреждённая аудиозапись")
            }
        } catch (e: Exception) {
            ensureActive() // A cancelled socket must not trigger a retry or Android fallback.
            throw e
        } finally { closer.cancel() }
    }

    // The gateway writes a canonical 44-byte header and 16-bit mono PCM.
    // A truncated or entirely silent file must not keep "playing" from cache.
    internal fun validAudio(bytes: ByteArray): Boolean {
        if (bytes.size !in 46..5_000_000 || bytes.size % 2 != 0) return false
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val rate = data.getInt(24)
        if ((rate != 16000 && rate != 24000) || data.getInt(28) != rate * 2 || data.getShort(32).toInt() != 2) return false
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || data.getInt(4) != bytes.size - 8 ||
            String(bytes, 8, 8, Charsets.US_ASCII) != "WAVEfmt " || data.getInt(16) != 16 ||
            data.getShort(20).toInt() != 1 || data.getShort(22).toInt() != 1 ||
            data.getShort(34).toInt() != 16 || String(bytes, 36, 4, Charsets.US_ASCII) != "data" ||
            data.getInt(40) != bytes.size - 44) return false
        return (44 until bytes.size).any { bytes[it].toInt() != 0 }
    }
}
