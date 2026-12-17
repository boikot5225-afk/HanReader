package com.hanreader.app.reader

import android.content.Context
import com.hanreader.app.ai.AiKeyVault
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object Kokoro {
    val voices = listOf("zf_xiaobei", "zf_xiaoni", "zf_xiaoxiao", "zf_xiaoyi",
        "zm_yunjian", "zm_yunxi", "zm_yunxia", "zm_yunyang")
    private fun vault(context: Context) = AiKeyVault(context, "kokoro.aes", "amauta.kokoro.v1")
    private fun settings(context: Context) = context.getSharedPreferences("kokoro", Context.MODE_PRIVATE)
    fun voice(context: Context): String? = settings(context).getString("voice", null)
        ?.takeIf { it in voices && vault(context).exists() }

    suspend fun configure(context: Context, voice: String?, token: String) = withContext(Dispatchers.IO) {
        if (voice == null) {
            settings(context).edit().clear().apply()
            vault(context).delete()
        } else {
            require(voice in voices)
            if (token.isNotBlank()) {
                require(token.matches(Regex("[0-9a-f]{64}")))
                vault(context).save(token)
            }
            require(vault(context).exists())
            settings(context).edit().putString("voice", voice).apply()
        }
    }

    // A local cache is keyed by voice and exact input, never by a public URL or book title.
    fun audio(context: Context, voice: String, text: String, live: () -> Boolean): ByteArray {
        val folder = File(context.cacheDir, "kokoro-v1").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256").digest("$voice|$text".toByteArray())
        val file = File(folder, hash.joinToString("") { "%02x".format(it) })
        if (file.length() in 45L..5000000L) return file.readBytes()
        val token = requireNotNull(vault(context).read())
        check(live())
        val connection = URL("https://amauta.saintjust.space/v1/speech").openConnection() as HttpURLConnection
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
                check(it.size > 44 && String(it, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(it, 8, 4, Charsets.US_ASCII) == "WAVE")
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
        return bytes
    }
}
