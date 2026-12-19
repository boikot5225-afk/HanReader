package com.hanreader.app.reader

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.lang.Languages
import com.hanreader.app.TtsLog
import com.hanreader.app.useSpeechLanguage
import com.hanreader.app.zh.TokenKind
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.*

/** A sentence to read aloud: characters [start, end) of paragraph [block] in chapter [chapter]. */
data class Spoken(val chapter: Int, val block: Int, val start: Int, val end: Int, val text: String)

object Sentences {
    private const val CLOSING = "”’」』\")）"

    /** The chapter's sentences in reading order; headings count as one sentence, empty ones are skipped. */
    fun of(chapter: ChapterContent, language: LanguageInfo = Languages.current): List<Spoken> {
        val sentenceEnd = language.sentenceEnd.replace("\n", "")
        val out = ArrayList<Spoken>()
        for ((bi, b) in chapter.blocks.withIndex()) {
            if (b !is ReaderBlock.Text) continue
            val text = b.text
            var s = 0
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if ((c in sentenceEnd && ends(text, i)) || c == '\n') {
                    var e = i + 1
                    while (e < text.length && (text[e] in sentenceEnd || text[e] in CLOSING)) e++
                    add(out, chapter.index, bi, text, s, e)
                    s = e
                    i = e
                } else i++
            }
            add(out, chapter.index, bi, text, s, text.length)
        }
        return out
    }

    internal fun ends(text: String, i: Int): Boolean = com.hanreader.app.lang.SentenceBoundary.ends(text, i)

    private fun add(out: MutableList<Spoken>, chapter: Int, block: Int, text: String, from: Int, to: Int) {
        var s = from
        var e = to
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        // Something to say: a letter or a character, not punctuation alone.
        if (s < e && (s until e).any { text[it].isLetterOrDigit() }) out += Spoken(chapter, block, s, e, text.substring(s, e))
    }

    /** The sentence to start from at character [char] of paragraph [block]: the one holding it, or the next. */
    fun startAt(list: List<Spoken>, block: Int, char: Int): Int {
        val i = list.indexOfFirst { it.block > block || (it.block == block && it.end > char) }
        return if (i < 0) list.size else i
    }

    internal fun fromPosition(sentence: Spoken, char: Int): Spoken {
        if (char !in (sentence.start + 1) until sentence.end) return sentence
        val tail = sentence.text.substring(char - sentence.start).trimStart()
        if (tail.isEmpty()) return sentence
        return sentence.copy(start = sentence.end - tail.length, text = tail)
    }

    internal fun untilPosition(sentence: Spoken, char: Int): Spoken {
        if (char !in (sentence.start + 1) until sentence.end) return sentence
        return sentence.copy(end = char, text = sentence.text.substring(0, char - sentence.start))
    }
}

internal enum class SpeechMode(val title: String) {
    CONTINUOUS("Непрерывно"), SINGLE("Одно предложение")
}

/**
 * Reads a chapter aloud with Android's speech synthesis, one sentence at a time, so the screen
 * always knows which sentence (and which word) is being spoken.
 *
 * Normally each sentence is recorded to a file and played back: the next sentences are recorded
 * while the current one plays (no silence between them), the speed changes at once, and the word
 * highlight follows the audio position. When an engine cannot record, sentences are spoken directly.
 * A sentence finished moves on to the next; the chapter's end asks the screen for the next one.
 */
