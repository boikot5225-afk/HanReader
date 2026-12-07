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
import com.hanreader.app.useSpeechLanguage
import com.hanreader.app.zh.TokenKind
import java.io.File
import kotlin.math.abs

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
    private var audioPlayer: MediaPlayer? = null
    private var audioTimeline: SpeechTimeline? = null
    private var chapterBlocks: List<ReaderBlock> = emptyList()
    private var canTrackAudio = trackAudio
    private var recordingFailed = false
    private val media = ReadAloudMedia(context, this)

    /** Recorded sentences: the one playing and the next ones, by utterance id. */
    private class Clip(val index: Int, val speech: Spoken, val id: String, val file: File, val rate: Float,
                       val words: List<IntRange>) {
        val requestedAt = SystemClock.uptimeMillis()
        var sampleRate = 0
        val markers = ArrayList<SpeechMarker>()
        var usableMarkers = true
        var ready = false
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
    var message by mutableStateOf("")
        private set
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
        return TextToSpeech(app) { status ->
            main.post {
                if (tts == null || connection != engineGeneration) return@post
                ready = status == TextToSpeech.SUCCESS
                if (!ready) {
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

    private fun begin(chapter: ChapterContent, block: Int, char: Int, fromWord: Boolean) {
        clearPractice()
        if (chapterBlocks !== chapter.blocks) discardClips()
        canTrackAudio = trackAudio && !recordingFailed
        chapterBlocks = chapter.blocks
        sentences = Sentences.of(chapter, language)
        total = sentences.size
        index = Sentences.startAt(sentences, block, char)
        offset = char.takeIf { fromWord && sentences.getOrNull(index)?.block == block }
        active = true
        message = ""
        if (!takeFocus()) return
        playing = true
        speakCurrent()
    }

    fun pause() {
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

    private fun move(by: Int) {
        if (!active || index !in sentences.indices) return
        val next = index + by
        if (next !in sentences.indices) return
        clearPractice()
        index = next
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
        prefs.edit().putFloat("rate", rate).apply()
        val player = audioPlayer
        val clip = currentClip
        if (player != null && clip != null) {
            if (playing) applySpeed(player, clip)
        } else if (playing && currentClip == null && audible != null) {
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

    internal fun replaySentence() {
        if (!active || index !in sentences.indices) return
        clearPractice()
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
        index = next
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
        if (currentClip == null) generation++
        resetMarkerTiming()
        completedPasses++
        afterPass()
    }

    private fun afterPass() {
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
        stop()
        media.release()
        tts?.shutdown()
        tts = null
    }

    private fun takeFocus(): Boolean {
        if (media.requestFocus()) return true
        message = "Звук занят другим приложением"
        playing = false
        publish()
        return false
    }

    private fun publish() = media.update()

    private fun reconnectEngine() {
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
            onChapterEnd?.invoke() ?: stop()
            return
        }
        current = s
        publish()
        if (reconnectOnResume) reconnectEngine()
        val engine = tts ?: return
        if (!ready) {
            pendingSpeak = true
            watchSpeech(SPEECH_START_TIMEOUT_MS) {
                if (pendingSpeak) pauseUnresponsiveSpeech()
            }
            return
        }
        if (!setVoice(engine)) return
        val maxInput = TextToSpeech.getMaxSpeechInputLength()
        if (canTrackAudio && sentences[index].text.length <= maxInput) {
            val clip = clips.values.firstOrNull { it.index == index && it.speech == s }
                ?: run {
                    // Jumped elsewhere: recordings still queued for other sentences only delay this one.
                    if (clips.values.any { !it.ready }) { dropUnfinishedClips(); engine.stop() }
                    record(index, s)
                }
            if (clip != null) {
                currentClip = clip
                if (clip.ready) playClip(clip)
                else main.postAtTime({
                    if (playing && currentClip === clip && audioPlayer == null) trackedAudioFailed(clip.id)
                }, audioCallbacks, clip.requestedAt + RECORDING_TIMEOUT_MS)
                return
            }
            canTrackAudio = false
        }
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
        if (engine.speak(part.text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            retryUnresponsiveSpeech(id)
        } else {
            watchSpeech(SPEECH_START_TIMEOUT_MS) { retryUnresponsiveSpeech(id) }
        }
    }

    private fun watchSpeech(delayMillis: Long, onTimeout: () -> Unit) {
        main.removeCallbacksAndMessages(speechTimeout)
        main.postAtTime({ onTimeout() }, speechTimeout, SystemClock.uptimeMillis() + delayMillis)
    }

    private fun retryUnresponsiveSpeech(id: String?) {
        if (!playing || !isCurrent(id) || currentClip != null) return
        if (retriedDirectSpeech) {
            pauseUnresponsiveSpeech()
            return
        }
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
            message = language.voiceMissing
            pause()
            return false
        }
        engine.setSpeechRate(rate)
        return true
    }

    /** Asks the engine to record sentence [at] ([speech]); null if it refuses. */
    private fun record(at: Int, speech: Spoken): Clip? {
        if (speech.text.length > TextToSpeech.getMaxSpeechInputLength()) return null
        val engine = tts ?: return null
        engine.setSpeechRate(rate)
        val file = runCatching { File.createTempFile("amauta-speech-", ".wav", cacheDir) }.getOrNull() ?: return null
        val clip = Clip(at, speech, "rec-${++clipSerial}-$at", file, rate, speechWords(speech, tokensFor(speech)))
        clips[clip.id] = clip
        if (engine.synthesizeToFile(speech.text, null, file, clip.id) == TextToSpeech.SUCCESS) return clip
        clips.remove(clip.id)
        file.delete()
        return null
    }

    /** Records the next sentences ahead, one at a time, and forgets the ones left behind. */
    private fun prefetch() {
        if (!canTrackAudio || !active) return
        val keep = index..(index + PREFETCH)
        for (clip in clips.values.toList()) {
            if (clip.index !in keep && clip !== currentClip && clip.ready) forget(clip)
        }
        if (clips.values.any { !it.ready }) return
        for (i in (index + 1)..(index + PREFETCH)) {
            val s = sentences.getOrNull(i) ?: return
            if (clips.values.none { it.index == i && it.speech == s }) {
                record(i, s)
                return
            }
        }
    }

    private fun forget(clip: Clip) {
        clips.remove(clip.id)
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
        main.removeCallbacksAndMessages(audioCallbacks)
        main.removeCallbacksAndMessages(speechTimeout)
        audioPlayer?.release()
        audioPlayer = null
        audioTimeline = null
    }

    private fun trackedAudioFailed(id: String?, keepDirect: Boolean = true) {
        if (!playing || !isCurrent(id)) return
        val waitingForRecording = clips.values.any { !it.ready }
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
                    if (analysis == WavAnalysis.Silent) {
                        trackedAudioFailed(clip.id)
                        return@setOnPreparedListener
                    }
                    val timeline = SpeechTimeline.create(speech, tokensFor(speech), clip.sampleRate,
                        if (clip.usableMarkers) clip.markers else emptyList(), it.duration,
                        pauses = (analysis as? WavAnalysis.Sound)?.pauses, estimateWords = estimatesSpeechWords)
                    if (!estimatesSpeechWords && timeline.estimated && nextSpeechPageStart?.invoke(speech) != null) {
                        // Without word timings, use the page-sized direct requests to follow long sentences.
                        trackedAudioFailed(clip.id, keepDirect = false)
                        return@setOnPreparedListener
                    }
                    estimatedTracking = timeline.estimated
                    applySpeed(it, clip)
                    it.start()
                    audioTimeline = timeline
                    followPlayer(it, clip, timeline)
                } catch (_: IllegalStateException) {
                    trackedAudioFailed(clip.id)
                }
                prefetch()
            }
            player.setOnCompletionListener {
                if (playing && currentClip === clip && it === audioPlayer) {
                    releasePlayer()
                    finishPass()
                }
            }
            player.setOnErrorListener { _, _, _ -> trackedAudioFailed(clip.id); true }
            player.prepareAsync()
            main.postAtTime({
                if (playing && currentClip === clip && audible == null) trackedAudioFailed(clip.id)
            }, audioCallbacks, SystemClock.uptimeMillis() + PLAYER_STALL_TIMEOUT_MS)
        } catch (_: Exception) {
            trackedAudioFailed(clip.id)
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
        val position = try { player.currentPosition } catch (_: IllegalStateException) {
            trackedAudioFailed(clip.id)
            return
        }
        val now = SystemClock.uptimeMillis()
        val advancedAt = if (position > lastPosition) now else lastAdvance
        if (now - advancedAt >= PLAYER_STALL_TIMEOUT_MS) {
            trackedAudioFailed(clip.id)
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
            main.post {
                if (sampleRateInHz <= 0) return@post
                clips[utteranceId]?.let { it.sampleRate = sampleRateInHz; return@post }
                if (!playing || !isCurrent(utteranceId)) return@post
                sampleRate = sampleRateInHz
                scheduleMarkers()
            }
        }

        override fun onStart(utteranceId: String?) {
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
                watchSpeech(completionBudget) { retryUnresponsiveSpeech(utteranceId) }
                if (estimatesSpeechWords) {
                    val timeline = SpeechTimeline.create(speech, tokensFor(speech), 0, emptyList(), 0, unitMs)
                    followDirectSpeech(utteranceId, at, timeline)
                }
                scheduleMarkers()
            }
        }

        override fun onDone(utteranceId: String?) {
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    clip.ready = true
                    if (playing && currentClip === clip && audioPlayer == null) playClip(clip) else prefetch()
                    return@post
                }
                if (!playing || !isCurrent(utteranceId)) return@post
                if (startedAt == null) {
                    retryUnresponsiveSpeech(utteranceId)
                    return@post
                }
                main.removeCallbacksAndMessages(audioCallbacks)
                main.removeCallbacksAndMessages(speechTimeout)
                current?.end?.let(::finishDirectPart)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    if (clip === currentClip) trackedAudioFailed(utteranceId) else forget(clip)
                    return@post
                }
                if (!playing || !isCurrent(utteranceId)) return@post
                retryUnresponsiveSpeech(utteranceId)
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            main.post {
                val clip = clips[utteranceId]
                if (clip != null) {
                    if (!clip.ready) {
                        if (clip === currentClip && playing) trackedAudioFailed(utteranceId) else forget(clip)
                    }
                    return@post
                }
                retryUnresponsiveSpeech(utteranceId)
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
    }
}

/** Tokens of [block] covered by characters [range]: for drawing the word being spoken. */
internal fun tokensOf(block: ReaderBlock.Text, range: IntRange?): IntRange? {
    range ?: return null
    val r = Highlights.range(block, range.first, range.last + 1) ?: return null
    // Only Han words: punctuation inside the range is not "spoken".
    return if ((r).any { block.tokens[it].kind == TokenKind.HAN }) r else null
}
