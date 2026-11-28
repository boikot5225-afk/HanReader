package com.hanreader.app.reader

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hanreader.app.zh.TokenKind
import java.io.File

/** A sentence to read aloud: characters [start, end) of paragraph [block] in chapter [chapter]. */
data class Spoken(val chapter: Int, val block: Int, val start: Int, val end: Int, val text: String,
    val sentenceStart: Int = start)

object Sentences {
    private val END get() = com.hanreader.app.lang.Languages.current.sentenceEnd.replace("\n", "")
    private const val CLOSING = "”’」』\")）"

    /** The chapter's sentences in reading order; headings count as one sentence, empty ones are skipped. */
    fun of(chapter: ChapterContent): List<Spoken> {
        val out = ArrayList<Spoken>()
        for ((bi, b) in chapter.blocks.withIndex()) {
            if (b !is ReaderBlock.Text) continue
            val text = b.text
            var s = 0
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if ((c in END && ends(text, i)) || c == '\n') {
                    var e = i + 1
                    while (e < text.length && (text[e] in END || text[e] in CLOSING)) e++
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

    /** Use the page boundary even when the voice does not report word ranges. */
    internal fun atPageBreaks(list: List<Spoken>, pages: List<Page>): List<Spoken> {
        val breaks = pages.drop(1).groupBy({ it.firstBlock }, { it.firstChar })
        return list.flatMap { sentence ->
            val cuts = breaks[sentence.block].orEmpty().distinct().sorted().filter { it > sentence.start && it < sentence.end }
            if (cuts.isEmpty()) listOf(sentence)
            else (listOf(sentence.start) + cuts + sentence.end).zipWithNext().mapNotNull { (from, to) ->
                val raw = sentence.text.substring(from - sentence.start, to - sentence.start)
                val text = raw.trim()
                if (!text.any(Char::isLetterOrDigit)) null
                else sentence.copy(start = from + raw.indexOfFirst { !it.isWhitespace() },
                    end = to - (raw.length - 1 - raw.indexOfLast { !it.isWhitespace() }), text = text)
            }
        }
    }

    internal fun fromPosition(sentence: Spoken, char: Int): Spoken {
        if (char !in (sentence.start + 1) until sentence.end) return sentence
        val tail = sentence.text.substring(char - sentence.start).trimStart()
        if (tail.isEmpty()) return sentence
        return sentence.copy(start = sentence.end - tail.length, text = tail)
    }
}

internal enum class SpeechMode(val title: String) {
    CONTINUOUS("Непрерывно"), SINGLE("Одно предложение"), REPEAT("Повтор предложения")
}

/**
 * Reads a chapter aloud with Android's speech synthesis, one sentence at a time, so the screen
 * always knows which sentence (and, with engines that report it, which word) is being spoken.
 * A sentence finished moves on to the next; the chapter's end asks the screen for the next one.
 */
@Stable
class ReadAloud internal constructor(context: Context, private val trackAudio: Boolean = true) : TextToSpeech.OnInitListener {
    private val prefs = context.applicationContext.getSharedPreferences("read_aloud", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private var pendingSpeak = false
    private val cacheDir = context.applicationContext.cacheDir
    private val audioCallbacks = Any()
    private var audioFile: File? = null
    private var audioPlayer: MediaPlayer? = null
    private var audioTimeline: SpeechTimeline? = null
    private var chapterBlocks: List<ReaderBlock> = emptyList()
    private var canTrackAudio = trackAudio

    /** Reading is on (the player is shown), playing or paused. */
    var active by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    /** The sentence being read. */
    var current by mutableStateOf<Spoken?>(null)
        private set
    /** A queued fragment does not become visible until Android starts playing it. */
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
    var message by mutableStateOf("")
        private set
    var rate by mutableFloatStateOf(prefs.getFloat("rate", 1.0f))
        private set
    internal var mode by mutableStateOf(SpeechMode.entries.firstOrNull { it.name == prefs.getString("mode", null) }
        ?: SpeechMode.CONTINUOUS)
        private set
    internal var repetitions by mutableStateOf(prefs.getInt("repetitions", 3).takeIf { it in REPETITIONS } ?: 3)
        private set
    internal var pauseSeconds by mutableStateOf(prefs.getInt("pause_seconds", 0).takeIf { it in PAUSES } ?: 0)
        private set
    internal var practicePause by mutableStateOf(false)
        private set
    internal var sentenceFinished by mutableStateOf(false)
        private set

    /** Called when the chapter's last sentence is done: load the next chapter and call [start] again. */
    var onChapterEnd: (() -> Unit)? = null

    private var sentences: List<Spoken> = emptyList()
    private var index = 0
    private var offset: Int? = null
    private var completedPasses = 0
    private var pendingIndex: Int? = null
    private val practiceCallbacks = Any()
    // Callbacks of an utterance that was replaced (pause, skip) are ignored.
    private var generation = 0
    private val markerCallbacks = Any()
    private var startedAt: Long? = null
    private var sampleRate = 0
    private var lastMarker: SpeechMarker? = null
    private var hasUsableFrames = true
    private val waitingMarkers = ArrayDeque<SpeechMarker>()

    val chapterIndex: Int? get() = sentences.firstOrNull()?.chapter

    override fun onInit(status: Int) {
        main.post {
            ready = status == TextToSpeech.SUCCESS
            if (!ready) { message = "Озвучка Android недоступна"; stop(); return@post }
            tts?.setOnUtteranceProgressListener(listener)
            if (pendingSpeak) { pendingSpeak = false; speakCurrent() }
        }
    }

    /** Starts reading [chapter] at character [char] of paragraph [block]. */
    fun start(chapter: ChapterContent, block: Int, char: Int, pages: List<Page> = emptyList()) {
        clearPractice()
        canTrackAudio = trackAudio
        chapterBlocks = chapter.blocks
        sentences = Sentences.atPageBreaks(Sentences.of(chapter), pages)
        index = Sentences.startAt(sentences, block, char)
        offset = char.takeIf { sentences.getOrNull(index)?.block == block }
        active = true
        playing = true
        message = ""
        speakCurrent()
    }

    fun pause() {
        main.removeCallbacksAndMessages(practiceCallbacks)
        practicePause = false
        offset = restartOffset()
        playing = false
        pendingSpeak = false
        val prepared = audioPlayer
        if (prepared != null && audioTimeline != null) {
            main.removeCallbacksAndMessages(audioCallbacks)
            if (runCatching { prepared.pause() }.isSuccess) return
        }
        generation++
        releaseTrackedAudio()
        resetMarkerTiming()
        tts?.stop()
    }

    fun resume() {
        if (!active) return
        message = ""
        playing = true
        val prepared = audioPlayer
        val timeline = audioTimeline
        val speech = current
        if (prepared != null && timeline != null && speech != null) {
            try {
                prepared.start()
                followPlayer(prepared, utteranceId, speech, timeline)
                return
            } catch (_: IllegalStateException) {
                releaseTrackedAudio()
            }
        }
        val next = pendingIndex
        if (next == null) speakCurrent() else advanceTo(next)
    }

    fun next() = move(1)
    fun previous() = move(-1)

    private fun move(by: Int) {
        if (!active || index !in sentences.indices) return
        val next = if (by > 0) {
            (index + 1 until sentences.size).firstOrNull { !sameSentence(index, it) } ?: return
        } else sentenceHead((sentenceHead(index) - 1).takeIf { it >= 0 } ?: return)
        clearPractice()
        index = next
        offset = null
        if (playing) speakCurrent() else {
            releaseTrackedAudio()
            current = sentences[index]
            audible = null
            word = null
            confirmedOffset = null
        }
    }

    fun stop() {
        clearPractice()
        active = false
        playing = false
        current = null
        audible = null
        word = null
        confirmedOffset = null
        offset = null
        pendingSpeak = false
        generation++
        releaseTrackedAudio()
        resetMarkerTiming()
        tts?.stop()
        chapterBlocks = emptyList()
    }

    /** Speech rate, 0.5..2 (1 = the engine's normal speed); takes effect from the next sentence. */
    fun changeRate(value: Float) {
        rate = value.coerceIn(0.5f, 2f)
        prefs.edit().putFloat("rate", rate).apply()
    }

    internal fun changePractice(mode: SpeechMode = this.mode, repetitions: Int = this.repetitions,
        pauseSeconds: Int = this.pauseSeconds) {
        require(repetitions in REPETITIONS && pauseSeconds in PAUSES)
        val pendingPractice = pendingIndex != null && !sentenceFinished
        if (this.mode != mode) completedPasses = if (pendingPractice) 1 else 0
        this.mode = mode
        this.repetitions = repetitions
        this.pauseSeconds = pauseSeconds
        if (pendingPractice) {
            val repeat = shouldRepeat()
            val next = if (repeat) sentenceHead(index) else index + 1
            when {
                !repeat && mode != SpeechMode.CONTINUOUS -> finishPractice(next)
                !playing -> pendingIndex = next
                next >= sentences.size -> advanceTo(next)
                else -> waitBefore(next)
            }
        }
        prefs.edit().putString("mode", mode.name).putInt("repetitions", repetitions)
            .putInt("pause_seconds", pauseSeconds).apply()
    }

    internal fun replaySentence() {
        if (!active || index !in sentences.indices) return
        clearPractice()
        index = sentenceHead(index)
        offset = null
        message = ""
        playing = true
        speakCurrent()
    }

    private fun sameSentence(first: Int, second: Int): Boolean {
        val a = sentences.getOrNull(first) ?: return false
        val b = sentences.getOrNull(second) ?: return false
        return a.block == b.block && a.sentenceStart == b.sentenceStart
    }

    private fun sentenceHead(position: Int): Int {
        var first = position
        while (first > 0 && sameSentence(position, first - 1)) first--
        return first
    }

    private fun clearPractice() {
        main.removeCallbacksAndMessages(practiceCallbacks)
        pendingIndex = null
        practicePause = false
        sentenceFinished = false
        completedPasses = 0
    }

    private fun advanceTo(next: Int) {
        main.removeCallbacksAndMessages(practiceCallbacks)
        practicePause = false
        sentenceFinished = false
        pendingIndex = null
        if (!sameSentence(index, next)) completedPasses = 0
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
    }

    private fun waitBefore(next: Int) {
        if (pauseSeconds == 0) {
            advanceTo(next)
            return
        }
        main.removeCallbacksAndMessages(practiceCallbacks)
        pendingIndex = next
        practicePause = true
        main.postAtTime({
            if (playing && practicePause) advanceTo(next)
        }, practiceCallbacks, SystemClock.uptimeMillis() + pauseSeconds * 1000L)
    }

    private fun finishFragment() {
        val next = index + 1
        if (sameSentence(index, next)) {
            advanceTo(next)
            return
        }
        generation++
        resetMarkerTiming()
        completedPasses++
        when {
            shouldRepeat() -> waitBefore(sentenceHead(index))
            mode != SpeechMode.CONTINUOUS -> finishPractice(next)
            next < sentences.size -> waitBefore(next)
            else -> advanceTo(next)
        }
    }

    private fun shouldRepeat() = mode == SpeechMode.REPEAT && (repetitions == 0 || completedPasses < repetitions)

    fun close() {
        stop()
        tts?.shutdown()
        tts = null
    }

    private fun speakCurrent() {
        if (audioFile != null && audioPlayer == null) tts?.stop()
        releaseTrackedAudio()
        resetMarkerTiming()
        audible = null
        word = null
        confirmedOffset = null
        estimatedTracking = false
        val s = sentences.getOrNull(index)?.let { offset?.let { char -> Sentences.fromPosition(it, char) } ?: it }
        if (s == null) {
            current = null
            onChapterEnd?.invoke() ?: stop()
            return
        }
        current = s
        val engine = tts ?: return
        if (!ready) { pendingSpeak = true; return }
        val lang = engine.setLanguage(com.hanreader.app.lang.Languages.current.locale)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            message = com.hanreader.app.lang.Languages.current.voiceMissing
            pause()
            return
        }
        engine.setSpeechRate(rate)
        generation++
        if (canTrackAudio) {
            val file = runCatching { File.createTempFile("amauta-speech-", ".wav", cacheDir) }.getOrNull()
            if (file != null) {
                audioFile = file
                val id = utteranceId
                if (engine.synthesizeToFile(s.text, null, file, id) == TextToSpeech.SUCCESS) {
                    main.postAtTime({
                        if (playing && isCurrent(id) && audioPlayer == null) trackedAudioFailed(id)
                    }, audioCallbacks, SystemClock.uptimeMillis() + 15_000)
                    return
                }
                releaseTrackedAudio()
            }
            canTrackAudio = false
            generation++
        }
        if (engine.speak(s.text, TextToSpeech.QUEUE_FLUSH, null, utteranceId) == TextToSpeech.ERROR) {
            message = "Ошибка озвучки"
            pause()
        }
    }

    /** The id of the utterance now expected ("ra-<generation>-<index>"); older ids are ignored. */
    internal val utteranceId: String get() = "ra-$generation-$index"

    private fun isCurrent(id: String?): Boolean = id == utteranceId

    private fun releaseTrackedAudio() {
        main.removeCallbacksAndMessages(audioCallbacks)
        audioPlayer?.release()
        audioPlayer = null
        audioTimeline = null
        audioFile?.delete()
        audioFile = null
    }

    private fun trackedAudioFailed(id: String?) {
        if (!playing || !isCurrent(id)) return
        canTrackAudio = false
        if (audible != null) offset = restartOffset()
        speakCurrent()
    }

    // If we have to restart speech, an estimate must not skip text the voice may not have reached.
    private fun restartOffset(): Int? = confirmedOffset.takeUnless { estimatedTracking } ?: current?.start

    private fun tokensFor(speech: Spoken): List<RToken> =
        (chapterBlocks.getOrNull(speech.block) as? ReaderBlock.Text)?.tokens.orEmpty()

    private fun playTrackedAudio(file: File, id: String?) {
        val speech = current ?: return
        if (audioPlayer != null) return
        main.removeCallbacksAndMessages(audioCallbacks)
        val player = MediaPlayer()
        audioPlayer = player
        try {
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener {
                if (!playing || !isCurrent(id) || it !== audioPlayer) return@setOnPreparedListener
                try {
                    val timeline = SpeechTimeline.create(speech, tokensFor(speech), sampleRate, waitingMarkers.toList(), it.duration)
                    resetMarkerTiming()
                    estimatedTracking = timeline.estimated
                    it.start()
                    audioTimeline = timeline
                    followPlayer(it, id, speech, timeline)
                } catch (_: IllegalStateException) {
                    trackedAudioFailed(id)
                }
            }
            player.setOnCompletionListener {
                if (playing && isCurrent(id) && it === audioPlayer) {
                    releaseTrackedAudio()
                    finishFragment()
                }
            }
            player.setOnErrorListener { _, _, _ -> trackedAudioFailed(id); true }
            player.prepareAsync()
            main.postAtTime({
                if (playing && isCurrent(id) && audible == null) trackedAudioFailed(id)
            }, audioCallbacks, SystemClock.uptimeMillis() + 5_000)
        } catch (_: Exception) {
            trackedAudioFailed(id)
        }
    }

    private fun followPlayer(player: MediaPlayer, id: String?, speech: Spoken, timeline: SpeechTimeline) {
        if (!playing || !isCurrent(id) || player !== audioPlayer) return
        val position = try { player.currentPosition } catch (_: IllegalStateException) {
            trackedAudioFailed(id)
            return
        }
        if (position > 0) {
            audible = speech
            showWord(timeline.wordAt(position))
        }
        main.postAtTime({ followPlayer(player, id, speech, timeline) }, audioCallbacks, SystemClock.uptimeMillis() + 45)
    }

    private fun showWord(range: IntRange?, resync: Boolean = false) {
        if (range != null && (resync || range.first >= (confirmedOffset ?: -1))) {
            word = range
            confirmedOffset = range.first
        }
    }

    private fun followDirectSpeech(id: String?, start: Long, timeline: SpeechTimeline) {
        if (!playing || !isCurrent(id) || audioFile != null) return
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
    }

    private fun scheduleMarkers() {
        if (audioFile != null) return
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
                if (!playing || !isCurrent(utteranceId) || sampleRateInHz <= 0) return@post
                sampleRate = sampleRateInHz
                scheduleMarkers()
            }
        }

        override fun onStart(utteranceId: String?) {
            val at = SystemClock.uptimeMillis()
            main.post {
                if (!playing || !isCurrent(utteranceId) || startedAt != null || audioFile != null) return@post
                val speech = current ?: return@post
                startedAt = at
                audible = speech
                estimatedTracking = true
                val unitMs = if (com.hanreader.app.lang.Languages.current.locale.language == "zh") 240f else 85f
                val timeline = SpeechTimeline.create(speech, tokensFor(speech), 0, emptyList(), 0, unitMs / rate)
                followDirectSpeech(utteranceId, at, timeline)
                scheduleMarkers()
            }
        }

        override fun onDone(utteranceId: String?) {
            main.post {
                if (!playing || !isCurrent(utteranceId)) return@post
                val recording = audioFile
                if (recording != null) playTrackedAudio(recording, utteranceId)
                else {
                    main.removeCallbacksAndMessages(audioCallbacks)
                    finishFragment()
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            main.post {
                if (!playing || !isCurrent(utteranceId)) return@post
                if (audioFile != null) trackedAudioFailed(utteranceId)
                else { message = "Ошибка озвучки"; pause() }
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            main.post {
                val s = current ?: return@post
                if (!playing || !isCurrent(utteranceId) || start < 0 || start >= end || end > s.text.length ||
                    frame < 0 || !hasUsableFrames || waitingMarkers.size >= 128) return@post
                val marker = SpeechMarker(frame, (s.start + start) until (s.start + end))
                val prior = lastMarker
                if (prior != null && frame <= prior.frame) {
                    if (frame == prior.frame && marker.range.first != prior.range.first) {
                        // Distinct words at the same audio frame cannot drive a word indicator.
                        hasUsableFrames = false
                        main.removeCallbacksAndMessages(markerCallbacks)
                        waitingMarkers.clear()
                        if (audioFile == null) estimatedTracking = true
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
    }
}

/** Tokens of [block] covered by characters [range]: for drawing the word being spoken. */
internal fun tokensOf(block: ReaderBlock.Text, range: IntRange?): IntRange? {
    range ?: return null
    val r = Highlights.range(block, range.first, range.last + 1) ?: return null
    // Only Han words: punctuation inside the range is not "spoken".
    return if ((r).any { block.tokens[it].kind == TokenKind.HAN }) r else null
}
