package com.hanreader.app.cjk

import android.content.Context
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The bridge is small and read once per process, off the main thread. */
internal object CjkBridgeStore {
    private val lock = Mutex()
    private var cached: CjkBridge? = null

    /** The app reads both languages, and one of them is open now. */
    fun applies(): Boolean = (Languages.current == Languages.JAPANESE || Languages.current == Languages.CHINESE) &&
        Languages.JAPANESE in Languages.AVAILABLE && Languages.CHINESE in Languages.AVAILABLE

    suspend fun load(context: Context): CjkBridge = withContext(Dispatchers.IO) {
        lock.withLock {
            cached ?: context.applicationContext.assets.let { assets ->
                assets.open("cjk/pairs.tsv").bufferedReader().use { pairs ->
                    assets.open("cjk/forms.tsv").bufferedReader().use { forms ->
                        assets.open("cjk/usual.tsv").bufferedReader().use { usual ->
                            CjkBridge.read(pairs.lineSequence(), forms.lineSequence(), usual.lineSequence())
                        }
                    }
                }
            }.also { cached = it }
        }
    }
}
