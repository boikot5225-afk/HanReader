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

internal fun hasVoiceExample(word: String, example: String) =
    example.isNotBlank() && example.trim() != word.trim()

class Speaker internal constructor(
    context: Context,
    private val playVoice: suspend (String, String, Float, () -> Unit) -> Unit
) : TextToSpeech.OnInitListener {
    constructor(context: Context) : this(context, kokoroPlayer(context.applicationContext))
    internal constructor(context: Context, playVoice: suspend (String, String, Float) -> Unit) :
        this(context, { voice, text, rate, _ -> playVoice(voice, text, rate) })

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var playing: Job? = null
    private class CardQueue(val tag: String, val route: Kokoro.Choice, val speed: Float, val items: ArrayDeque<String>) {
        var text = items.first()
        var started = false
        var failed = false
    }
    private var cardQueue: CardQueue? = null

    private fun language(tag: String) = Languages.ALL.firstOrNull { it.tag == tag }
        ?: Languages.ALL.firstOrNull { Locale.forLanguageTag(it.tag).language == Locale.forLanguageTag(tag).language }

    private fun choice(tag: String) = language(tag)?.let { Kokoro.choice(app, it) }
        ?: Kokoro.Choice(Kokoro.Mode.ANDROID, null)

    internal fun source(tag: String) = choice(tag).bookLabel()
    internal fun usesKokoro(tag: String) = choice(tag).mode != Kokoro.Mode.ANDROID
    internal fun readyFor(tag: String) = usesKokoro(tag) || androidReady
    val ready get() = readyFor(Languages.current.tag)

    private var tts: TextToSpeech? = null
    private val androidInitialized = CompletableDeferred<Unit>()
    private var androidReady by mutableStateOf(false)
    var message by mutableStateOf("")
        private set
    internal var preparing by mutableStateOf(false)
        private set
    internal val status get() = if (preparing) "Kokoro · Готовлю звук…" else message
    var rate: Float = 1.0f
    private val openedAt = SystemClock.uptimeMillis()

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var cardUtteranceId = 0L
    private val androidCards = mutableSetOf<String>()
    private var listeningId = 0L
    private var listening: ((Boolean) -> Unit)? = null

    private fun finishUtterance(id: String?, success: Boolean) {
        if (id == null) return
        main.post {
            if (id == "listen-$listeningId") {
                val callback = listening
                listening = null
                callback?.invoke(success)
            } else if (androidCards.remove(id) && !success) {
                message = "Android не смог воспроизвести звук"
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
                finishUtterance(utteranceId, true)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                log("← onError $utteranceId ${TtsLog.errorName(errorCode)}")
                finishUtterance(utteranceId, false)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                log("← onError $utteranceId (без кода)")
                finishUtterance(utteranceId, false)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                log("← onStop $utteranceId прерван=$interrupted")
                finishUtterance(utteranceId, false)
            }
        })
        androidInitialized.complete(Unit)
    }

    private fun log(event: String) = TtsLog.add("SPK", event)

    private fun prepare(tag: String): TextToSpeech? {
        val engine = tts
        if (!androidReady || engine == null) {
            log("не готов: готов=$androidReady движок=${engine != null}")
            message = "Озвучка Android недоступна"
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

    // ～ほうがいい: the mark of a construction is no part of its sound (a voice says «から»).
    fun speak(text: String, tag: String) = request(listOf(text.removePrefix("～")), tag)

    fun speakAutomatically(word: String, example: String, tag: String, mode: AutoSpeechMode) {
        val sentence = example.takeIf { hasVoiceExample(word, it) }
        val items = when (mode) {
            AutoSpeechMode.OFF -> return
            AutoSpeechMode.WORD -> listOf(word)
            AutoSpeechMode.EXAMPLE -> listOfNotNull(sentence)
            AutoSpeechMode.BOTH -> listOfNotNull(word, sentence)
        }
        request(items, tag, automatic = true)
    }

    /** In BOTH mode, an example may only join the word once the learner reveals it. */
    internal fun speakRevealedExample(word: String, example: String, tag: String) {
        if (!hasVoiceExample(word, example)) return
        request(listOf(example), tag, automatic = true, afterWord = word.trim())
    }

    /** An accepted queue request is not proof that the learner heard the prompt. */
    internal fun listen(text: String, tag: String, finished: (Boolean) -> Unit) =
        request(listOf(text), tag, finished = finished)

    /** A training voice is scoped to one request. Never alter the reader's settings. */
    internal fun listenPractice(text: String, tag: String, voice: String?, finished: (Boolean) -> Unit) =
        request(listOf(text), tag, trainingVoice = voice, finished = finished)

    private fun request(
        texts: List<String>, tag: String, automatic: Boolean = false, trainingVoice: String? = null,
        finished: ((Boolean) -> Unit)? = null, afterWord: String? = null
    ) {
        val items = texts.map { it.trim() }.filter { it.isNotEmpty() }
        if (!scope.isActive || items.isEmpty()) {
            finished?.invoke(false)
            return
        }
        val selected = choice(tag)
        val route = if (trainingVoice != null && selected.mode != Kokoro.Mode.ANDROID &&
            language(tag)?.let { trainingVoice in Kokoro.voicesFor(it) } == true) {
            selected.copy(voice = trainingVoice)
        } else selected
        val speed = rate.coerceIn(0.7f, 1.3f)
        val current = cardQueue
        if (finished == null && current != null &&
            current.tag == tag && current.route == route && current.speed == speed) {
            if (afterWord == current.text && current.failed) return
            if (playing?.isActive == true) {
                // Repeated taps before MediaPlayer starts must not discard an in-flight download.
                if (!automatic && !current.started && current.text == items.singleOrNull()) return
                if (afterWord == current.text) {
                    current.items.addLast(items.single())
                    return
                }
            }
        }
        // Revealing an answer must never interrupt a separate listening assessment.
        if (afterWord != null && current == null && (listening != null || playing?.isActive == true)) return
        val appendAndroid = afterWord != null && route.mode == Kokoro.Mode.ANDROID && listening == null &&
            androidCards.isNotEmpty() && current?.text == afterWord && current.tag == tag && current.route == route
        if (!appendAndroid) stop()
        log("озвучка $tag · " + route.bookLabel())
        val remaining = ArrayDeque(items)
        // Listening tasks own a completion callback. Never merge one with a card tap.
        val card = if (finished == null) CardQueue(tag, route, speed, remaining) else null
        cardQueue = card
        if (route.mode == Kokoro.Mode.ANDROID && androidInitialized.isCompleted)
            return playAndroid(items, tag, appendAndroid, finished)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (route.mode == Kokoro.Mode.ANDROID) {
                if (awaitAndroid()) {
                    ensureActive()
                    playAndroid(remaining, tag, appendAndroid, finished)
                } else finished?.invoke(false)
                return@launch
            }
            val language = checkNotNull(language(tag))
            val voice = checkNotNull(route.voice)
            while (remaining.isNotEmpty()) {
                val text = remaining.removeFirst()
                card?.text = text
                card?.started = false
                for (part in Kokoro.parts(Spoken(0, 0, 0, text.length, text))) {
                    val phrase = part.text.trim()
                    if (phrase.isEmpty()) continue
                    ensureActive()
                    try {
                        if (!Kokoro.supports(language, phrase)) throw Kokoro.Failure("текст не подходит для выбранного языка")
                        if (card == null) playVoice(voice, phrase, speed) {}
                        else playCard(card, voice, phrase)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        ensureActive()
                        card?.started = true
                        val reason = "Kokoro · " + Kokoro.failure(error).reason
                        if (route.mode != Kokoro.Mode.AUTO) {
                            card?.failed = true
                            message = reason
                            finished?.invoke(false)
                            return@launch
                        }
                        val ok = withTimeoutOrNull(125_000L) {
                            if (!awaitAndroid()) return@withTimeoutOrNull false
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
        playing = job
        job.start()
    }

    private suspend fun playCard(card: CardQueue, voice: String, phrase: String) = coroutineScope {
        val notice = launch {
            delay(350)
            if (cardQueue === card) preparing = true
        }
        fun started() {
            notice.cancel()
            card.started = true
            if (cardQueue === card) preparing = false
        }
        try { playVoice(voice, phrase, card.speed, ::started) }
        finally { started() }
    }

    // Initialization belongs to the engine; only the active request may wait for it.
    private suspend fun awaitAndroid(): Boolean {
        if (androidInitialized.isCompleted || withTimeoutOrNull(350) { androidInitialized.await() } != null) return true
        message = "Готовлю голос Android…"
        if (withTimeoutOrNull(15_000) { androidInitialized.await() } != null) return true
        message = "Android не успел запустить голос. Попробуй ещё раз"
        return false
    }

    private fun playAndroid(items: List<String>, tag: String, append: Boolean, finished: ((Boolean) -> Unit)?) {
        if (finished != null) return listenAndroid(items.single(), tag, finished)
        val engine = prepare(tag) ?: return
        items.forEachIndexed { index, item ->
            val id = "card-${++cardUtteranceId}"
            androidCards.add(id)
            val result = engine.speak(item,
                if (index == 0 && !append) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
            if (result == TextToSpeech.ERROR) {
                androidCards.remove(id)
                message = "Android не смог воспроизвести звук"
            }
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
            finishUtterance(id, false)
        }
    }

    fun stop() {
        cardQueue = null
        preparing = false
        playing?.cancel()
        playing = null
        message = ""
        stopAndroid()
    }

    private fun stopAndroid() {
        if (listening == null && androidCards.isEmpty()) return
        listening = null
        androidCards.clear()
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

private fun kokoroPlayer(app: Context): suspend (String, String, Float, () -> Unit) -> Unit = { voice, text, speed, started ->
    val audio = withContext(Dispatchers.IO) { Kokoro.audio(app, voice, text) { isActive } }
    if (withTimeoutOrNull(125_000L) { playKokoroAudio(audio, speed, started) } != true) {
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
