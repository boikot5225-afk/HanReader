package com.hanreader.app.media

import android.content.Context
import android.net.Uri
import com.hanreader.app.ai.AiClient
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.AmautaDevice
import com.hanreader.app.ai.DeepSeekClient
import kotlinx.coroutines.delay

sealed interface MediaImportState {
    data object Idle : MediaImportState
    /** [progress] 0..1 for the current stage, null: unknown. */
    data class Working(val stage: String, val progress: Float?, val title: String = "") : MediaImportState
    /** [language]: the tag of the library the book went to. */
    data class Done(val bookId: Long, val minutes: Int, val costUsd: Double?, val title: String = "", val language: String = "") : MediaImportState
    /** [canResume]: the recognised pieces are kept, «Продолжить» sends only the rest. */
    data class Failed(val message: String, val canResume: Boolean = false, val title: String = "",
                      val canSkipReview: Boolean = false) : MediaImportState
}

/**
 * Recording → sound pieces cut at pauses → MAI-Transcribe → a timed book. Every step is kept in a
 * [MediaJob]: run again after any stop, it neither decodes again nor pays again for a piece it has.
 * [online] waits until the phone has internet (false: gave up), [sleep] waits between attempts.
 */
class MediaImporter(
    private val context: Context,
    private val transcriber: OpenRouterTranscriber = OpenRouterTranscriber(),
    private val online: suspend () -> Boolean = { true },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val ai: AiClient = DeepSeekClient()
) {

    class Result(val book: MediaBook, val costUsd: Double?)

    suspend fun run(job: MediaJob, report: (MediaImportState.Working) -> Unit): Result {
        val spec = job.spec() ?: throw AiFailure("Данные распознавания повреждены. Начни заново.")
        val uri = Uri.parse(spec.uri)
        val key by lazy {
            OpenRouterTranscriber.vault(context).read() ?: throw AiFailure("Сначала сохрани ключ OpenRouter.")
        }
        val layout = job.layout() ?: decode(job, uri, report)
        val recognized = recognize(job, layout.pieces, report,
            encode = { MediaAudio.encodeAac(job.pcm, it.first, it.second) },
            send = { transcriber.transcribe(key, it, "aac", spec.language) })
        val paragraphs = prepareText(job, spec, layout, recognized, report) {
            AmautaDevice.token(context) ?: throw AiFailure("Подключи сервер Amauta в библиотеке и продолжи проверку текста.")
        }
        if (paragraphs.isEmpty()) throw AiFailure("В записи не нашлось речи.")
        report(MediaImportState.Working("Собираю текст…", null))
        val original = if (spec.reviewText) layout.pieces.zip(recognized)
            .filter { (_, r) -> r.text.isNotBlank() }.joinToString("\n\n") { (piece, r) ->
                "${Transcript.clock(piece.first * 1000 / MediaAudio.RATE)}\n${r.text.trim()}"
            } else null
        val costs = recognized.mapNotNull { it.cost }
        return Result(MediaBook(spec.title, spec.language, spec.uri, layout.video, layout.durationMs,
            Transcript.chapters(paragraphs), originalTranscript = original), costs.sum().takeIf { costs.size == recognized.size })
    }

    internal suspend fun prepareText(job: MediaJob, spec: MediaJob.Spec, layout: MediaJob.Layout,
                                     recognized: List<Recognized>, report: (MediaImportState.Working) -> Unit,
                                     reviewKey: () -> String): List<MediaParagraph> {
        val paragraphs = ArrayList<MediaParagraph>()
        val normalized = recognized.map { Transcript.normalize(it.text) }
        val key by lazy(reviewKey)
        for ((i, r) in recognized.withIndex()) {
            val piece = layout.pieces[i]
            val offset = piece.first * 1000 / MediaAudio.RATE
            val words = r.words.map { it.copy(startMs = it.startMs + offset, endMs = it.endMs + offset) }
            val text = normalized[i]
            if (text.isBlank()) continue
            val placed = Transcript.align(text, words)
            if (!spec.reviewText) {
                paragraphs += Transcript.paragraphsWithTimings(text, placed, spec.sentenceEnd)
                continue
            }
            val cached = job.review(i)
            val content = if (cached != null) cached else {
                report(MediaImportState.Working("Проверяю текст в DeepSeek: часть ${i + 1} из ${recognized.size}…",
                    i.toFloat() / recognized.size))
                val reply = ai.complete(key, MediaTextReview.MODEL, MediaTextReview.payload(spec.language, text,
                    normalized.getOrNull(i - 1).orEmpty(), normalized.getOrNull(i + 1).orEmpty()))
                if (!reply.finished) throw MediaTextReview.invalidReply()
                reply.content
            }
            val reviewed = MediaTextReview.apply(text, placed, content)
            if (cached == null) job.saveReview(i, content)
            paragraphs += Transcript.paragraphsWithTimings(reviewed.text, reviewed.words, spec.sentenceEnd, reviewed.breaks)
        }
        return paragraphs
    }

    private suspend fun decode(job: MediaJob, uri: Uri, report: (MediaImportState.Working) -> Unit): MediaJob.Layout {
        val info = MediaAudio.info(context, uri)
        if (info.durationMs > MAX_MS) throw AiFailure("Запись длиннее ${MAX_MS / 3_600_000} часов. Раздели её на части.")
        report(MediaImportState.Working("Извлекаю звук…", 0f))
        val decoded = MediaAudio.decode(context, uri, job.pcm, info.durationMs) { report(MediaImportState.Working("Извлекаю звук…", it)) }
        val frames = decoded.levels
        val cuts = listOf(0) + MediaChunks.cuts(frames) + listOf(frames.size)
        val pieces = cuts.zipWithNext().map { (a, b) ->
            a.toLong() * MediaAudio.FRAME to if (b == frames.size) decoded.samples else b.toLong() * MediaAudio.FRAME
        }
        val durationMs = if (info.durationMs > 0) info.durationMs else decoded.samples * 1000 / MediaAudio.RATE
        return MediaJob.Layout(decoded.samples, durationMs, info.video, pieces).also { job.saveLayout(it) }
    }

    /**
     * Each piece once: a piece already in [job] is not sent again; a new one is saved as soon as it
     * comes back. A dropped connection or a busy server is retried after a pause (and after the
     * internet is back); other errors stop at once, with the pieces so far kept.
     */
    internal suspend fun recognize(job: MediaJob, pieces: List<Pair<Long, Long>>, report: (MediaImportState.Working) -> Unit,
                                   encode: suspend (Pair<Long, Long>) -> ByteArray, send: suspend (ByteArray) -> Recognized): List<Recognized> {
        val out = ArrayList<Recognized>(pieces.size)
        for ((i, piece) in pieces.withIndex()) {
            job.piece(i)?.let { out += it; continue }
            val label = "Распознаю часть ${i + 1} из ${pieces.size}…"
            val progress = i.toFloat() / pieces.size
            report(MediaImportState.Working(label, progress))
            val audio = encode(piece)
            var attempt = 0
            while (true) {
                try {
                    val r = send(audio)
                    job.savePiece(i, r)
                    out += r
                    break
                } catch (e: TransientFailure) {
                    attempt++
                    if (attempt >= ATTEMPTS) throw e
                    if (!online()) throw TransientFailure("Нет интернета. Готовые части сохранены — нажми «Продолжить», когда связь появится.")
                    report(MediaImportState.Working("Связь прервалась, повторяю часть ${i + 1} из ${pieces.size} (попытка ${attempt + 1})…", progress))
                    sleep(backoffMs(attempt))
                }
            }
        }
        return out
    }

    companion object {
        const val MAX_MS = 3 * 3_600_000L
        /** Tries of one piece before stopping (about five minutes of pauses, not counting waiting for internet). */
        const val ATTEMPTS = 8

        fun estimateUsd(durationMs: Long) = durationMs / 3_600_000.0 * OpenRouterTranscriber.USD_PER_HOUR

        /** 5, 10, 20, 40 s, then a minute. */
        fun backoffMs(attempt: Int): Long = minOf(60_000L, 5_000L shl (attempt - 1).coerceIn(0, 4))
    }
}
