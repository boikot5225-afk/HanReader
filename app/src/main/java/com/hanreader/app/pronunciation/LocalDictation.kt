package com.hanreader.app

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.Os
import android.system.OsConstants
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal data class WordCheck(val heard: String, val review: List<String>, val exact: Boolean)

internal object LocalDictation {
    fun available(context: Context) = Build.VERSION.SDK_INT >= 33 &&
        runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /** Only the explicitly on-device recognizer may receive the recording. No network fallback. */
    @android.annotation.TargetApi(33)
    suspend fun hear(context: Context, samples: ShortArray, tag: String): String? {
        if (!available(context)) return null
        val result = CompletableDeferred<String?>()
        val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(value: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) { result.complete(null) }
                override fun onResults(results: Bundle?) {
                    result.complete(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.take(400)?.takeIf { it.isNotBlank() })
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            // A seekable anonymous in-memory descriptor. Nothing is written to app storage.
            val fd = Os.memfd_create("speech", 0)
            try {
                val bytes = SpeechAnalysis.wav(samples)
                var offset = 44
                while (offset < bytes.size) {
                    val n = Os.write(fd, bytes, offset, bytes.size - offset)
                    check(n > 0)
                    offset += n
                }
                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                ParcelFileDescriptor.dup(fd).use { source ->
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SpeechAnalysis.RATE)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    engine.startListening(intent)
                    return withTimeoutOrNull(12_000L) { result.await() }
                }
            } finally { Os.close(fd) }
        } finally {
            runCatching { engine.cancel() }
            engine.destroy()
        }
    }

    // Preserve order and repetitions. Orthographic differences are not evidence of a bad sound.
    fun compare(target: String, heard: String, tag: String): WordCheck {
        val cjk = tag.startsWith("zh") || tag.startsWith("ja")
        // The normalized keys are used only for alignment, never for playback.
        fun units(s: String): List<String> {
            val value = s.take(400)
            val token = if (cjk) Regex("""[\p{L}\p{N}]""")
                else Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}]*(?:['’ʼ-][\p{L}\p{M}\p{N}]+)*""")
            return token.findAll(value).map { it.value }.toList()
        }
        fun key(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace("’", "'").replace("ʼ", "'")
        val original = units(target)
        val a = original.map(::key)
        val b = units(heard).map(::key)
        val lengths = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            lengths[i][j] = if (a[i] == b[j]) 1 + lengths[i + 1][j + 1]
                else maxOf(lengths[i + 1][j], lengths[i][j + 1])
        }
        var i = 0
        var j = 0
        val review = mutableListOf<String>()
        while (i < a.size) {
            when {
                j < b.size && a[i] == b[j] -> { i++; j++ }
                j == b.size || lengths[i + 1][j] >= lengths[i][j + 1] -> review.add(original[i++])
                else -> j++
            }
        }
        return WordCheck(heard, review, a.isNotEmpty() && a == b)
    }
}
