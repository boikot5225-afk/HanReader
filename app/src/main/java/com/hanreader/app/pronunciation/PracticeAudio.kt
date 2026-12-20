package com.hanreader.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicLong

internal class PracticeMic(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    var limitReached = false
        private set
    private val stoppedAt = AtomicLong(Long.MAX_VALUE)
    private val stopped get() = stoppedAt.get() != Long.MAX_VALUE

    fun finish() {
        stoppedAt.compareAndSet(Long.MAX_VALUE, clock())
    }

    // A late Stop during a non-blocking read or delay must not turn a
    // timeout into a complete take. Repeated Stop preserves the first tap.
    internal fun hitLimit(deadline: Long, full: Boolean): Boolean =
        full || stoppedAt.get() >= deadline

    @SuppressLint("MissingPermission")
    suspend fun record(context: Context, progress: (Int) -> Unit): ShortArray = withContext(Dispatchers.IO) {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val rate = SpeechAnalysis.RATE
        val channel = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val size = AudioRecord.getMinBufferSize(rate, channel, format)
        check(size > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, channel,
            format, maxOf(size * 2, rate / 2))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            ensureActive()
            if (stopped) return@withContext ShortArray(0)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val pcm = ShortArray(rate * SpeechAnalysis.MAX_SECONDS)
            val deadline = clock() + SpeechAnalysis.MAX_SECONDS * 1000L
            var count = 0
            var shown = -1
            while (!stopped && count < pcm.size && clock() < deadline) {
                ensureActive()
                val n = recorder.read(pcm, count, minOf(rate / 10, pcm.size - count), AudioRecord.READ_NON_BLOCKING)
                check(n >= 0)
                count += n
                if (shown != count / rate) {
                    shown = count / rate
                    withContext(Dispatchers.Main.immediate) { progress(shown) }
                }
                if (n == 0) delay(15)
            }
            // The wall clock can expire while the buffer still has spare capacity.
            limitReached = hitLimit(deadline, count == pcm.size)
            pcm.copyOf(count)
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
    }
}

internal suspend fun Speaker.playModel(text: String, tag: String, voice: String? = null): Boolean {
    val completed = CompletableDeferred<Boolean>()
    return try {
        listenPractice(text, tag, voice) { completed.complete(it) }
        withTimeoutOrNull(120_000L) { completed.await() } ?: run { stop(); false }
    } finally {
        if (!completed.isCompleted) stop()
    }
}
