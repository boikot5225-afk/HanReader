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
import java.util.concurrent.atomic.AtomicBoolean

internal class PracticeMic {
    var limitReached = false
        private set
    private val stopped = AtomicBoolean()
    fun finish() = stopped.set(true)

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
            if (stopped.get()) return@withContext ShortArray(0)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val pcm = ShortArray(rate * SpeechAnalysis.MAX_SECONDS)
            val start = SystemClock.elapsedRealtime()
            var count = 0
            var shown = -1
            while (!stopped.get() && count < pcm.size &&
                SystemClock.elapsedRealtime() - start < SpeechAnalysis.MAX_SECONDS * 1000L) {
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
            limitReached = count == pcm.size || !stopped.get()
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