@Stable
class ReadAloud internal constructor(
    context: Context,
    private val trackAudio: Boolean = true,
    private val language: LanguageInfo = Languages.current
) {
    private val app = context.applicationContext
    private val prefs = context.applicationContext.getSharedPreferences("read_aloud_${language.tag}", Context.MODE_PRIVATE)
    // The previous global values are a starting point for each language. Writes only affect its own file.
    private val legacyPrefs = context.applicationContext.getSharedPreferences("read_aloud", Context.MODE_PRIVATE)
    private val legacyMode = legacyPrefs.getString("mode", null)
    private val main = Handler(Looper.getMainLooper())
    private var engineGeneration = 0
    private var tts: TextToSpeech? = openEngine()
    private var ready = false
    private var pendingSpeak = false
    private var reconnectOnResume = false
    private val cacheDir = context.applicationContext.cacheDir
    private val audioCallbacks = Any()
    private val speechTimeout = Any()
    private val speechRequests = ConcurrentHashMap<String, SpeechRequestLog>()
    private var directRequestId: String? = null
    private var audioPlayer: MediaPlayer? = null
    private var audioTimeline: SpeechTimeline? = null
    private var chapterBlocks: List<ReaderBlock> = emptyList()
    private var canTrackAudio = trackAudio
    private var recordingFailed = false
    private val voiceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private fun selectedVoice() = if (trackAudio) Kokoro.choice(app, language) else null
    private var selection by mutableStateOf(selectedVoice())
    internal val bookSource get() = selection?.bookLabel() ?: "Android"
    internal var followVoice by mutableStateOf(prefs.getBoolean("follow_voice", true))
        private set

    internal fun changeFollow(enabled: Boolean) {
        followVoice = enabled
        prefs.edit().putBoolean("follow_voice", enabled).apply()
    }

    private val remote get() = selection?.takeUnless { it.mode == Kokoro.Mode.ANDROID }?.voice
    private var fallback = false
    internal var voiceStatus by mutableStateOf("")
        private set
    private fun resetFallback() {
        fallback = false
        voiceStatus = remote?.substringAfter('_')?.replaceFirstChar { it.uppercase() } ?: "Android"
        message = ""
    }

    private fun supportsKokoro(text: String) = Kokoro.supports(language, text)

    internal fun voiceChanged() {
        if (active) offset = if (listening == null) restartOffset() else null
        // A voice change while answering should not drop the pending transition or replay the answer.
        if (listening == null || pendingIndex == null) clearPractice()
        releasePlayer()
        discardClips()
        generation++
        tts?.stop()
        selection = selectedVoice()
        resetFallback()
        if (active && remote != null && sentences.any { it.text.length > 180 }) {
            val at = sentences.getOrNull(index)
            sentences = sentences.flatMap(Kokoro::parts)
            total = sentences.size
            index = if (at == null) total else Sentences.startAt(sentences, at.block, offset ?: at.start)
            current = sentences.getOrNull(index)
        }
        recordingFailed = false
        canTrackAudio = trackAudio
        if (playing && !practicePause) speakCurrent()
    }
    private val media = ReadAloudMedia(context, this)

    /** Recorded sentences: the one playing and the next ones, by utterance id. */
    private class Clip(val index: Int, val speech: Spoken, val id: String, val file: File, val rate: Float,
                       val words: List<IntRange>) {
        val requestedAt = SystemClock.uptimeMillis()
        var sampleRate = 0
        val markers = ArrayList<SpeechMarker>()
        var usableMarkers = true
        var ready = false
        var reportedStuck = false
        var download: Job? = null
    }
    private val clips = LinkedHashMap<String, Clip>()
    private var clipSerial = 0
    /** The recording the current sentence waits for or plays. */
    private var currentClip: Clip? = null

    /** Reading is on (the player is shown), playing or paused. */
    var active by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    /** The part of the current sentence sent to the voice. */
    var current by mutableStateOf<Spoken?>(null)
        private set
    /** A sentence does not become visible until Android starts playing it. */
    var audible by mutableStateOf<Spoken?>(null)
        private set
    /** Characters of the word being spoken inside [audible]'s paragraph. */
    var word by mutableStateOf<IntRange?>(null)
        private set
    /** Retained when the voice's subsequent word markers become unusable. */
    internal var confirmedOffset by mutableStateOf<Int?>(null)
        private set
    internal var estimatedTracking by mutableStateOf(false)
        private set
    internal val estimatesSpeechWords = language != Languages.ENGLISH && language != Languages.SPANISH
    internal val canRetry get() = active && !playing && message.isNotBlank()
    private var shownMessage by mutableStateOf("")
    var message: String
        get() = shownMessage
        private set(value) {
            if (value.isNotEmpty() && value != shownMessage) log("СООБЩЕНИЕ: $value")
            shownMessage = value
        }
    var rate by mutableFloatStateOf(prefs.getFloat("rate", legacyPrefs.getFloat("rate", 1.0f)))
        private set
    internal var mode by mutableStateOf(SpeechMode.entries.firstOrNull { it.name == prefs.getString("mode", legacyMode) }
        ?: SpeechMode.CONTINUOUS)
        private set
    /** The repeat button: the current sentence is heard again [repetitions] times (0: until the button is off). */
    internal var repeat by mutableStateOf(prefs.getBoolean("repeat", legacyPrefs.getBoolean("repeat", legacyMode == "REPEAT")))
        private set
    internal var repetitions by mutableStateOf(prefs.getInt("repetitions", legacyPrefs.getInt("repetitions", 3))
        .takeIf { it in REPETITIONS } ?: 3)
        private set
    /** Silence between sentences in continuous reading. */
    internal var pauseSeconds by mutableStateOf(prefs.getInt("sentence_pause", legacyPrefs.getInt("sentence_pause", 0))
        .takeIf { it in PAUSES } ?: 0)
        private set
    /** Silence before a sentence is repeated. */
    internal var repeatPauseSeconds by mutableStateOf(prefs.getInt("pause_seconds", legacyPrefs.getInt("pause_seconds", 1))
        .takeIf { it in PAUSES } ?: 1)
        private set
    internal var practicePause by mutableStateOf(false)
        private set
    internal var sentenceFinished by mutableStateOf(false)
        private set
    internal var listening by mutableStateOf<ListeningPractice?>(null)
        private set
    internal val mediaText: String get() = if (listening == null) current?.text.orEmpty()
        else "Аудирование · фраза ${position + 1} из $total"
    /** The sentence being read (from 0) and how many the chapter has. */
    var position by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    /** Sleep timer: minutes chosen (0 off, [SLEEP_CHAPTER] at the chapter's end) and when it pauses ([SystemClock.uptimeMillis]). */
    internal var sleepMinutes by mutableIntStateOf(0)
        private set
    internal var sleepAt by mutableStateOf<Long?>(null)
        private set
    private var stopAfterSentence = false
    private val sleepCallbacks = Any()

    /** The book being read: shown on the lock screen and in the notification. */
    var title: String = ""

    /** Called when the chapter's last sentence is done: load the next chapter and call [start] again. */
    var onChapterEnd: (() -> Unit)? = null
    /** First source offset on the following page, if it starts in the same paragraph. */
    internal var nextSpeechPageStart: ((Spoken) -> Int?)? = null

    private var sentences: List<Spoken> = emptyList()
    private var index = 0
        set(value) { field = value; position = value }
    private var offset: Int? = null
    private var completedPasses = 0
    private var pendingIndex: Int? = null
    private val practiceCallbacks = Any()
    // Callbacks of a directly spoken utterance that was replaced (pause, skip) are ignored.
    private var generation = 0
    private var retriedDirectSpeech = false
    private var recoveryChunkLimit: Int? = null
    private val markerCallbacks = Any()
    private var startedAt: Long? = null
    private var sampleRate = 0
    private var lastMarker: SpeechMarker? = null
    private var hasUsableFrames = true
    private val waitingMarkers = ArrayDeque<SpeechMarker>()
    private var directWords: List<IntRange> = emptyList()

    val chapterIndex: Int? get() = sentences.firstOrNull()?.chapter

    private fun openEngine(): TextToSpeech {
        val connection = ++engineGeneration
        val openedAt = SystemClock.uptimeMillis()
        var answered = false
        log("движок #$connection: подключение")
        main.postDelayed({
            if (!answered && connection == engineGeneration && tts != null)
                log("движок #$connection: нет ответа на подключение за ${ENGINE_SILENT_LOG_MS / 1000} с ${state()}")
        }, ENGINE_SILENT_LOG_MS)
        return TextToSpeech(app) { status ->
            main.post {
                answered = true
                val engine = tts
                log("движок #$connection: подключён за ${SystemClock.uptimeMillis() - openedAt} мс, " +
                    "статус ${if (status == TextToSpeech.SUCCESS) "SUCCESS" else TtsLog.errorName(status)}" +
                    (if (connection != engineGeneration || engine == null) " — устарел, пропущен" else
                        ", ${runCatching { engine.defaultEngine }.getOrNull()}, ${TtsLog.voice(engine)}, ждёт речи=$pendingSpeak"))
                if (tts == null || connection != engineGeneration) return@post
                ready = status == TextToSpeech.SUCCESS
                if (!ready) {
                    if (remote != null && !pendingSpeak) return@post
                    if (active) pause()
                    reconnectOnResume = true
                    message = "Не удалось подключиться к озвучке Android. Нажми ▶, чтобы повторить."
                    return@post
                }
                reconnectOnResume = false
                tts?.setOnUtteranceProgressListener(listener)
                if (pendingSpeak) speakCurrent(retrying = retriedDirectSpeech)
            }
        }
    }

    /** Starts reading [chapter] at character [char] of paragraph [block] (mid-sentence: from that word). */
    fun start(chapter: ChapterContent, block: Int, char: Int) = begin(chapter, block, char, fromWord = true)

    /** Starts reading [chapter] from the beginning of the sentence holding character [char] of paragraph [block]. */
    fun startSentence(chapter: ChapterContent, block: Int, char: Int) = begin(chapter, block, char, fromWord = false)

    /** Use the chosen book voice, but don't overwrite regular repeat, pause or reading preferences. */
    internal fun startListening(chapter: ChapterContent, block: Int, char: Int): Boolean {
        val parts = Sentences.of(chapter, language).flatMap(Kokoro::parts)
            .filter { s -> s.text.any { it.isLetterOrDigit() } }
        if (parts.isEmpty()) return false
        if (active) stop()
        nextSpeechPageStart = null
        val start = Sentences.startAt(parts, block, char).coerceAtMost(parts.lastIndex)
        begin(chapter, block, char, false, ListeningPractice(parts, start))
        return true
    }

    private fun begin(chapter: ChapterContent, block: Int, char: Int, fromWord: Boolean,
                      practice: ListeningPractice? = null) {
        clearPractice()
        listening = practice
        if (!active) selection = selectedVoice()
        resetFallback()
        if (chapterBlocks !== chapter.blocks) discardClips()
        canTrackAudio = trackAudio && !recordingFailed
        chapterBlocks = chapter.blocks
        sentences = practice?.fragments ?: Sentences.of(chapter, language).let { lines ->
            if (remote != null) lines.flatMap(Kokoro::parts) else lines
        }
        total = sentences.size
        index = practice?.position ?: Sentences.startAt(sentences, block, char)
        offset = char.takeIf { fromWord && sentences.getOrNull(index)?.block == block }
        log("старт: глава ${chapter.index}, предложение $index/$total, запись=$canTrackAudio" +
            (if (recordingFailed) " (запись отключена после сбоя)" else ""))
        active = true
        message = ""
        if (!takeFocus()) return
        playing = true
        speakCurrent()
    }

    fun pause() {
        log("пауза ${state()}")
        main.removeCallbacksAndMessages(practiceCallbacks)
        practicePause = false
        offset = restartOffset()
        playing = false
        pendingSpeak = false
        media.paused()
        val prepared = audioPlayer
        if (prepared != null && audioTimeline != null) {
            main.removeCallbacksAndMessages(audioCallbacks)
            if (runCatching { prepared.pause() }.isSuccess) { publish(); return }
        }
        if (currentClip == null) {
            generation++
            resetMarkerTiming()
            tts?.stop()
            // Recordings of the next sentences were cancelled with the speech.
            dropUnfinishedClips()
        }
        releasePlayer()
        publish()
    }

    fun resume() {
        log("продолжить ${state()}")
        if (!active || playing) return
        message = ""
        if (!takeFocus()) return
        playing = true
        val prepared = audioPlayer
        val timeline = audioTimeline
        val clip = currentClip
        if (prepared != null && timeline != null && clip != null) {
            try {
                applySpeed(prepared, clip)
                prepared.start()
                followPlayer(prepared, clip, timeline)
                // A queued clip may have completed while the dictionary was open.
                prefetch()
                publish()
                return
            } catch (_: IllegalStateException) {
                releasePlayer()
            }
        }
        val next = pendingIndex
        if (next == null) speakCurrent() else advanceTo(next)
    }

    fun toggle() = if (playing) pause() else resume()

    fun next() = move(1)
    fun previous() = move(-1)

    internal fun repeatListening(count: Int) {
        val practice = listening ?: return
        if (count !in 1..minOf(3, practice.position + 1)) return
        practice.loopLast(count)
        index = checkNotNull(practice.loop).first
        replaySentence()
    }

    internal fun endListeningLoop() {
        val practice = listening ?: return
        practice.cancelLoop()
        if (pendingIndex == null) return
        if (!playing && practice.mode != ListeningMode.CHECK && !practice.atEnd) pendingIndex = practice.next
        else afterPass()
    }

    private fun move(by: Int) {
        log(if (by > 0) "следующее предложение" else "предыдущее предложение")
        if (!active || index !in sentences.indices) return
        val next = index + by
        if (next !in sentences.indices) return
        clearPractice()
        resetFallback()
        index = next
        listening?.cancelLoop()
        listening?.enter(next)
        offset = null
        if (playing) speakCurrent() else {
            releasePlayer()
            currentClip = null
            current = sentences[index]
            audible = null
            word = null
            confirmedOffset = null
            publish()
        }
    }

    fun stop() {
        if (active) log("стоп ${state()}")
        listening = null
        clearPractice()
        setSleep(0)
        active = false
        playing = false
        current = null
        audible = null
        word = null
        confirmedOffset = null
        offset = null
        pendingSpeak = false
        generation++
        releasePlayer()
        discardClips()
        resetMarkerTiming()
        tts?.stop()
        chapterBlocks = emptyList()
        publish()
    }

    /** Speech rate, 0.5..2 (1 = the engine's normal speed); a recorded sentence changes speed at once. */
    fun changeRate(value: Float) {
        rate = value.coerceIn(0.5f, 2f)
        log("скорость $rate")
        prefs.edit().putFloat("rate", rate).apply()
        val player = audioPlayer
        val clip = currentClip
        if (player != null && clip != null) {
            if (playing) applySpeed(player, clip)
        } else if (playing && !practicePause && currentClip == null && audible != null) {
            // Direct speech cannot change speed mid-way: say the rest of the sentence again at the new speed.
            offset = restartOffset()
            speakCurrent()
        }
    }

    internal fun changePractice(mode: SpeechMode = this.mode, repetitions: Int = this.repetitions,
        pauseSeconds: Int = this.pauseSeconds, repeatPauseSeconds: Int = this.repeatPauseSeconds) {
        require(repetitions in REPETITIONS && pauseSeconds in PAUSES && repeatPauseSeconds in PAUSES)
        this.mode = mode
        this.repetitions = repetitions
        this.pauseSeconds = pauseSeconds
        this.repeatPauseSeconds = repeatPauseSeconds
        prefs.edit().putString("mode", mode.name).putInt("repetitions", repetitions)
            .putInt("sentence_pause", pauseSeconds).putInt("pause_seconds", repeatPauseSeconds).apply()
        replan()
    }

    /** The repeat button. Turned off between repeats, reading goes on to the next sentence. */
    internal fun toggleRepeat() {
        repeat = !repeat
        prefs.edit().putBoolean("repeat", repeat).apply()
        replan()
    }

    // Settings changed between two passes: decide again what comes next.
    private fun replan() {
        if (pendingIndex != null && index in sentences.indices) afterPass()
    }

    internal fun replaySentence() = restartSentence(withoutText = false)

    internal fun replayWithoutText(at: Int) {
        // Echo may have advanced between composing the button and receiving the tap.
        if (index != at || listening?.visible != true) return
        restartSentence(withoutText = true)
    }

    private fun restartSentence(withoutText: Boolean) {
        if (!active || index !in sentences.indices) return
        log("предложение с начала")
        resetFallback()
        clearPractice()
        listening?.restart(index, withoutText)
        offset = null
        message = ""
        if (!takeFocus()) return
        playing = true
        speakCurrent()
    }

    /** Pauses after [minutes] (at the end of the sentence then playing), at the chapter's end ([SLEEP_CHAPTER]) or never (0). */
    internal fun setSleep(minutes: Int) {
        main.removeCallbacksAndMessages(sleepCallbacks)
        stopAfterSentence = false
        sleepMinutes = minutes
        sleepAt = null
        if (minutes > 0) {
            val at = SystemClock.uptimeMillis() + minutes * 60_000L
            sleepAt = at
            main.postAtTime({
                sleepAt = null
                sleepMinutes = 0
                log("таймер сна сработал")
                if (playing) {
                    val next = pendingIndex
                    if (practicePause && next != null) finishPractice(next) else stopAfterSentence = true
                }
            }, sleepCallbacks, at)
        }
    }

    private fun clearPractice() {
        main.removeCallbacksAndMessages(practiceCallbacks)
        pendingIndex = null
        practicePause = false
        sentenceFinished = false
        completedPasses = 0
        recoveryChunkLimit = null
    }

    private fun advanceTo(next: Int) {
        main.removeCallbacksAndMessages(practiceCallbacks)
        practicePause = false
        sentenceFinished = false
        pendingIndex = null
        if (next != index) {
            completedPasses = 0
            recoveryChunkLimit = null
        }
        resetFallback()
        index = next
        listening?.enter(next)
        offset = null
        speakCurrent()
    }

    private fun finishPractice(next: Int) {
        main.removeCallbacksAndMessages(practiceCallbacks)
        pendingIndex = next
        practicePause = false
        sentenceFinished = true
        playing = false
        media.paused()
        publish()
    }

    private fun waitBefore(next: Int, seconds: Int) {
        if (seconds == 0) {
            advanceTo(next)
            return
        }
        main.removeCallbacksAndMessages(practiceCallbacks)
        pendingIndex = next
        practicePause = true
        main.postAtTime({
            if (playing && practicePause) advanceTo(next)
        }, practiceCallbacks, SystemClock.uptimeMillis() + seconds * 1000L)
    }

    /** The sentence was heard to its end once more. */
    private fun finishPass() {
        log("предложение $index дочитано")
        if (currentClip == null) generation++
        resetMarkerTiming()
        completedPasses++
        listening?.completed()
        afterPass()
    }

    private fun afterPass() {
        val practice = listening
        if (practice != null) {
            // End at this chapter even for continuous audio. Only an explicit play restarts it.
            if (practice.reviewing || practice.atEnd || (practice.mode == ListeningMode.CHECK && practice.loop == null))
                finishPractice(practice.next)
            else waitBefore(practice.next, practice.waitSeconds)
            return
        }
        val again = shouldRepeat()
        val next = if (again) index else index + 1
        when {
            stopAfterSentence -> { stopAfterSentence = false; finishPractice(next) }
            !again && mode == SpeechMode.SINGLE -> finishPractice(next)
            !playing -> { pendingIndex = next; sentenceFinished = false }
            again -> waitBefore(next, repeatPauseSeconds)
            next < sentences.size -> waitBefore(next, pauseSeconds)
            else -> advanceTo(next)
        }
    }

    private fun shouldRepeat() = repeat && (repetitions == 0 || completedPasses < repetitions)

    fun close() {
        log("закрыт экран чтения")
        stop()
        voiceScope.cancel()
        media.release()
        tts?.shutdown()
        tts = null
    }

    private fun takeFocus(): Boolean {
        if (media.requestFocus()) return true
        log("аудиофокус не выдан")
        message = "Звук занят другим приложением"
        playing = false
        publish()
        return false
    }

    private fun publish() = media.update()

    private fun log(event: String) = TtsLog.add("RA", event)

    /** Everything that decides what happens next, in one line of the journal. */
    private fun state(): String {
        val now = SystemClock.uptimeMillis()
        val clip = currentClip
        return "{активно=$active играет=$playing готов=$ready ждёт=$pendingSpeak переподкл=$reconnectOnResume " +
            "движок#$engineGeneration предл=$index/$total отступ=$offset повтор=$retriedDirectSpeech " +
            "запись=$canTrackAudio сбойЗаписи=$recordingFailed " +
            "клип=${clip?.let { "${it.id}${if (it.ready) " готов" else " ждёт ${(now - it.requestedAt) / 1000} с"}" } ?: "∅"} " +
            "клипы=[${clips.values.joinToString { "${it.id}:${if (it.ready) "ok" else "${(now - it.requestedAt) / 1000}с"}" }}] " +
            "плеер=${if (audioPlayer != null) "есть" else "∅"} звучит=${audible != null} начато=${startedAt?.let { "${(now - it) / 1000} с назад" } ?: "∅"} " +
            "паузаПрактики=$practicePause следующее=$pendingIndex}"
    }

    /** The reader marks the moment something went wrong: the journal gets the whole state and the voice in use. */
    fun logState(reason: String) {
        log("$reason ${state()} ${TtsLog.voice(tts)} ${TtsLog.environment(app)}")
    }

    private fun speechRequest(id: String?) = id?.let(speechRequests::get)

    private fun logSpeechFailure(id: String?, reason: String, clip: Clip? = null) {
        val file = clip?.let { " WAV=${it.file.length()} байт" }.orEmpty()
        val progress = speechRequest(id)?.summary() ?: "данные запроса ∅"
        log("диагностика $id ($reason) $progress$file ${TtsLog.environment(app)}")
    }

    private fun reconnectEngine() {
        log("переподключение движка #$engineGeneration")
        ready = false
        reconnectOnResume = false
        tts?.shutdown()
        tts = openEngine()
    }

    private fun speakCurrent(retrying: Boolean = false) {
        generation++
        pendingSpeak = false
        releasePlayer()
        resetMarkerTiming()
        retriedDirectSpeech = retrying
        audible = null
        word = null
        confirmedOffset = null
        estimatedTracking = false
        val s = sentences.getOrNull(index)?.let { offset?.let { char -> Sentences.fromPosition(it, char) } ?: it }
        if (s == null) {
            current = null
            currentClip = null
            if (sleepMinutes == SLEEP_CHAPTER && sentences.isNotEmpty()) {
                // The sleep timer ends with the chapter: ▶ goes on to the next one.
                setSleep(0)
                finishPractice(index)
                return
            }
            log("конец главы ${chapterIndex}, следующая глава: ${if (onChapterEnd != null) "запрошена у экрана" else "нет обработчика, стоп"}")
            onChapterEnd?.invoke() ?: stop()
            return
        }
        current = s
        log("озвучить $index/$total ${TtsLog.snippet(s.text)}" + (if (retrying) " повтор" else "") +
            (if (!ready) " — движок не готов" else "") + (if (reconnectOnResume) " — сначала переподключение" else ""))
        publish()
        val useRemote = remote != null && !fallback
        if (useRemote && !supportsKokoro(s.text)) {
            kokoroFailure(if (s.text.length > 180) "фраза длиннее 180 знаков"
                else "в этой фразе есть знаки, которые голос выбранного языка не поддерживает")
            return
        }
        if (!useRemote) {
            if (reconnectOnResume) reconnectEngine()
            val engine = tts ?: return
            if (!ready) {
                pendingSpeak = true
                watchSpeech(SPEECH_START_TIMEOUT_MS) {
                    log("сторож: движок не подключился за ${SPEECH_START_TIMEOUT_MS / 1000} с, ждёт речи=$pendingSpeak")
                    if (pendingSpeak) pauseUnresponsiveSpeech()
                }
                return
            }
            if (!setVoice(engine)) return
        }
        val maxInput = TextToSpeech.getMaxSpeechInputLength()
        if (useRemote || (!fallback && canTrackAudio && sentences[index].text.length <= maxInput)) {
            val clip = clips.values.firstOrNull { it.index == index && it.speech == s }
                ?: run {
                    // Jumped elsewhere: recordings still queued for other sentences only delay this one.
                    if (clips.values.any { !it.ready }) {
                        log("сброс незаконченных записей: ${clips.values.filter { !it.ready }.joinToString { it.id }}")
                        dropUnfinishedClips(); tts?.stop()
                    }
                    record(index, s)
                }
            if (clip != null) {
                currentClip = clip
                if (clip.ready) playClip(clip)
                else {
                    if (useRemote) voiceStatus = "Загрузка…"
                    log("жду запись ${clip.id} (заказана ${SystemClock.uptimeMillis() - clip.requestedAt} мс назад)")
                    main.postAtTime({
                        if (playing && currentClip === clip && audioPlayer == null)
                            if (clip.download != null) remoteFailed(clip, "истекло время ожидания") else trackedAudioFailed(clip.id, why = "запись не готова за ${RECORDING_TIMEOUT_MS / 1000} с")
                    }, audioCallbacks, clip.requestedAt + (if (clip.download != null) 95000L else RECORDING_TIMEOUT_MS))
                }
                return
            }
            if (useRemote) return kokoroFailure("не удалось создать файл озвучки")
            log("запись не удалась — прямая речь")
            canTrackAudio = false
        }
        val engine = tts ?: return
        currentClip = null
        // With direct TTS, a page transition must work even if the voice sends no word callbacks.
        val pagePart = nextSpeechPageStart?.invoke(s)?.let { Sentences.untilPosition(s, it) } ?: s
        val chunkLimit = recoveryChunkLimit ?: maxInput
        val part = if (pagePart.text.length <= chunkLimit) pagePart else {
            val text = pagePart.text
            val lower = chunkLimit / 2
            val clause = (chunkLimit downTo lower).firstOrNull { text[it].isWhitespace() || text[it - 1] in "，、：:—" }
            val wordEnd = if (recoveryChunkLimit == null) null else tokensFor(pagePart).lastOrNull {
                it.kind == TokenKind.HAN && it.end in (pagePart.start + lower)..(pagePart.start + chunkLimit)
            }?.end?.minus(pagePart.start)
            val end = clause ?: wordEnd ?: if (text[chunkLimit - 1].isHighSurrogate()) chunkLimit - 1 else chunkLimit
            Sentences.untilPosition(pagePart, pagePart.start + end)
        }
        current = part
        if (part.text.codePoints().noneMatch { Character.isLetterOrDigit(it) }) {
            finishDirectPart(part.end)
            return
        }
        directWords = speechWords(part, tokensFor(part))
        val id = utteranceId
        val request = SpeechRequestLog("язык=${language.locale.toLanguageTag()} ${TtsLog.voice(engine)}")
        directRequestId = id
        speechRequests[id] = request
        val result = engine.speak(part.text, TextToSpeech.QUEUE_FLUSH, null, id)
        log("прямая речь $id ${TtsLog.snippet(part.text)}: speak=${if (result == TextToSpeech.SUCCESS) "SUCCESS" else TtsLog.errorName(result)} ${request.voice}")
        if (result == TextToSpeech.ERROR) {
            retryUnresponsiveSpeech(id, "speak вернул ошибку")
        } else {
            watchSpeech(SPEECH_START_TIMEOUT_MS) {
                log("сторож: $id не начался за ${SPEECH_START_TIMEOUT_MS / 1000} с")
                retryUnresponsiveSpeech(id, "тайм-аут до onStart")
            }
        }
    }

    private fun watchSpeech(delayMillis: Long, onTimeout: () -> Unit) {
        main.removeCallbacksAndMessages(speechTimeout)
        main.postAtTime({ onTimeout() }, speechTimeout, SystemClock.uptimeMillis() + delayMillis)
    }

    private fun retryUnresponsiveSpeech(id: String?, reason: String) {
        if (!playing || !isCurrent(id) || currentClip != null) return
        logSpeechFailure(id, reason)
        if (retriedDirectSpeech) {
            log("повтор $id уже был — сдаюсь")
            pauseUnresponsiveSpeech()
            return
        }
        log("повтор $id с новым движком")
        offset = restartOffset()
        if (language == Languages.CHINESE) {
            val remaining = current?.let { it.end - (offset ?: it.start) } ?: 0
            recoveryChunkLimit = (remaining / 2).coerceIn(4, 18)
        }
        reconnectEngine()
        speakCurrent(retrying = true)
    }

    private fun pauseUnresponsiveSpeech() {
        reconnectOnResume = true
        message = "Озвучка не отвечает. ▶ — повторить, ⏭ — следующее предложение."
        pause()
    }

    private fun finishDirectPart(end: Int) {
        if (sentences.getOrNull(index)?.end?.let { end < it } == true) {
            offset = end
            speakCurrent()
        } else finishPass()
    }

    private fun setVoice(engine: TextToSpeech): Boolean {
        if (!engine.useSpeechLanguage(language.locale)) {
            log("нет голоса для ${language.locale.toLanguageTag()}: ${TtsLog.voice(engine)}")
            message = language.voiceMissing
            pause()
            return false
        }
        engine.setSpeechRate(rate)
        return true
    }

    private fun remoteFailed(clip: Clip, reason: String) {
        if (clips[clip.id] !== clip) return
        val foreground = currentClip === clip
        forget(clip)
        if (!foreground) return
        currentClip = null
        if (playing) kokoroFailure(reason)
    }

    private fun kokoroFailure(reason: String) {
        if (audible != null) offset = restartOffset()
        releasePlayer()
        discardClips()
        if (selection?.mode != Kokoro.Mode.AUTO) {
            pause()
            voiceStatus = "Kokoro"
            message = "Kokoro · $reason. Чтение на паузе, переход на Android отключён."
            return
        }
        fallback = true
        voiceStatus = "Android"
        message = "Kokoro · $reason. До конца фразы звучит Android."
        if (!ready) reconnectOnResume = true
        speakCurrent()
    }

    private fun remoteClip(at: Int, speech: Spoken, voice: String): Clip? {
        val file = runCatching { File.createTempFile("amauta-speech-", ".wav", cacheDir) }.getOrNull() ?: return null
        val clip = Clip(at, speech, "net-${++clipSerial}-$at", file, 1f, speechWords(speech, tokensFor(speech)))
        clips[clip.id] = clip
        clip.download = voiceScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val audio = try {
                        Kokoro.audio(app, voice, speech.text) { isActive }
                    } catch (e: Exception) {
                        if (e is CancellationException || !Kokoro.failure(e).retry) throw e
                        kotlinx.coroutines.delay(650)
                        Kokoro.audio(app, voice, speech.text) { isActive }
                    }
                    try {
                        ensureActive()
                        try { file.writeBytes(audio) }
                        catch (_: java.io.IOException) { throw Kokoro.Failure("не удалось сохранить звук на телефоне") }
                    } finally { if (!isActive) file.delete() }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { remoteFailed(clip, Kokoro.failure(e).reason); return@launch }
            if (clips[clip.id] !== clip) return@launch
            clip.ready = true
            clip.sampleRate = 24000
            if (playing && currentClip === clip && audioPlayer == null) playClip(clip)
            else if (playing) prefetch()
        }
        return clip
    }

    /** Asks the engine to record sentence [at] ([speech]); null if it refuses. */
    private fun record(at: Int, speech: Spoken): Clip? {
        if (speech.text.length > TextToSpeech.getMaxSpeechInputLength()) return null
        remote?.let { voice ->
            if (supportsKokoro(speech.text)) return remoteClip(at, speech, voice)
            return null
        }
        val engine = tts ?: return null
        engine.setSpeechRate(rate)
        val file = runCatching { File.createTempFile("amauta-speech-", ".wav", cacheDir) }
            .onFailure { log("не создать файл записи: ${it.javaClass.simpleName} ${it.message}") }.getOrNull() ?: return null
        val clip = Clip(at, speech, "rec-${++clipSerial}-$at", file, rate, speechWords(speech, tokensFor(speech)))
        clips[clip.id] = clip
        val request = SpeechRequestLog("язык=${language.locale.toLanguageTag()} ${TtsLog.voice(engine)}")
        speechRequests[clip.id] = request
        val result = engine.synthesizeToFile(speech.text, null, file, clip.id)
        log("заказ записи ${clip.id} ${TtsLog.snippet(speech.text)}: ${if (result == TextToSpeech.SUCCESS) "SUCCESS" else TtsLog.errorName(result)} ${request.voice}")
        if (result == TextToSpeech.SUCCESS) return clip
        logSpeechFailure(clip.id, "synthesizeToFile вернул ошибку", clip)
        forget(clip)
        return null
    }

    /** Records the next sentences ahead, one at a time, and forgets the ones left behind. */
    private fun prefetch() {
        // Keep only the replayable excerpt. Do not send an upcoming phrase to Kokoro in practice.
        listening?.let { practice ->
            val keep = practice.loop ?: (index - 2)..index
            for (clip in clips.values.toList()) {
                if (clip !== currentClip && clip.ready && (clip.index !in keep || clip.speech != sentences[clip.index]))
                    forget(clip)
            }
            return
        }
        if (!canTrackAudio || !active || !playing || (remote == null && (!ready || currentClip?.download != null))) return
        val keep = index..(index + PREFETCH)
        for (clip in clips.values.toList()) {
            if (clip.index !in keep && clip !== currentClip && clip.ready) forget(clip)
        }
        // Do not send upcoming book text to the server during single-sentence practice.
        if (remote != null && (mode == SpeechMode.SINGLE || (repeat && repetitions == 0))) return
        clips.values.firstOrNull { !it.ready }?.let { waiting ->
            val age = SystemClock.uptimeMillis() - waiting.requestedAt
            if (age >= RECORDING_TIMEOUT_MS && !waiting.reportedStuck) {
                waiting.reportedStuck = true
                log("запись ${waiting.id} не готова уже ${age / 1000} с — следующие не заказываются")
                logSpeechFailure(waiting.id, "ожидание предварительной записи", waiting)
            }
            return
        }
        for (i in (index + 1)..(index + PREFETCH)) {
            val s = sentences.getOrNull(i) ?: return
            if (clips.values.none { it.index == i && it.speech == s }) {
                record(i, s)
                return
            }
        }
    }

    private fun forget(clip: Clip) {
        clip.download?.cancel()
        clips.remove(clip.id)
        speechRequests.remove(clip.id)
        clip.file.delete()
    }

    private fun dropUnfinishedClips() {
        for (clip in clips.values.toList()) if (!clip.ready) forget(clip)
    }

    private fun discardClips() {
        for (clip in clips.values.toList()) forget(clip)
        currentClip = null
    }

    /** The utterance now expected; older ids are ignored. */
    internal val utteranceId: String get() = currentClip?.id ?: "ra-$generation-$index"

    private fun isCurrent(id: String?): Boolean = id == utteranceId

    private fun releasePlayer() {
        directRequestId?.let(speechRequests::remove)
        directRequestId = null
        main.removeCallbacksAndMessages(audioCallbacks)
        main.removeCallbacksAndMessages(speechTimeout)
        audioPlayer?.release()
        audioPlayer = null
        audioTimeline = null
    }

    private fun trackedAudioFailed(id: String?, keepDirect: Boolean = true, why: String) {
        if (!playing || !isCurrent(id)) return
        if (currentClip?.download != null) {
            kokoroFailure(if (why == "в записи тишина") why else "ошибка воспроизведения записи")
            return
        }
        val waitingForRecording = clips.values.any { !it.ready }
        log("сбой записи $id: $why → прямая речь${if (keepDirect) " до конца сеанса" else " (только это предложение)"}" +
            (if (waitingForRecording) ", движок будет переподключён" else ""))
        logSpeechFailure(id, why, currentClip)
        if (keepDirect) recordingFailed = true
        canTrackAudio = false
        releasePlayer()
        discardClips()
        // A synthesizeToFile request can leave the client's queue stuck. Use a new client for live speech.
        if (waitingForRecording) reconnectEngine()
        if (audible != null) offset = restartOffset()
        speakCurrent()
    }

    // If we have to restart speech, an estimate must not skip text the voice may not have reached.
    private fun restartOffset(): Int? = confirmedOffset.takeUnless { estimatedTracking } ?: current?.start

    private fun tokensFor(speech: Spoken): List<RToken> =
        (chapterBlocks.getOrNull(speech.block) as? ReaderBlock.Text)?.tokens.orEmpty()

    private fun applySpeed(player: MediaPlayer, clip: Clip) {
        val speed = rate / clip.rate
        if (abs(speed - 1f) < 0.01f && runCatching { player.playbackParams.speed }.getOrNull().let { it == null || abs(it - 1f) < 0.01f }) return
        runCatching { player.playbackParams = player.playbackParams.setSpeed(speed) }
    }

    private fun playClip(clip: Clip) {
        if (audioPlayer != null) return
        main.removeCallbacksAndMessages(audioCallbacks)
        val player = MediaPlayer()
        audioPlayer = player
        val speech = clip.speech
        try {
            player.setAudioAttributes(ReadAloudMedia.ATTRIBUTES)
            player.setDataSource(clip.file.absolutePath)
            player.setOnPreparedListener {
                if (!playing || currentClip !== clip || it !== audioPlayer) return@setOnPreparedListener
                main.removeCallbacksAndMessages(audioCallbacks)
                try {
                    val analysis = WavPauses.read(clip.file)
                    log("плеер готов ${clip.id}: ${it.duration} мс, файл ${clip.file.length()} байт, " +
                        "${if (analysis == WavAnalysis.Silent) "тишина" else "звук"}, ${clip.sampleRate} Гц, меток ${clip.markers.size}")
                    if (analysis == WavAnalysis.Silent) {
                        trackedAudioFailed(clip.id, why = "в записи тишина")
                        return@setOnPreparedListener
                    }
                    val timeline = SpeechTimeline.create(speech, tokensFor(speech), clip.sampleRate,
                        if (clip.usableMarkers) clip.markers else emptyList(), it.duration,
                        pauses = (analysis as? WavAnalysis.Sound)?.pauses, estimateWords = estimatesSpeechWords || clip.download != null)
                    if (clip.download == null && !estimatesSpeechWords && timeline.estimated && nextSpeechPageStart?.invoke(speech) != null) {
                        // Without word timings, use the page-sized direct requests to follow long sentences.
                        trackedAudioFailed(clip.id, keepDirect = false, why = "нет меток слов для длинного предложения")
                        return@setOnPreparedListener
                    }
                    estimatedTracking = timeline.estimated
                    applySpeed(it, clip)
                    it.start()
                    if (clip.download != null) resetFallback()
                    audioTimeline = timeline
                    followPlayer(it, clip, timeline)
                } catch (e: IllegalStateException) {
                    trackedAudioFailed(clip.id, why = "плеер: ${e.message}")
                }
                prefetch()
            }
            player.setOnCompletionListener {
                log("плеер доиграл ${clip.id}")
                if (playing && currentClip === clip && it === audioPlayer) {
                    releasePlayer()
                    finishPass()
                }
            }
            player.setOnErrorListener { _, what, extra -> trackedAudioFailed(clip.id, why = "ошибка плеера what=$what extra=$extra"); true }
            player.prepareAsync()
            main.postAtTime({
                if (playing && currentClip === clip && audible == null)
                    trackedAudioFailed(clip.id, why = "плеер не зазвучал за ${PLAYER_STALL_TIMEOUT_MS / 1000} с")
            }, audioCallbacks, SystemClock.uptimeMillis() + PLAYER_STALL_TIMEOUT_MS)
        } catch (e: Exception) {
            trackedAudioFailed(clip.id, why = "плеер не открыл файл: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun followPlayer(
        player: MediaPlayer,
        clip: Clip,
        timeline: SpeechTimeline,
        lastPosition: Int = 0,
        lastAdvance: Long = SystemClock.uptimeMillis(),
    ) {
        if (!playing || currentClip !== clip || player !== audioPlayer) return
        val position = try { player.currentPosition } catch (e: IllegalStateException) {
            trackedAudioFailed(clip.id, why = "позиция плеера: ${e.message}")
            return
        }
        val now = SystemClock.uptimeMillis()
        val advancedAt = if (position > lastPosition) now else lastAdvance
        if (now - advancedAt >= PLAYER_STALL_TIMEOUT_MS) {
            trackedAudioFailed(clip.id, why = "плеер стоит на $position мс ${PLAYER_STALL_TIMEOUT_MS / 1000} с")
            return
        }
        if (position > 0) {
            audible = clip.speech
            showWord(timeline.wordAt(position))
        }
        main.postAtTime({
            followPlayer(player, clip, timeline, maxOf(position, lastPosition), advancedAt)
        }, audioCallbacks, now + 45)
    }

    private fun showWord(range: IntRange?, resync: Boolean = false) {
        if (range != null && (resync || range.first >= (confirmedOffset ?: -1))) {
            word = range
            confirmedOffset = range.first
        }
    }

    private fun followDirectSpeech(id: String?, start: Long, timeline: SpeechTimeline) {
        if (!playing || !isCurrent(id) || currentClip != null) return
        val now = SystemClock.uptimeMillis()
        if (estimatedTracking) showWord(timeline.wordAt((now - start).toInt()))
        main.postAtTime({ followDirectSpeech(id, start, timeline) }, audioCallbacks, now + 45)
    }

    private fun resetMarkerTiming() {
        main.removeCallbacksAndMessages(markerCallbacks)
        waitingMarkers.clear()
        startedAt = null
        sampleRate = 0
        lastMarker = null
        hasUsableFrames = true
        directWords = emptyList()
    }

    private fun scheduleMarkers() {
        if (currentClip != null) return
        val startTime = startedAt ?: return
        val id = utteranceId
        while (waitingMarkers.isNotEmpty()) {
            val marker = waitingMarkers.removeFirst()
            // Some voices report ranges in a burst. Never show one before its audio frame
            // can be reached, even if the callback has already arrived.
            val frameTime = if (sampleRate > 0) startTime + (marker.frame * 1000L + sampleRate - 1) / sampleRate
                else SystemClock.uptimeMillis()
            main.postAtTime({
                if (playing && isCurrent(id) && hasUsableFrames) {
                    showWord(marker.range, resync = estimatedTracking)
                    estimatedTracking = false
                }
            }, markerCallbacks, maxOf(frameTime, SystemClock.uptimeMillis()))
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onBeginSynthesis(utteranceId: String?, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
            speechRequest(utteranceId)?.synthesisStarted()
            log("← синтез начат $utteranceId $sampleRateInHz Гц")
            main.post {
                if (sampleRateInHz <= 0) return@post
                clips[utteranceId]?.let { it.sampleRate = sampleRateInHz; return@post }
                if (!playing || !isCurrent(utteranceId)) return@post
                sampleRate = sampleRateInHz
                scheduleMarkers()
            }
        }

        override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
            if (audio != null) speechRequest(utteranceId)?.audio(audio.size)
        }

        override fun onStart(utteranceId: String?) {
            speechRequest(utteranceId)?.started()
            log("← onStart $utteranceId")
            val at = SystemClock.uptimeMillis()
            main.post {
                if (!playing || !isCurrent(utteranceId) || startedAt != null || currentClip != null) return@post
                val speech = current ?: return@post
                startedAt = at
                audible = speech
                estimatedTracking = true
                val unitMs = when (language) { Languages.CHINESE -> 240f; Languages.JAPANESE -> 130f; else -> 85f } / rate
                // Allow slow voices and natural pauses without waiting forever for onDone.
                val completionBudget = maxOf(20_000L, (speech.text.length * unitMs * 3).toLong() + 8_000L)
                watchSpeech(completionBudget) { retryUnresponsiveSpeech(utteranceId, "тайм-аут до onDone") }
                if (estimatesSpeechWords) {
                    val timeline = SpeechTimeline.create(speech, tokensFor(speech), 0, emptyList(), 0, unitMs)
                    followDirectSpeech(utteranceId, at, timeline)
                }
                scheduleMarkers()
            }
        }

        override fun onDone(utteranceId: String?) {
            val request = speechRequest(utteranceId)
            request?.finished()
            log("← onDone $utteranceId${request?.let { " ${it.summary()}" }.orEmpty()}")
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    log("запись ${clip.id} готова за ${SystemClock.uptimeMillis() - clip.requestedAt} мс, ${clip.file.length()} байт")
                    clip.ready = true
                    if (playing && currentClip === clip && audioPlayer == null) playClip(clip) else prefetch()
                    return@post
                }
                if (!playing || !isCurrent(utteranceId)) return@post
                if (startedAt == null) {
                    log("$utteranceId закончился, не начавшись")
                    retryUnresponsiveSpeech(utteranceId, "onDone без onStart")
                    return@post
                }
                main.removeCallbacksAndMessages(audioCallbacks)
                main.removeCallbacksAndMessages(speechTimeout)
                current?.end?.let(::finishDirectPart)
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            log("← onError $utteranceId ${TtsLog.errorName(errorCode)}")
            handleError(utteranceId, TtsLog.errorName(errorCode))
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            log("← onError $utteranceId (без кода)")
            handleError(utteranceId, "без кода")
        }

        private fun handleError(utteranceId: String?, code: String) {
            speechRequest(utteranceId)?.finished()
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    if (clip === currentClip) {
                        trackedAudioFailed(utteranceId, why = "движок: ошибка записи $code")
                    } else {
                        logSpeechFailure(utteranceId, "ошибка предварительной записи $code", clip)
                        forget(clip)
                        // Let the current recording finish and reconnect before the next speech request.
                        recordingFailed = true
                        canTrackAudio = false
                        reconnectOnResume = true
                        log("сбой предварительной записи $utteranceId: $code → следующая речь после переподключения")
                    }
                    return@post
                }
                if (!playing || !isCurrent(utteranceId)) return@post
                retryUnresponsiveSpeech(utteranceId, "onError $code")
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            speechRequest(utteranceId)?.finished()
            log("← onStop $utteranceId прерван=$interrupted")
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    if (!clip.ready) {
                        if (clip === currentClip && playing) trackedAudioFailed(utteranceId, why = "движок остановил запись") else forget(clip)
                    }
                    return@post
                }
                retryUnresponsiveSpeech(utteranceId, "onStop прерван=$interrupted")
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    // A recording's frames count from the start of its file: kept for the playback timeline.
                    val s = clip.speech
                    if (start < 0 || start >= end || end > s.text.length || frame < 0 || !clip.usableMarkers) return@post
                    val prior = clip.markers.lastOrNull()
                    val range = markedWord((s.start + start) until (s.start + end), clip.words) ?: return@post
                    if (prior != null && range.first <= prior.range.first) return@post
                    if (prior != null && frame <= prior.frame) {
                        clip.usableMarkers = false
                        return@post
                    }
                    if (clip.markers.size < 512) clip.markers += SpeechMarker(frame, range)
                    return@post
                }
                val s = current ?: return@post
                if (!playing || !isCurrent(utteranceId) || start < 0 || start >= end || end > s.text.length ||
                    frame < 0 || !hasUsableFrames || waitingMarkers.size >= 128) return@post
                val range = markedWord((s.start + start) until (s.start + end), directWords) ?: return@post
                val prior = lastMarker
                if (!estimatesSpeechWords && (startedAt == null && sampleRate == 0 ||
                        frame == 0 && prior == null && range != directWords.firstOrNull())) return@post
                val marker = SpeechMarker(frame, range)
                if (prior != null && range.first <= prior.range.first) return@post
                if (prior != null && frame <= prior.frame) {
                    if (frame == prior.frame) {
                        // Distinct words at the same audio frame cannot drive a word indicator.
                        hasUsableFrames = false
                        main.removeCallbacksAndMessages(markerCallbacks)
                        waitingMarkers.clear()
                        estimatedTracking = true
                        if (!estimatesSpeechWords) word = null
                    }
                    return@post
                }
                lastMarker = marker
                waitingMarkers += marker
                scheduleMarkers()
            }
        }
    }

    companion object {
        val RATES = listOf(0.6f, 0.8f, 1.0f, 1.2f, 1.5f)
        internal val REPETITIONS = listOf(2, 3, 5, 0)
        internal val PAUSES = listOf(0, 1, 2, 3, 5)
        /** Sleep timer choices in minutes; [SLEEP_CHAPTER]: at the end of the chapter. */
        internal const val SLEEP_CHAPTER = -1
        internal val SLEEP = listOf(0, 10, 20, 30, 60, SLEEP_CHAPTER)
        /** How many sentences after the current one are recorded in advance. */
        private const val PREFETCH = 2
        private const val RECORDING_TIMEOUT_MS = 15_000L
        private const val SPEECH_START_TIMEOUT_MS = 12_000L
        private const val PLAYER_STALL_TIMEOUT_MS = 5_000L
        private const val ENGINE_SILENT_LOG_MS = 10_000L
    }
}

/** Tokens of [block] covered by characters [range]: for drawing the word being spoken. */
internal fun tokensOf(block: ReaderBlock.Text, range: IntRange?): IntRange? {
    range ?: return null
    val r = Highlights.range(block, range.first, range.last + 1) ?: return null
    // Only Han words: punctuation inside the range is not "spoken".
    return if ((r).any { block.tokens[it].kind == TokenKind.HAN }) r else null
}
