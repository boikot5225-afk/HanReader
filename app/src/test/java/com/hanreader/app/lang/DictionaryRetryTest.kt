package com.hanreader.app.lang

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.en.EnEngine
import com.hanreader.app.es.EsEngine
import com.hanreader.app.ja.JaEngine
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryRetryTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val unavailable = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = throw IOException("storage unavailable")
    }

    @Test fun failedAttemptIsReplacedAndSuccessfulAttemptIsSharedInEveryLanguage() = runBlocking {
        val previous = Languages.current
        try {
            for ((language, release) in listOf(
                Languages.ENGLISH to { EnEngine.release() }, Languages.SPANISH to { EsEngine.release() },
                Languages.JAPANESE to { JaEngine.release() }, Languages.CHINESE to { ZhEngine.release() }
            )) {
                release()
                Languages.current = language
                val attempt = LanguageEngines.load(unavailable)
                assertTrue(runCatching { attempt.full.await() }.exceptionOrNull() is IOException)
                assertTrue(attempt.core.isCancelled)
                assertTrue(attempt.failed)
                val next = LanguageEngines.load(app)
                assertNotSame(attempt.core, next.core)
                assertNotSame(attempt.full, next.full)
                assertSame(next.full, LanguageEngines.warmUp(app))
                assertSame(next.core, LanguageEngines.core(app))
                assertEquals(language.tag, next.full.await().info.tag)
                assertFalse(next.failed)
                assertSame(next.full, LanguageEngines.warmUp(app))
                release()
            }
        } finally { Languages.current = previous }
    }
}
