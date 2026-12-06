package com.hanreader.app

import android.content.Context
import android.speech.tts.TextToSpeech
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

    init { tts = TextToSpeech(context.applicationContext, this) }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS
        if (!ready) message = "Озвучка Android недоступна"
    }

    private fun prepare(tag: String): TextToSpeech? {
        val engine = tts
        if (!ready || engine == null) {
            message = "Озвучка ещё не готова"
            return null
        }
        if (!engine.useSpeechLanguage(Locale.forLanguageTag(tag))) {
            message = "Нет голоса для этого языка. Установи его в настройках Android"
            return null
        }
        engine.setSpeechRate(rate.coerceIn(0.7f, 1.3f))
        message = ""
        return engine
    }

    fun speak(text: String, tag: String) {
        val engine = prepare(tag) ?: return
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lexicon-manual") ==
            TextToSpeech.ERROR
        ) {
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
            if (engine.speak(
                item,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null, "lexicon-auto-" + index
            ) == TextToSpeech.ERROR) message = "Ошибка автоозвучки"
        }
    }

    fun stop() { tts?.stop() }

    fun close() {
        tts?.stop()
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
