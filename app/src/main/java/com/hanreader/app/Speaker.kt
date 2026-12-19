package com.hanreader.app

import android.content.Context
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import com.hanreader.app.reader.Spoken
import com.hanreader.app.reader.bookLabel
import com.hanreader.app.reader.playKokoroAudio
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.*

class Speaker internal constructor(
    context: Context,
    private val playVoice: suspend (String, String, Float) -> Unit
) : TextToSpeech.OnInitListener {
    constructor(context: Context) : this(context, kokoroPlayer(context.applicationContext))

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playing: Job? = null

    private fun language(tag: String) = Languages.ALL.firstOrNull { it.tag == tag }
        ?: Languages.ALL.firstOrNull { Locale.forLanguageTag(it.tag).language == Locale.forLanguageTag(tag).language }

    private fun choice(tag: String) = language(tag)?.let { Kokoro.choice(app, it) }
        ?: Kokoro.Choice(Kokoro.Mode.ANDROID, null)

    internal fun source(tag: String) = choice(tag).bookLabel()
    internal fun usesKokoro(tag: String) = choice(tag).mode != Kokoro.Mode.ANDROID
    internal fun readyFor(tag: String) = usesKokoro(tag) || androidReady
    val ready get() = readyFor(Languages.current.tag)

    private var tts: TextToSpeech? = null
    private var androidReady by mutableStateOf(false)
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
        if (!scope.isActive) return
        androidReady = status == TextToSpeech.SUCCESS
        log("подключён за ${SystemClock.uptimeMillis() - openedAt} мс: " +
            if (androidReady) "SUCCESS ${runCatching { tts?.defaultEngine }.getOrNull()}" else TtsLog.errorName(status))
        if (!androidReady) {
            if (!usesKokoro(Languages.current.tag)) message = "Озвучка Android недоступна"
        }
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
        if (!androidReady || engine == null) {
            log("не готов: готов=$androidReady движок=${engine != null}")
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

    fun speak(text: String, tag: String) = request(listOf(text), tag)

    fun speakAutomatically(word: String, example: String, tag: String, mode: AutoSpeechMode) {
        val items = when (mode) {
            AutoSpeechMode.OFF -> return
            AutoSpeechMode.WORD -> listOf(word)
            AutoSpeechMode.EXAMPLE -> listOf(example)
            AutoSpeechMode.BOTH -> listOf(word, example)
        }
        request(items, tag, automatic = true)
    }

    /** An accepted queue request is not proof that the learner heard the prompt. */
    internal fun listen(text: String, tag: String, finished: (Boolean) -> Unit) =
        request(listOf(text), tag, finished = finished)

    /** A training voice is scoped to one request. Never alter the reader's settings. */
    internal fun listenPractice(text: String, tag: String, voice: String?, finished: (Boolean) -> Unit) =
        request(listOf(text), tag, trainingVoice = voice, finished = finished)

    private fun request(
        texts: List<String>, tag: String, automatic: Boolean = false, trainingVoice: String? = null,
        finished: ((Boolean) -> Unit)? = null
    ) {
        val items = texts.map { it.trim() }.filter { it.isNotEmpty() }
        if (!scope.isActive || items.isEmpty()) {
            finished?.invoke(false)
            return
        }
        stop()
        val selected = choice(tag)
        val route = if (trainingVoice != null && selected.mode != Kokoro.Mode.ANDROID &&
            language(tag)?.let { trainingVoice in Kokoro.voicesFor(it) } == true) {
            selected.copy(voice = trainingVoice)
        } else selected
        log("озвучка $tag · " + route.bookLabel())
        if (route.mode == Kokoro.Mode.ANDROID) {
            if (finished != null) return listenAndroid(items.single(), tag, finished)
            val engine = prepare(tag) ?: return
            items.forEachIndexed { index, item ->
                val result = engine.speak(item,
                    if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                    null, if (automatic) "lexicon-auto-$index" else "lexicon-manual")
                if (result == TextToSpeech.ERROR) message = "Ошибка воспроизведения"
            }
            return
        }
        val language = checkNotNull(language(tag))
        val voice = checkNotNull(route.voice)
        val speed = rate.coerceIn(0.7f, 1.3f)
        playing = scope.launch {
            for (text in items) {
                for (part in Kokoro.parts(Spoken(0, 0, 0, text.length, text))) {
                    val phrase = part.text.trim()
                    if (phrase.isEmpty()) continue
                    ensureActive()
                    try {
                        if (!Kokoro.supports(language, phrase)) throw Kokoro.Failure("текст не подходит для выбранного языка")
                        playVoice(voice, phrase, speed)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        ensureActive()
                        val reason = "Kokoro · " + Kokoro.failure(error).reason
                        if (route.mode != Kokoro.Mode.AUTO) {
                            message = reason
                            finished?.invoke(false)
                            return@launch
                        }
                        val ok = withTimeoutOrNull(125_000L) {
                            suspendCancellableCoroutine<Boolean> { continuation ->
                                listenAndroid(phrase, tag) { if (continuation.isActive) continuation.resume(it) }
                                if (listening != null) message = "$reason. Озвучивает Android"
                            }
                        }
                        ensureActive()
                        if (ok != true) {
                            if (ok == null) stopAndroid()
                            message = "$reason. Android не смог воспроизвести звук"
                            finished?.invoke(false)
                            return@launch
                        }
                        message = "$reason. Фрагмент озвучен через Android"
                    }
                }
            }
            ensureActive()
            finished?.invoke(true)
        }
    }

    private fun listenAndroid(text: String, tag: String, finished: (Boolean) -> Unit) {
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
        playing?.cancel()
        playing = null
        message = ""
        stopAndroid()
    }

    private fun stopAndroid() {
        listening = null
        tts?.stop()
    }

    fun close() {
        log("закрыт")
        stop()
        scope.cancel()
        tts?.shutdown()
        tts = null
    }
}

private fun kokoroPlayer(app: Context): suspend (String, String, Float) -> Unit = { voice, text, speed ->
    val audio = withContext(Dispatchers.IO) { Kokoro.audio(app, voice, text) { isActive } }
    if (withTimeoutOrNull(125_000L) { playKokoroAudio(audio, speed) } != true) {
        throw Kokoro.Failure("не удалось воспроизвести звук")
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
