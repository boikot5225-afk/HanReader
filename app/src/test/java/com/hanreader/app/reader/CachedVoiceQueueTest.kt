package com.hanreader.app.reader

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.SpeechAnalysis
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CachedVoiceQueueTest {
    private val slot get() = Kokoro::class.java.getDeclaredField("slot").apply { isAccessible = true }.get(Kokoro) as Mutex

    @Test fun cancellationDisconnectsBlockedResponseBeforeNextCard() = runBlocking {
        val waiting = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val socket = object : HttpURLConnection(URL("https://test.invalid/")) {
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun getResponseCode(): Int {
                waiting.countDown()
                disconnected.await(10, TimeUnit.SECONDS)
                throw IOException("closed")
            }
            override fun disconnect() = disconnected.countDown()
        }
        val old = launch(Dispatchers.IO) {
            slot.withLock { Kokoro.download(socket, byteArrayOf(1)) { isActive } }
        }
        try {
            assertTrue(waiting.await(3, TimeUnit.SECONDS))
            old.cancel()
            assertTrue("Cancelled request still blocks the next clip",
                withTimeoutOrNull(2000) { slot.withLock { disconnected.count == 0L } } == true)
            old.join()
            assertTrue(old.isCancelled)
        } finally {
            disconnected.countDown()
            old.cancel()
        }
    }

    @Test fun truncatedOrSilentWaveIsNotACacheHit() {
        val bytes = SpeechAnalysis.wav(ShortArray(32) { 42 })
        assertTrue(Kokoro.validAudio(bytes))
        val fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fields.putInt(24, 24000)
        assertFalse(Kokoro.validAudio(bytes))
        fields.putInt(28, 48000)
        assertTrue(Kokoro.validAudio(bytes))
        assertFalse(Kokoro.validAudio(bytes.copyOf(bytes.size - 2)))
        fields.putShort(32, 1)
        assertFalse(Kokoro.validAudio(bytes))
        fields.putShort(32, 2).putInt(24, 0).putInt(28, 0)
        assertFalse(Kokoro.validAudio(bytes))
        assertFalse(Kokoro.validAudio(SpeechAnalysis.wav(ShortArray(32))))
    }

    @Test fun cancellationDuringConnectWritesNoPayloadAndSkipsResponse() = runBlocking {
        val waiting = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val bytes = ByteArrayOutputStream()
        var requestedResponse = false
        val socket = object : HttpURLConnection(URL("https://test.invalid/")) {
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun getOutputStream(): ByteArrayOutputStream {
                waiting.countDown()
                disconnected.await(10, TimeUnit.SECONDS)
                return bytes
            }
            override fun getResponseCode(): Int {
                requestedResponse = true
                return 503
            }
            override fun disconnect() = disconnected.countDown()
        }
        val old = launch(Dispatchers.IO) { Kokoro.download(socket, byteArrayOf(1)) { isActive } }
        try {
            assertTrue(waiting.await(3, TimeUnit.SECONDS))
            old.cancel()
            assertTrue(withTimeoutOrNull(2000) { old.join() } != null)
            assertTrue(bytes.size() == 0)
            assertFalse(requestedResponse)
        } finally {
            disconnected.countDown()
            old.cancel()
        }
    }

    @Test fun cachedVoiceDoesNotQueueBehindUnrelatedNetworkCall() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val folder = File(app.cacheDir, "kokoro-v1").apply { mkdirs() }
        val voice = "af_alloy"
        val text = "test"
        val key = MessageDigest.getInstance("SHA-256").digest("$voice|$text".toByteArray())
        val file = File(folder, key.joinToString("") { "%02x".format(it) })
        val clip = SpeechAnalysis.wav(ShortArray(32) { 42 })
        file.writeBytes(clip)
        slot.lock()
        try {
            val result = withTimeoutOrNull(1000) { Kokoro.audio(app, voice, text) { true } }
            assertTrue("Ready clip waited behind Kokoro network slot", result.contentEquals(clip))
            assertTrue("Graph waited behind Kokoro network slot",
                withTimeoutOrNull(1000) { Kokoro.cachedClip(app, voice, text) }.contentEquals(clip))
        } finally {
            slot.unlock()
            file.delete()
        }
    }
}
