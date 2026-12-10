package com.hanreader.app.reader

import android.os.SystemClock

/** Records callback times without retaining PCM or posting every audio block to the UI thread. */
internal class SpeechRequestLog(val voice: String) {
    private val requestedAt = SystemClock.uptimeMillis()
    private var synthesisAt: Long? = null
    private var startAt: Long? = null
    private var firstAudioAt: Long? = null
    private var lastAudioAt: Long? = null
    private var finishedAt: Long? = null
    private var chunks = 0
    private var bytes = 0L

    @Synchronized fun synthesisStarted() {
        if (synthesisAt == null) synthesisAt = SystemClock.uptimeMillis()
    }

    @Synchronized fun started() {
        if (startAt == null) startAt = SystemClock.uptimeMillis()
    }

    @Synchronized fun audio(size: Int) {
        if (size <= 0) return
        val now = SystemClock.uptimeMillis()
        if (firstAudioAt == null) firstAudioAt = now
        lastAudioAt = now
        chunks++
        bytes += size
    }

    @Synchronized fun finished() {
        if (finishedAt == null) finishedAt = SystemClock.uptimeMillis()
    }

    @Synchronized fun summary(): String {
        fun sinceRequest(at: Long?) = at?.let { "+${it - requestedAt}" } ?: "∅"
        val now = SystemClock.uptimeMillis()
        return "время от запроса, мс {прошло=${now - requestedAt}, синтез=${sinceRequest(synthesisAt)}, " +
            "onStart=${sinceRequest(startAt)}, первоеАудио=${sinceRequest(firstAudioAt)}, " +
            "последнееАудио=${sinceRequest(lastAudioAt)}, конец=${sinceRequest(finishedAt)}} " +
            "аудиоблоков=$chunks байт=$bytes $voice"
    }
}
