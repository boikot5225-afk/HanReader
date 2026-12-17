package com.hanreader.app.reader

import android.content.Context
import com.hanreader.app.ai.AmautaDevice
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object Kokoro {
    val voices = listOf("zf_xiaobei", "zf_xiaoni", "zf_xiaoxiao", "zf_xiaoyi",
        "zm_yunjian", "zm_yunxi", "zm_yunxia", "zm_yunyang")
    private fun settings(context: Context) = context.getSharedPreferences("kokoro", Context.MODE_PRIVATE)
    fun voice(context: Context): String? = settings(context).getString("voice", null)
        ?.takeIf { it in voices && AmautaDevice.paired(context) }

    fun configure(context: Context, voice: String?) {
        require(voice == null || voice in voices && AmautaDevice.paired(context))
        settings(context).edit().putString("voice", voice).apply()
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
        require(voice in voices)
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
