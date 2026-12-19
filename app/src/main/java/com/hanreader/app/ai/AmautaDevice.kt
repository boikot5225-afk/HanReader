package com.hanreader.app.ai

import android.content.Context
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** One revocable device token for both services. No provider keys travel in this protocol. */
object AmautaDevice {
    const val BASE = "https://amauta.saintjust.space/v1"
    internal val codePattern = Regex("[A-F0-9]{12}")
    internal val tokenPattern = Regex("[a-f0-9]{64}")
    internal fun vault(context: Context) = AiKeyVault(context, "amauta-device.aes", "amauta.device.v1")

    fun paired(context: Context): Boolean = vault(context).exists()
    fun token(context: Context): String? = ContextAi.get(context).settings.vault.read()?.takeIf(tokenPattern::matches)

    // Called on Dispatchers.IO. Serialize credential changes even across multiple settings sheets.
    @Synchronized internal fun pair(context: Context, settings: AiSettings, code: String) {
        require(codePattern.matches(code))
        if (settings.vault.exists()) throw AiFailure("Сначала отключи это устройство.")
        val response = post("pair", JSONObject().put("code", code))
        val token = response.getString("token")
        require(tokenPattern.matches(token))
        try {
            // A previous standalone voice selection does not opt in a new device.
            check(context.getSharedPreferences("kokoro", Context.MODE_PRIVATE).edit().clear().commit())
            check(context.getSharedPreferences("cloud48", 0).edit().clear().commit())
            settings.resetPermission(response.getLong("device_id"),response.optString("role")=="owner")
            settings.vault.save(token)
        } catch (e: Exception) {
            runCatching { post("unpair", JSONObject(), token) }
            throw e
        }
        settings.refresh()
        // Credentials from older versions must never be reused as device credentials.
        val old = listOf(AiKeyVault(context), AiKeyVault(context, "kokoro.aes", "amauta.kokoro.v1"))
        val removed = old.filter { it.exists() }.map { vault -> runCatching { vault.delete() }.isSuccess }.all { it }
        if (!removed) throw AiFailure("Устройство подключено. Не удалось удалить все старые ключи. Отзови их у провайдеров.")
    }

    @Synchronized internal fun unpair(settings: AiSettings): Boolean {
        settings.resetPermission()
        val revoked = runCatching {
            val token = requireNotNull(settings.vault.read())
            require(tokenPattern.matches(token))
            post("unpair", JSONObject(), token).getBoolean("ok")
        }.getOrDefault(false)
        try { settings.vault.delete() } finally { settings.refresh() }
        return revoked
    }

    /**
     * The 0.46 gateway authorizes before validating the body and reserves quota only after
     * validation. An empty object is invalid on both routes, so no provider can be invoked.
     * This is an access check only. A successful synthesis or paid response requires a real call.
     */
    internal fun checkAccess(settings: AiSettings): String {
        val token = runCatching { settings.vault.read() }.getOrNull()?.takeIf(tokenPattern::matches)
            ?: return "Не удалось открыть токен. Подключи устройство заново."
        fun probe(path: String): String = try {
            val connection = URL("$BASE/$path").openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setFixedLengthStreamingMode(2)
                connection.outputStream.use { it.write("{}".toByteArray()) }
                when (val status = connection.responseCode) {
                    422 -> "шлюз принял токен"
                    401 -> "токен отклонён, подключи устройство заново"
                    403 -> "доступ запрещён"
                    404 -> "маршрут не установлен"
                    429 -> "слишком много запросов"
                    else -> "доступ не подтверждён (HTTP $status)"
                }
            } finally { connection.disconnect() }
        } catch (_: java.net.SocketTimeoutException) {
            "время ожидания истекло"
        } catch (_: javax.net.ssl.SSLException) {
            "ошибка защищённого соединения"
        } catch (_: Exception) {
            "нет связи с сервером"
        }
        return "DeepSeek — ${probe("chat/completions")}\nKokoro — ${probe("speech")}"
    }

    private fun post(path: String, body: JSONObject, token: String? = null): JSONObject {
        val connection = URL("$BASE/$path").openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            when (connection.responseCode) {
                200 -> Unit
                401 -> if (path == "unpair") return JSONObject().put("ok", true)
                    else throw AiFailure("Код неверный, истёк или уже использован. Создай новый код на сервере.")
                429 -> throw AiFailure("Слишком много попыток. Подожди и повтори подключение.")
                else -> throw AiFailure("Сервер Amauta не принял запрос. Проверь установку сервера.")
            }
            val result = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(512)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(result.size() + n <= 2048)
                    result.write(buffer, 0, n)
                }
            }
            return JSONObject(result.toString("UTF-8"))
        } finally { connection.disconnect() }
    }
}
