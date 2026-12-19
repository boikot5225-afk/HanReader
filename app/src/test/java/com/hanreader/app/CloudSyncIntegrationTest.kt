package com.hanreader.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.images.CardImageStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudSyncIntegrationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val appearance = app.getSharedPreferences("reader_appearance", 0)

    @Before @After fun clearState() = runBlocking(Dispatchers.IO) {
        val db = LexiconDatabase.get(app)
        db.cardDao().deleteAllCards()
        db.bookDao().deleteAll()
        db.wordHistoryDao().clearAll()
        db.statsDao().clearDays()
        appearance.edit().clear().apply()
        app.getSharedPreferences("cloud48", 0).edit().clear().apply()
        readerStarted = false
    }

    /** Two single-block snapshots. Keep the connection in memory, including on Android CI. */
    private class Cloud(private val snapshots: List<ByteArray>) {
        var revision = snapshots.size
        var requested = false
        var onDownload = {}
        var onMissing = {}
        var onCommit = {}

        fun connect(url: URL) = object : HttpURLConnection(url) {
            private val payload = ByteArrayOutputStream()
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getOutputStream() = payload
            override fun getInputStream() = when (val path = url.path) {
                "/history" -> JSONObject().put("revision", revision).put("requested", requested)
                "/version/1", "/version/2" -> {
                    val bytes = snapshots[path.last().digitToInt() - 1]
                    JSONObject().put("parts", JSONArray().put(digest48(bytes))).put("bytes", bytes.size)
                }
                "/block/" + digest48(snapshots.last()) -> {
                    onDownload()
                    snapshots.last()
                }
                "/missing" -> {
                    onMissing()
                    JSONObject().put("missing", JSONArray())
                }
                "/commit" -> {
                    val manifest = JSONObject(payload.toString("UTF-8"))
                    assertEquals(revision, manifest.getInt("base"))
                    assertEquals(1, manifest.getJSONArray("parts").length())
                    JSONObject().put("revision", ++revision).also { onCommit() }
                }
                else -> error(path)
            }.let { if (it is ByteArray) it.inputStream() else it.toString().byteInputStream() }
        }
    }

    private suspend fun createCloud(duplicate: Boolean = false, library: Boolean = false): Cloud {
        val data = snapshot(app, 0L)
        fun archive(copy: Backup) = ByteArrayOutputStream().also {
            BackupArchive.write(it, copy, app.cacheDir, app.cacheDir)
        }.toByteArray()
        val first = archive(data.copy(appearanceJson = "{}"))
        val second = data.copy(appearanceJson = """{"fontSize":22}""")
        val incoming = if (library) {
            val book = BookEntity(7, "Rain", "Test", "rain.txt", 1, charOffset = 8)
            val card = WordCard(42, "en", "rain", "reɪn", "дождь", "It is raining.", "Идёт дождь.")
            app.cacheDir.resolve(book.fileName).writeText("It is raining.")
            app.cacheDir.resolve("42.jpg").writeText("picture")
            second.copy(cards = listOf(card), library = data.library!!.copy(
                books = listOf(book), languages = mapOf(book.id to "en")))
        } else second
        return Cloud(listOf(first, if (duplicate) first else archive(incoming)))
    }

    private fun client(cloud: Cloud) = CloudSync(app, "test", "http://127.0.0.1:1", cloud::connect).apply {
        record(1)
        schedule(true, twoWay = true)
    }

    @Test fun receivingChangesDoesNotPublishThemBack() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud(library = true)
        val client = client(cloud)
        client.synchronize()
        assertEquals(22, appearance.getInt("fontSize", 0))
        val db = LexiconDatabase.get(app)
        assertEquals(8, db.bookDao().get(7)!!.charOffset)
        assertEquals("It is raining.", app.filesDir.resolve("books/rain.txt").readText())
        assertEquals("rain", db.cardDao().allCards().single().word)
        assertEquals("picture", CardImageStore.get(app).file(42).readText())
        assertEquals(2L, client.revision)
        client.synchronize()
        assertEquals(2, cloud.revision)
        cloud.requested = true
        client.synchronize()
        assertEquals(3, cloud.revision)
    }

    @Test fun changingTimeZonesDoesNotCauseConflictsOrExtraVersions() = runBlocking(Dispatchers.IO) {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val cloud = createCloud(library = true)
            val client = client(cloud)
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+09:00"))
            client.synchronize()
            assertEquals(2L, client.revision)
            assertEquals("picture", CardImageStore.get(app).file(42).readText())
            TimeZone.setDefault(TimeZone.getTimeZone("GMT-03:30"))
            client.synchronize()
            assertEquals(2, cloud.revision)
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test fun duplicateRemoteVersionDoesNotConflictWithLocalChanges() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud(duplicate = true)
        val client = client(cloud)
        appearance.edit().putInt("fontSize", 19).apply()
        client.synchronize()
        assertEquals(19, appearance.getInt("fontSize", 0))
        assertEquals(3L, client.revision)
        assertEquals(3, cloud.revision)
    }

    @Test fun manualRestoreSkipsIdenticalVersionButPublishesNewEdits() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud()
        val client = client(cloud)
        appearance.edit().putInt("fontSize", 22).apply()
        client.record(2)
        client.synchronize()
        assertEquals(2, cloud.revision)
        appearance.edit().putInt("fontSize", 19).apply()
        client.synchronize()
        assertEquals(3, cloud.revision)
    }

    @Test fun editDuringDownloadPreventsReplacement() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud()
        val client = client(cloud)
        cloud.onDownload = { appearance.edit().putInt("fontSize", 19).apply() }
        val failure = runCatching { client.synchronize() }.exceptionOrNull()
        assertTrue(failure is IllegalStateException && failure.message.orEmpty().contains("обоих устройствах"))
        assertEquals(19, appearance.getInt("fontSize", 0))
        assertEquals(1L, client.revision)
        assertEquals(2, cloud.revision)
    }

    @Test fun switchingToUploadOnlyWhileDownloadingPreventsReplacement() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud()
        val client = client(cloud)
        cloud.onDownload = { client.schedule(true, twoWay = false) }
        assertTrue(runCatching { client.synchronize() }.exceptionOrNull() is IllegalStateException)
        assertTrue(client.automatic)
        assertFalse(appearance.contains("fontSize"))
        assertEquals(1L, client.revision)
    }

    @Test fun restoringAnOlderRevisionDuringUploadCancelsTheCommit() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud()
        val client = client(cloud)
        client.record(2)
        cloud.onMissing = { client.record(1) }
        assertTrue(runCatching { client.synchronize() }.exceptionOrNull() is IllegalStateException)
        assertEquals(1L, client.revision)
        assertEquals(2, cloud.revision)
    }

    @Test fun lateCommitResponseCannotUndoAManualRestore() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud()
        val client = client(cloud)
        client.record(2)
        val otherSession = CloudSync(app, "test", "http://127.0.0.1:1", cloud::connect)
        cloud.onCommit = { otherSession.record(1) }
        client.synchronize()
        assertEquals(3, cloud.revision)
        assertEquals(1L, otherSession.revision)
    }

    @Test fun firstUploadCannotReplaceAnotherDevicesCursorOnLateResponse() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud().apply { revision = 0 }
        val client = CloudSync(app, "first", "http://127.0.0.1:1", cloud::connect)
        client.schedule(true)
        val otherDevice = CloudSync(app, "second", "http://127.0.0.1:1", cloud::connect)
        cloud.onCommit = { otherDevice.record(7) }
        client.synchronize()
        assertEquals(1, cloud.revision)
        assertEquals(0L, client.revision)
        assertEquals(7L, otherDevice.revision)
    }

    @Test fun explicitUploadWithAutomaticSyncOffStillRecordsItsRevision() = runBlocking(Dispatchers.IO) {
        val cloud = createCloud()
        val client = CloudSync(app, "test", "http://127.0.0.1:1", cloud::connect)
        assertFalse(client.automatic)
        assertEquals(3L, client.push(2))
        assertEquals(3L, client.revision)
    }
}
