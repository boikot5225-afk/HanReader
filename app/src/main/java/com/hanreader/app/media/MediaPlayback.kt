package com.hanreader.app.media

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Plays the recording of a transcript and knows which sentence and word are heard.
 * [tick] is called often while playing; it also repeats a sentence or stops after it.
 */
class MediaPlayback(private val context: Context) {
    var timeline: MediaTimeline? = null
        private set
    var ready by mutableStateOf(false); private set
    var playing by mutableStateOf(false); private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(0L); private set
    var speed by mutableFloatStateOf(1f); private set
    /** Repeat the current sentence until switched off. */
    var loop by mutableStateOf(false)
    /** Stop after every sentence to repeat it aloud (shadowing). */
    var pauseAfter by mutableStateOf(false)
    var videoWidth by mutableIntStateOf(0); private set
    var videoHeight by mutableIntStateOf(0); private set
    var error by mutableStateOf<String?>(null); private set
    internal var audioOnly by mutableStateOf(false); private set
    internal val canListenWithoutText get() = ready && error == null && !timeline?.sentences.isNullOrEmpty()
    // The player waits at the next cue after a practice pause. Keep the one just heard for replay.
    private var heard by mutableIntStateOf(-1)
    internal val listeningSentence get() = if (audioOnly && heard >= 0) heard else sentence
    /** The sentence being heard (an index into [MediaTimeline.sentences]), -1 before the first. */
    var sentence by mutableIntStateOf(-1); private set
    var word by mutableStateOf<MediaSpan?>(null); private set
    internal var followOffset by mutableStateOf<Int?>(null); private set

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var pendingSeek: Long? = null

    fun load(timeline: MediaTimeline, uri: Uri, startSentence: Int) {
        release()
        this.timeline = timeline
        error = null
        pendingSeek = timeline.sentences.getOrNull(startSentence)?.span?.t0
        sentence = startSentence.coerceAtMost(timeline.sentences.lastIndex)
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(if (timeline.book.video) AudioAttributes.CONTENT_TYPE_MOVIE else AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setDataSource(context, uri)
            surface?.let(p::setSurface)
            p.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                ready = true
                duration = it.duration.toLong().coerceAtLeast(0)
                pendingSeek?.let { ms -> seekTo(ms) }
                pendingSeek = null
            }
            p.setOnVideoSizeChangedListener { source, w, h ->
                if (source === player) { videoWidth = w; videoHeight = h }
            }
            p.setOnCompletionListener { if (it === player) playing = false }
            p.setOnErrorListener { source, _, _ ->
                if (source !== player) return@setOnErrorListener true
                error = "Не удалось воспроизвести запись."
                ready = false
                playing = false
                true
            }
            p.prepareAsync()
        } catch (_: Exception) {
            error = "Файл записи недоступен: он перемещён или удалён. Укажи его заново."
            p.release()
            player = null
        }
    }

    fun setSurface(s: Surface?) {
        surface = s
        runCatching { player?.setSurface(s) }
    }

    internal fun listenWithoutText() {
        if (!canListenWithoutText || audioOnly) return
        audioOnly = true
        if (!playing) play()
    }

    internal fun closeAudioOnly() {
        if (!audioOnly) return
        val lastHeard = timeline?.sentences?.getOrNull(heard)
        audioOnly = false
        heard = -1
        if (lastHeard != null && ready) seekTo(lastHeard.span.t0)
    }

    fun play() = start(restartAtEnd = true)

    private fun start(restartAtEnd: Boolean) {
        val p = player ?: return
        if (!ready) return
        heard = -1
        if (restartAtEnd && position >= duration - 300 && duration > 0) seekTo(0)
        if (runCatching { p.start() }.isFailure) {
            error = "Не удалось начать воспроизведение записи."
            playing = false
            return
        }
        playing = true
        // Some devices play correctly but reject playbackParams. Keep the pause button working.
        setRate(speed)
    }

    fun pause() {
        runCatching { player?.takeIf { it.isPlaying }?.pause() }
        playing = false
    }

    fun toggle() = if (playing) pause() else play()

    fun setRate(value: Float) {
        speed = value
        // Changing the speed of a paused player starts it on some phones: only while playing.
        if (playing) runCatching { player?.let { it.playbackParams = it.playbackParams.setSpeed(value) } }
            .onFailure { speed = 1f }
    }

    fun seekTo(ms: Long) {
        heard = -1
        val p = player ?: return
        val target = ms.coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE)
        if (!ready) { pendingSeek = target; return }
        runCatching { p.seekTo(target, MediaPlayer.SEEK_CLOSEST) }
        position = target
        follow(target)
    }

    /** Plays sentence [index] from its start. */
    fun playSentence(index: Int) {
        val tl = timeline ?: return
        val cue = tl.sentences.getOrNull(index) ?: return
        seekTo(cue.span.t0)
        sentence = index
        start(restartAtEnd = false)
    }

    fun next() = playSentence((sentence + 1).coerceAtMost((timeline?.sentences?.lastIndex ?: 0)))

    /** Back to the start of this sentence, or to the one before when it has just begun. */
    fun previous() {
        val tl = timeline ?: return
        val cue = tl.sentences.getOrNull(sentence)
        if (cue != null && position - cue.span.t0 > 1500) playSentence(sentence) else playSentence((sentence - 1).coerceAtLeast(0))
    }

    fun replay() = playSentence(listeningSentence.coerceAtLeast(0))

    fun tick() {
        val p = player ?: return
        if (!ready) return
        val pos = runCatching { p.currentPosition.toLong() }.getOrNull() ?: return
        position = pos
        val tl = timeline ?: return
        val current = tl.sentences.getOrNull(sentence)
        if (playing && current != null && (loop || pauseAfter) && pos >= endOf(sentence)) {
            if (loop) { seekTo(current.span.t0); return }
            val finished = sentence
            pause()
            // seekTo updates sentence too: incrementing it again skips a cue.
            tl.sentences.getOrNull(finished + 1)?.let { seekTo(it.span.t0); sentence = finished + 1 }
            if (audioOnly) heard = finished
            word = null
            return
        }
        follow(pos)
    }

    private fun follow(pos: Long) {
        val tl = timeline ?: return
        val i = tl.sentenceAt(pos)
        // A loop or a stop keeps its sentence even if the next one has begun a little.
        if (!(playing && (loop || pauseAfter) && i == sentence + 1 && pos < endOf(sentence))) sentence = i
        word = tl.wordAt(sentence, pos)
        followOffset = tl.followOffset(sentence, pos)
    }

    /** Where sentence [i] ends: a little after its last word, but not into the next one. */
    private fun endOf(i: Int): Long {
        val tl = timeline ?: return Long.MAX_VALUE
        val cue = tl.sentences.getOrNull(i) ?: return Long.MAX_VALUE
        val next = tl.sentences.getOrNull(i + 1)?.span?.t0 ?: Long.MAX_VALUE
        return maxOf(cue.span.t1, minOf(cue.span.t1 + 250, next))
    }

    fun release() {
        audioOnly = false
        heard = -1
        playing = false
        ready = false
        followOffset = null
        player?.let { p -> runCatching { p.stop() }; p.release() }
        player = null
    }

    companion object {
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f)
    }
}
