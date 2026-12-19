package com.hanreader.app

import android.app.Application
import android.app.job.*
import android.content.ComponentName
import android.content.Context
import com.hanreader.app.ai.AmautaDevice
import com.hanreader.app.images.CardImageStore
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.net.HttpURLConnection

private const val CHUNK = 2097152
private const val JOB = 48001
private val transfers = Mutex()
// A manual restore records its result from another client, outside the transfer mutex.
private val cursorLock = Any()
private var manualRestore = false

/** Never let a background transfer treat an imported library as a local edit.
 * Take locks in the same order as upload and background restore. */
internal suspend fun restoreUserBackup(app: Application, backup: Backup) {
    try {
        transfers.withLock {
            withContext(Dispatchers.IO) {
                synchronized(cursorLock) {
                    val prefs = app.getSharedPreferences("cloud48", 0)
                    if (prefs.contains("auto") || prefs.getBoolean("twoWay", false)) {
                        check(prefs.edit().remove("auto").remove("twoWay")
                            .putString("status", "Автокопирование выключено перед восстановлением").commit()) {
                            "Не удалось отключить автокопирование."
                        }
                    }
                    app.getSystemService(JobScheduler::class.java).cancel(JOB)
                    manualRestore = true
                }
                try {
                    restoreSnapshot(app, backup)
                } finally {
                    synchronized(cursorLock) { manualRestore = false }
                }
            }
        }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { backup.stagingDir?.deleteRecursively() }
    }
}
// A cold background job may receive changes. Never swap files under an open reader.
@Volatile internal var readerStarted = false
internal fun digest48(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }

private val strings = setOf("profile","theme","hanFont","latinFont","script","mode","align","esVariant")
private val localStrings = setOf("pinyin","gloss","tones")
private val flags = setOf("markUnknown","colorUnknownByHistory","markContextSenses","markRecommended",
    "glossFade","chapterSummary","compactDictionary","restoreFailedReading")

private fun appearanceType(key: String): Char? {
    val field = key.substringAfter('.')
    if (field != key && ReadingProfile.entries.none { it.name == key.substringBefore('.') }) return null
    return when {
        field in flags || key in setOf("indent","volumeKeys","keepScreenOn","highContrastHints") -> 'b'
        field in localStrings || key in strings -> 's'
        field == "recommendedPerChapter" || key in setOf("fontSize","paragraphSpacing","margin") -> 'i'
        key in setOf("lineSpacing","pinyinScale","glossScale","brightness") -> 'f'
        else -> null
    }
}

internal fun validateAppearance(raw: String) {
    require(raw.length <= 16384)
    val obj = JSONObject(raw)
    for (key in obj.keys()) {
        val v = obj.get(key)
        require(when (appearanceType(key)) {
            's' -> v is String && v.length <= 80
            'b' -> v is Boolean
            'i' -> v is Int
            'f' -> v is Number && v.toFloat().isFinite() && (key != "brightness" || v.toFloat() in -1f..1f)
            else -> false
        })
    }
}

internal fun restoreAppearance(context: Context, raw: String) {
    validateAppearance(raw)
    val obj = JSONObject(raw)
    val edit = context.getSharedPreferences("reader_appearance",0).edit().clear()
    for (key in obj.keys()) when (appearanceType(key)) {
        's' -> edit.putString(key,obj.getString(key))
        'b' -> edit.putBoolean(key,obj.getBoolean(key))
        'i' -> edit.putInt(key,obj.getInt(key))
        'f' -> edit.putFloat(key,obj.getDouble(key).toFloat())
    }
    check(edit.commit())
}

