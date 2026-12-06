package com.hanreader.app.media

import android.content.Context
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.AiKeyVault
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Text of one piece of audio with its words placed in time (seconds from the start of the piece). */
data class Recognized(val text: String, val words: List<TimedWord>, val seconds: Double?, val cost: Double?)

/** A failure worth trying again by itself: no network, a timeout, a busy or broken server. */
class TransientFailure(message: String) : AiFailure(message)

/** Speech to text through OpenRouter: Microsoft MAI-Transcribe. Its own key, apart from DeepSeek's. */
class OpenRouterTranscriber(private val endpoint: String = ENDPOINT) {

    /** Cancelling drops the connection at once (a blocked socket read ignores thread interrupts). */
    suspend fun transcribe(key: String, audio: ByteArray, format: String, language: String?): Recognized =
        suspendCancellableCoroutine { cont ->
            val connection = URL(endpoint).openConnection() as HttpsURLConnection
            cont.invokeOnCancellation { runCatching { connection.disconnect() } }
            executor.execute {
                if (!cont.isActive) return@execute
                try {
                    val r = request(connection, key, audio, format, language)
                    if (cont.isActive) cont.resume(r)
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        }

    private fun request(connection: HttpsURLConnection, key: String, audio: ByteArray, format: String, language: String?): Recognized {
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 300_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("X-Title", "Amauta Reader")
            val body = JSONObject().put("model", MODEL)
                .put("input_audio", JSONObject().put("data", android.util.Base64.encodeToString(audio, android.util.Base64.NO_WRAP)).put("format", format))
                .put("response_format", "verbose_json")
                .put("timestamp_granularities", JSONArray().put("word").put("segment"))
            if (!language.isNullOrBlank()) body.put("language", language)
            val payload = body.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            if (status != 200) {
                val reason = errorReason(connection.errorStream)
                val text = when (status) {
                    401 -> "Неверный ключ OpenRouter. Замени его в окне распознавания."
                    402 -> "Недостаточно средств на балансе OpenRouter."
                    403 -> "OpenRouter запретил запрос (HTTP 403). Обычно это регион, недоступный для модели (попробуй VPN другой страны), или исчерпанный лимит ключа."
                    413 -> "Кусок записи слишком большой для OpenRouter."
                    429 -> "Лимит запросов OpenRouter. Попробуй позже."
                    400, 404, 422 -> "OpenRouter отклонил запрос (HTTP $status). Возможно, формат записи не подходит."
                    else -> "OpenRouter временно недоступен (HTTP $status)."
                }
                val message = if (reason == null) text else "$text\n\nОтвет сервера: $reason"
                throw if (status == 408 || status == 429 || status >= 500) TransientFailure(message) else AiFailure(message)
            }
            val bytes = connection.inputStream.use { com.hanreader.app.epub.BookLimits.read(it, 16L * 1024 * 1024, "Ответ") }
            return parse(String(bytes, Charsets.UTF_8))
        } catch (e: AiFailure) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            throw TransientFailure("OpenRouter не ответил вовремя.")
        } catch (e: java.io.IOException) {
            throw TransientFailure("Нет связи с OpenRouter. Проверь интернет.")
        } finally { connection.disconnect() }
    }

    private fun errorReason(stream: java.io.InputStream?): String? = try {
        val raw = stream?.use { String(com.hanreader.app.epub.BookLimits.read(it, 64L * 1024, "Ответ"), Charsets.UTF_8) }
        if (raw.isNullOrBlank()) null else reasonOf(raw)
    } catch (_: Exception) { null }

    companion object {
        private val executor = Executors.newCachedThreadPool { r -> Thread(r, "transcribe-network").apply { isDaemon = true } }

        /** The human part of an OpenRouter error body, shortened for a dialog. */
        fun reasonOf(raw: String): String {
            val error = runCatching { JSONObject(raw).optJSONObject("error") }.getOrNull()
            val message = error?.optString("message").orEmpty()
            val provider = error?.optJSONObject("metadata")?.optString("raw").orEmpty()
            val text = listOf(message, provider).filter { it.isNotBlank() }.distinct().joinToString(" — ").ifBlank { raw }
            return text.trim().take(300)
        }

        const val ENDPOINT = "https://openrouter.ai/api/v1/audio/transcriptions"
        const val MODEL = "microsoft/mai-transcribe-2.5"
        /** Measured price per hour of audio, for the estimate before sending. */
        const val USD_PER_HOUR = 0.10

        fun parse(json: String): Recognized {
            val root = JSONObject(json)
            val words = ArrayList<TimedWord>()
            fun collect(a: JSONArray?) {
                a ?: return
                for (i in 0 until a.length()) {
                    val w = a.optJSONObject(i) ?: continue
                    val text = w.optString("word", w.optString("text"))
                    if (text.isEmpty()) continue
                    words += TimedWord(text, (w.optDouble("start", 0.0) * 1000).toLong(), (w.optDouble("end", 0.0) * 1000).toLong())
                }
            }
            collect(root.optJSONArray("words"))
            if (words.isEmpty()) root.optJSONArray("segments")?.let { s ->
                for (i in 0 until s.length()) collect(s.optJSONObject(i)?.optJSONArray("words"))
            }
            val usage = root.optJSONObject("usage")
            return Recognized(root.optString("text"), words.sortedBy { it.startMs },
                usage?.optDouble("seconds")?.takeIf { !it.isNaN() }, usage?.optDouble("cost")?.takeIf { !it.isNaN() })
        }

        fun vault(context: Context) = AiKeyVault(context, "openrouter-key.aes", "amauta.openrouter.v1")
    }
}
