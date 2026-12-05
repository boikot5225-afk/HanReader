package com.hanreader.app.media

import android.content.Context
import android.net.Uri
import com.hanreader.app.ai.AiFailure
import java.io.File

sealed interface MediaImportState {
    data object Idle : MediaImportState
    /** [progress] 0..1 for the current stage, null: unknown. */
    data class Working(val stage: String, val progress: Float?) : MediaImportState
    data class Done(val bookId: Long, val minutes: Int, val costUsd: Double?) : MediaImportState
    data class Failed(val message: String) : MediaImportState
}

/** Recording → sound pieces cut at pauses → MAI-Transcribe → a timed book. */
class MediaImporter(private val context: Context, private val transcriber: OpenRouterTranscriber = OpenRouterTranscriber()) {

    class Result(val book: MediaBook, val costUsd: Double?)

    suspend fun run(uri: Uri, title: String, language: String, sentenceEnd: String, key: String,
                    report: (MediaImportState.Working) -> Unit): Result {
        val info = MediaAudio.info(context, uri)
        if (info.durationMs > MAX_MS) throw AiFailure("Запись длиннее ${MAX_MS / 3_600_000} часов. Раздели её на части.")
        val pcm = File(context.cacheDir, "media-${System.nanoTime()}.pcm")
        try {
            report(MediaImportState.Working("Извлекаю звук…", 0f))
            val decoded = MediaAudio.decode(context, uri, pcm, info.durationMs) { report(MediaImportState.Working("Извлекаю звук…", it)) }
            val frames = decoded.levels
            val cuts = listOf(0) + MediaChunks.cuts(frames) + listOf(frames.size)
            val pieces = cuts.zipWithNext().map { (a, b) ->
                a.toLong() * MediaAudio.FRAME to if (b == frames.size) decoded.samples else b.toLong() * MediaAudio.FRAME
            }
            val paragraphs = ArrayList<MediaParagraph>()
            var cost = 0.0
            var costKnown = true
            for ((i, piece) in pieces.withIndex()) {
                val label = "Распознаю часть ${i + 1} из ${pieces.size}…"
                report(MediaImportState.Working(label, i.toFloat() / pieces.size))
                val audio = MediaAudio.encodeAac(pcm, piece.first, piece.second)
                val recognized = transcriber.transcribe(key, audio, "aac", language)
                recognized.cost?.let { cost += it } ?: run { costKnown = false }
                val offset = piece.first * 1000 / MediaAudio.RATE
                val words = recognized.words.map { it.copy(startMs = it.startMs + offset, endMs = it.endMs + offset) }
                paragraphs += Transcript.paragraphs(recognized.text, words, sentenceEnd)
            }
            if (paragraphs.isEmpty()) throw AiFailure("В записи не нашлось речи.")
            report(MediaImportState.Working("Собираю текст…", null))
            val durationMs = if (info.durationMs > 0) info.durationMs else decoded.samples * 1000 / MediaAudio.RATE
            return Result(MediaBook(title, language, uri.toString(), info.video, durationMs, Transcript.chapters(paragraphs)),
                cost.takeIf { costKnown })
        } finally {
            pcm.delete()
        }
    }

    companion object {
        const val MAX_MS = 3 * 3_600_000L

        fun estimateUsd(durationMs: Long) = durationMs / 3_600_000.0 * OpenRouterTranscriber.USD_PER_HOUR
    }
}
