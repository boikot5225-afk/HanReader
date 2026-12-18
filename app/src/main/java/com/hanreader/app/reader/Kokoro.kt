package com.hanreader.app.reader

import android.content.Context
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.ai.AmautaDevice
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    fun voice(context: Context, language: LanguageInfo): String? = settings(context).getString(key(language), null)
        ?.takeIf { it in voicesFor(language) && AmautaDevice.paired(context) }

    fun configure(context: Context, language: LanguageInfo, voice: String?) {
        require(voice == null || voice in voicesFor(language) && AmautaDevice.paired(context))
        settings(context).edit().putString(key(language), voice).apply()
    }

    // The gateway has a single speech slot. Preview, seek and prefetch share it.
    private val slot = Mutex()
    private fun folder(context: Context) = File(context.cacheDir, "kokoro-v1")

    suspend fun clearCache(context: Context): Boolean = slot.withLock {
        val dir = folder(context)
        !dir.exists() || dir.listFiles()?.map { it.delete() }?.all { it } == true
    }

    // A local cache is keyed by voice and exact input, never by a public URL or book title.
    suspend fun audio(context: Context, voice: String, text: String, live: () -> Boolean): ByteArray = slot.withLock {
        check(live())
        require(catalogue.values.any { voice in it })
        val folder = folder(context).apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256").digest("$voice|$text".toByteArray())
        val file = File(folder, hash.joinToString("") { "%02x".format(it) })
        if (file.length() in 45L..5000000L) {
            val cached = runCatching { file.readBytes() }.getOrNull()
            if (cached != null && validAudio(cached)) {
                file.setLastModified(System.currentTimeMillis())
                return@withLock cached
            }
            file.delete()
        }
        val token = requireNotNull(AmautaDevice.token(context))
        check(live())
        val connection = URL(AmautaDevice.BASE + "/speech").openConnection() as HttpURLConnection
        val bytes = try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 6000
            connection.readTimeout = 85000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            val payload = JSONObject().put("voice",voice).put("text",text).toString().toByteArray()
            connection.setFixedLengthStreamingMode(payload.size)
            check(live())
            connection.outputStream.use { it.write(payload) }
            check(connection.responseCode == 200 && connection.contentType?.startsWith("audio/wav") == true)
            val out = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    check(live() && out.size() + n <= 5000000)
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray().also {
                check(validAudio(it))
            }
        } finally { connection.disconnect() }
        if (live()) runCatching {
            val tmp = File.createTempFile("download-", ".tmp", folder)
            try { tmp.writeBytes(bytes); tmp.renameTo(file) } finally { tmp.delete() }
            var used = 0L
            folder.listFiles()?.filter { it.name.length == 64 }?.sortedByDescending { it.lastModified() }?.forEach {
                used += it.length()
                if (used > 64L * 1024 * 1024) it.delete()
            }
        }
        bytes
    }

    internal fun validAudio(bytes: ByteArray): Boolean =
        bytes.size in 45..5_000_000 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
}
