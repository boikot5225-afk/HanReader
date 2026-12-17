package com.hanreader.app.ai

import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Day-scoped negative cache for unanswered independent translations. Only opaque SHA-256
 * keys are kept. Access is serialized by AiRepository's request mutex. Manual checks bypass it.
 */
internal class AiMissCache(path: File?) {
    private val file = path?.let { AtomicFile(it) }
    private var loadedDay: Long? = null
    private val keys = linkedSetOf<String>()

    suspend fun forDay(day: Long): Set<String> {
        if (day == loadedDay) return keys
        val target = file
        val loaded = if (target == null) emptyList() else withContext(Dispatchers.IO) {
            try {
                val lines = target.readFully().toString(Charsets.US_ASCII).lineSequence().iterator()
                if (lines.hasNext() && lines.next().toLongOrNull() == day)
                    lines.asSequence().filter { KEY.matches(it) }.take(MAX_KEYS).toList()
                else emptyList()
            } catch (_: java.io.IOException) { emptyList() }
        }
        // Only publish the day after a cancellable read completes.
        keys.clear()
        keys.addAll(loaded)
        loadedDay = day
        return keys
    }

    suspend fun remember(day: Long, misses: List<String>) {
        if (misses.isEmpty()) return
        forDay(day)
        if (!keys.addAll(misses)) return
        while (keys.size > MAX_KEYS) keys.remove(keys.first())
        write(day)
    }

    suspend fun clear() {
        keys.clear()
        loadedDay = null
        write(-1)
    }

    private suspend fun write(day: Long) {
        val target = file ?: return
        withContext(Dispatchers.IO) {
            try {
                val stream = target.startWrite()
                try {
                    stream.write(keys.joinToString("\n", prefix = "$day\n").toByteArray(Charsets.US_ASCII))
                    target.finishWrite(stream)
                } catch (e: java.io.IOException) {
                    target.failWrite(stream)
                }
            } catch (_: java.io.IOException) {
                // Storage pressure must not discard good answers in the same paid batch.
            }
        }
    }

    private companion object {
        const val MAX_KEYS = 2048
        val KEY = Regex("[0-9a-f]{64}")
    }
}