internal class CloudSync(
    private val app: Application,
    private val token: String,
    private val endpoint: String,
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {
    constructor(app: Application) : this(app,
        AmautaDevice.token(app) ?: error("Сначала подключи устройство в настройках Amauta."), AmautaDevice.BASE)
    init { require(endpoint == AmautaDevice.BASE || endpoint.startsWith("http://127.0.0.1:") && URL(endpoint).host == "127.0.0.1") }
    private val prefs = app.getSharedPreferences("cloud48",0)
    private val identity = digest48(token.toByteArray())
    private data class Cursor(val owner: String?, val version: Long) {
        fun revisionFor(device: String) = if (owner == device) version else 0L
    }
    private val cursor get() = synchronized(cursorLock) {
        Cursor(prefs.getString("identity", null), prefs.getLong("rev", 0))
    }
    val automatic get() = prefs.getString("auto",null) == identity
    val revision get() = cursor.revisionFor(identity)

    fun schedule(enable: Boolean, twoWay: Boolean = false) = synchronized(cursorLock) {
        check(!enable || !manualRestore) { "Дождись окончания восстановления." }
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (enable) {
            val job = JobInfo.Builder(JOB,ComponentName(app,CloudJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).setPersisted(true)
                .setRequiresBatteryNotLow(true).setPeriodic(21600000L).build()
            check(jobs.schedule(job) == JobScheduler.RESULT_SUCCESS)
        } else jobs.cancel(JOB)
        prefs.edit().putBoolean("twoWay",twoWay).putString("auto",if (enable) identity else null).apply()
    }

    private fun request(path: String, body: ByteArray? = null, binary: Boolean = false): ByteArray {
        val con = connect(URL(endpoint + "/" + path))
        try {
            con.instanceFollowRedirects = false
            con.connectTimeout = 15000
            con.readTimeout = 60000
            con.setRequestProperty("Authorization","Bearer $token")
            if (body != null) {
                con.doOutput = true
                con.setFixedLengthStreamingMode(body.size)
                con.setRequestProperty("Content-Type",if (binary) "application/octet-stream" else "application/json")
                con.outputStream.use { it.write(body) }
            }
            when (val code = con.responseCode) {
                200 -> Unit
                401 -> error("Доступ отозван. Подключи устройство заново.")
                403 -> error("Проверь доступ. Для старого подключения нужен новый код из кабинета.")
                409 -> error("В облаке появилась другая версия. Обнови список и сравни копии.")
                429 -> error("Исчерпан лимит. Проверь хранилище в кабинете.")
                507 -> error("На сервере недостаточно места.")
                else -> error("Облако недоступно ($code).")
            }
            return con.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(32768)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size()+n <= CHUNK)
                    out.write(buffer,0,n)
                }
                out.toByteArray()
            }
        } finally { con.disconnect() }
    }

    private fun json(path: String, payload: JSONObject? = null) =
        JSONObject(String(request(path,payload?.toString()?.toByteArray()),Charsets.UTF_8))

    fun history() = json("history")
    fun record(version: Long, hash: String? = null) {
        store(version, hash, null)
    }

    private fun stillCurrent(expected: Cursor?) = expected == null || automatic && cursor == expected

    // Never let a delayed background response overwrite a later manual choice.
    private fun store(version: Long, hash: String?, expected: Cursor?) = synchronized(cursorLock) {
        if (!stillCurrent(expected)) return@synchronized false
        prefs.edit().putString("identity",identity).putLong("rev",version).putString("hash",hash)
            .putString("status","Версия №$version · " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date())).apply()
        true
    }

    private suspend fun writeSnapshot(file: File) {
        val values = app.getSharedPreferences("reader_appearance",0).all.filter { (key, value) ->
            // Older clients reject unknown fields. Keep default snapshots backwards compatible.
            appearanceType(key) != null && (key != "highContrastHints" || value != false)
        }
        val appearance = JSONObject(values.toSortedMap()).toString()
        validateAppearance(appearance)
        val data = snapshot(app,0L).copy(appearanceJson=appearance)
        file.outputStream().use { BackupArchive.write(it,data,File(app.filesDir,"books"),CardImageStore.get(app).dir) }
    }

    private fun partsHash(parts: List<String>) = digest48(parts.joinToString().toByteArray())

    private data class Manifest(val bytes: Long, val parts: List<String>)

    private fun manifest(version: Long): Manifest {
        val info = json("version/$version")
        val parts = info.getJSONArray("parts")
        val size = info.getLong("bytes")
        require(size in 1..2100L*1024*1024 && parts.length().toLong() == (size + CHUNK - 1) / CHUNK)
        val digest = Regex("[a-f0-9]{64}")
        return Manifest(size, List(parts.length()) { parts.getString(it).also { key -> require(key.matches(digest)) } })
    }

    private suspend fun unchanged(expected: List<String>): Boolean {
        val file = File.createTempFile("check",".zip",app.cacheDir)
        try {
            writeSnapshot(file)
            RandomAccessFile(file,"r").use { input ->
                for (part in expected) {
                    if (input.filePointer == input.length()) return false
                    val bytes = ByteArray(minOf(CHUNK.toLong(),input.length()-input.filePointer).toInt())
                    input.readFully(bytes)
                    if (digest48(bytes) != part) return false
                }
                return input.filePointer == input.length()
            }
        } finally { file.delete() }
    }

    suspend fun synchronize() {
        if (!automatic) return
        val start = cursor
        val base = start.revisionFor(identity)
        val latest = history().getLong("revision")
        if (base == latest) {
            upload(base, start)
            return
        }
        check(base > 0 && latest > base && !readerStarted && prefs.getBoolean("twoWay",false)) {
            "В облаке новая версия. Открой список копий."
        }
        val duplicate = transfers.withLock {
            val expected = manifest(base)
            val head = manifest(latest)
            // Another device may have published the same archive again. Keep local edits.
            if (head == expected) {
                currentCoroutineContext().ensureActive()
                check(prefs.getBoolean("twoWay", false))
                return@withLock store(latest, partsHash(head.parts), start)
            }
            val incoming = download(head)
            try {
                currentCoroutineContext().ensureActive()
                val job = currentCoroutineContext().job
                check(history().getLong("revision")==latest)
                restoreSnapshot(app,incoming) {
                    // Executed inside Room transaction and RestoreSession lock, before replacing any data.
                    check(!readerStarted && automatic && revision==base && unchanged(expected.parts)) {
                        "Есть изменения на обоих устройствах. Выбери копию вручную."
                    }
                    job.ensureActive()
                    check(!readerStarted && automatic && revision == base && prefs.getBoolean("twoWay", false))
                }
                store(latest, partsHash(head.parts), start)
            } finally { incoming.stagingDir?.deleteRecursively() }
            false
        }
        if (duplicate) upload(latest, Cursor(identity, latest))
    }

    suspend fun push(base: Long, background: Boolean = false) = upload(base, if (background) cursor else null)

    private suspend fun upload(base: Long, expected: Cursor?) = transfers.withLock {
        check(expected == null || expected.revisionFor(identity) == base && stillCurrent(expected))
        val remote = history()
        check(base == remote.getLong("revision")) { "На другом устройстве новая версия. Открой список копий." }
        val file = File.createTempFile("outgoing",".zip",app.cacheDir)
        try {
            RestoreSession.lock.withLock { writeSnapshot(file) }
            require(file.length() in 1..2100L*1024*1024)
            RandomAccessFile(file,"r").use { input ->
                fun block(i: Int): ByteArray {
                    input.seek(i.toLong()*CHUNK)
                    return ByteArray(minOf(CHUNK.toLong(),input.length()-input.filePointer).toInt()).also { input.readFully(it) }
                }
                val parts = List(((input.length()+CHUNK-1)/CHUNK).toInt()) { digest48(block(it)) }
                val hash = partsHash(parts)
                if (expected != null && base > 0 && !remote.getBoolean("requested")) {
                    // Manual restores and older clients only recorded the revision.
                    val saved = prefs.getString("hash", null)
                    if (hash == (saved ?: partsHash(manifest(base).parts))) {
                        if (saved == null) store(base, hash, expected)
                        return@withLock base
                    }
                }
                val manifest = JSONObject().put("base",base).put("parts",JSONArray(parts))
                val missing = json("missing",manifest).getJSONArray("missing")
                for (i in 0 until missing.length()) {
                    currentCoroutineContext().ensureActive()
                    check(stillCurrent(expected))
                    val digest = missing.getString(i)
                    val index = parts.indexOf(digest)
                    check(index >= 0)
                    check(JSONObject(String(request("block",block(index),true))).getString("digest")==digest)
                }
                currentCoroutineContext().ensureActive()
                check(stillCurrent(expected))
                json("commit",manifest).getLong("revision").also { store(it, hash, expected) }
            }
        } finally { file.delete() }
    }

    suspend fun fetch(version: Long): Backup = transfers.withLock { download(manifest(version)) }

    private suspend fun download(info: Manifest): Backup {
        val size = info.bytes
        require(size < app.cacheDir.usableSpace)
        val file = File.createTempFile("incoming",".zip",app.cacheDir)
        val dir = File(app.cacheDir,"restore/"+UUID.randomUUID())
        var success = false
        try {
            file.outputStream().use { out ->
                for ((i, digest) in info.parts.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val bytes = request("block/$digest")
                    require(bytes.size.toLong() == minOf(CHUNK.toLong(), size - i.toLong()*CHUNK))
                    require(digest48(bytes)==digest)
                    out.write(bytes)
                }
            }
            check(file.length()==size)
            return RestoreSession.lock.withLock {
                val data = file.inputStream().use { BackupArchive.read(it,dir) }
                require(data.library != null && data.appearanceJson != null)
                validateAppearance(data.appearanceJson)
                success = true
                data.copy(stagingDir=dir)
            }
        } finally {
            file.delete()
            if (!success) dir.deleteRecursively()
        }
    }
}

class CloudJob : JobService() {
    private var task: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        task = CoroutineScope(Dispatchers.IO).launch {
            try {
                val client = CloudSync(application)
                client.synchronize()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                getSharedPreferences("cloud48",0).edit().putString("status",
                    if (e is IllegalStateException) e.message else "Копия не отправлена. Проверь сеть и свободное место.").apply()
            }
            withContext(Dispatchers.Main) { jobFinished(params,false) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { task?.cancel(); return false }
}
