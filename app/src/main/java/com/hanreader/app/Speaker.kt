package com.hanreader.app

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

class Speaker(context: Context) : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    var ready by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var rate: Float = 1.0f
    private val openedAt = SystemClock.uptimeMillis()

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var listeningId = 0L
    private var listening: ((Boolean) -> Unit)? = null

    private fun finishListening(id: String?, success: Boolean) {
        if (id?.startsWith("listen-") != true) return
        main.post {
            if (id == "listen-$listeningId") {
                val callback = listening
                listening = null
                callback?.invoke(success)
            }
        }
    }

    init {
        log("подключение")
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        log("подключён за ${SystemClock.uptimeMillis() - openedAt} мс: " +
            if (ready) "SUCCESS ${runCatching { tts?.defaultEngine }.getOrNull()}" else TtsLog.errorName(status))
        if (!ready) message = "Озвучка Android недоступна"
        else tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = log("← onStart $utteranceId")
            override fun onDone(utteranceId: String?) {
                log("← onDone $utteranceId")
                finishListening(utteranceId, true)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                log("← onError $utteranceId ${TtsLog.errorName(errorCode)}")
                finishListening(utteranceId, false)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                log("← onError $utteranceId (без кода)")
                finishListening(utteranceId, false)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                log("← onStop $utteranceId прерван=$interrupted")
                finishListening(utteranceId, false)
            }
        })
    }

    private fun log(event: String) = TtsLog.add("SPK", event)

    private fun prepare(tag: String): TextToSpeech? {
        val engine = tts
        if (!ready || engine == null) {
            log("не готов: готов=$ready движок=${engine != null}")
            message = "Озвучка ещё не готова"
            return null
        }
        if (!engine.useSpeechLanguage(Locale.forLanguageTag(tag))) {
            log("нет голоса для $tag: ${TtsLog.voice(engine)}")
            message = "Нет голоса для этого языка. Установи его в настройках Android"
            return null
        }
        engine.setSpeechRate(rate.coerceIn(0.7f, 1.3f))
        message = ""
        return engine
    }

    fun speak(text: String, tag: String) {
        val engine = prepare(tag) ?: return
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lexicon-manual")
        log("speak ${TtsLog.snippet(text)}: ${if (result == TextToSpeech.SUCCESS) "SUCCESS" else TtsLog.errorName(result)}")
        if (result == TextToSpeech.ERROR) {
            message = "Ошибка воспроизведения"
        }
    }

    fun speakAutomatically(
        word: String, example: String, tag: String, mode: AutoSpeechMode
    ) {
        if (mode == AutoSpeechMode.OFF) return
        val engine = prepare(tag) ?: return
        val items = when (mode) {
            AutoSpeechMode.OFF -> emptyList()
            AutoSpeechMode.WORD -> listOf(word)
            AutoSpeechMode.EXAMPLE -> listOf(example)
            AutoSpeechMode.BOTH -> listOf(word, example)
        }.filter { it.isNotBlank() }
        items.forEachIndexed { index, item ->
            val result = engine.speak(
                item,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null, "lexicon-auto-" + index
            )
            log("автоозвучка ${TtsLog.snippet(item)}: ${if (result == TextToSpeech.SUCCESS) "SUCCESS" else TtsLog.errorName(result)}")
            if (result == TextToSpeech.ERROR) message = "Ошибка автоозвучки"
        }
    }

    /** An accepted queue request is not proof that the learner heard the prompt. */
    internal fun listen(text: String, tag: String, finished: (Boolean) -> Unit) {
        val engine = prepare(tag)
        if (engine == null) {
            finished(false)
            return
        }
        val id = "listen-${++listeningId}"
        listening = finished
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            finishListening(id, false)
        }
    }

    fun stop() {
        listening = null
        tts?.stop()
    }

    fun close() {
        log("закрыт")
        stop()
        tts?.shutdown()
        tts = null
    }
}

internal fun TextToSpeech.useSpeechLanguage(locale: Locale): Boolean {
    val voiceLocale = voice?.locale
    // setLanguage replaces the current voice with the default voice for that locale.
    if (voiceLocale == locale) return true
    val acceptsRegionalVoice = locale.language == "en" || locale.language == "es"
    if (acceptsRegionalVoice && voiceLocale?.language == locale.language) return true
    if (locale == Locale.SIMPLIFIED_CHINESE && voiceLocale != null &&
        (voiceLocale.language == "zh" || voiceLocale.language == "cmn") &&
        voiceLocale.script != "Hant" &&
        (voiceLocale.country == "CN" || voiceLocale.country.isEmpty() && voiceLocale.script == "Hans")
    ) return true
    if (setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) return true
    if (!acceptsRegionalVoice) return false
    return voices.orEmpty()
        .filter { it.locale.language == locale.language && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
        .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
        .any { setVoice(it) == TextToSpeech.SUCCESS }
}
