package com.hanreader.app.reader

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CachedVoiceQueueTest {
    @Test fun cachedVoiceDoesNotQueueBehindUnrelatedNetworkCall() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val folder = File(app.cacheDir, "kokoro-v1").apply { mkdirs() }
        val voice = "af_alloy"
        val text = "test"
        val key = MessageDigest.getInstance("SHA-256").digest("$voice|$text".toByteArray())
        val file = File(folder, key.joinToString("") { "%02x".format(it) })
        val clip = ByteArray(64).also {
            "RIFF".toByteArray().copyInto(it)
            "WAVE".toByteArray().copyInto(it, 8)
        }
        file.writeBytes(clip)
        val slot = Kokoro::class.java.getDeclaredField("slot").apply { isAccessible = true }.get(Kokoro) as Mutex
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
