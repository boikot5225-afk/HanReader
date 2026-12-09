package com.hanreader.app.media

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One recognition on disk, so that it survives the app being closed, the phone killing it or the
 * network falling: what to recognise, where the pieces are cut and every piece already recognised
 * (and paid for). Continuing sends only the pieces that are missing.
 */
class MediaJob(val dir: File) {

    data class Spec(val uri: String, val title: String, val language: String, val sentenceEnd: String,
                    val reviewText: Boolean = false)

    /** The decoded sound and its cuts: samples [from, to) of each piece. */
    data class Layout(val samples: Long, val durationMs: Long, val video: Boolean, val pieces: List<Pair<Long, Long>>)

    private val specFile = File(dir, "job.json")
    private val layoutFile = File(dir, "layout.json")
    private val failureFile = File(dir, "failure.txt")
    /** Mono 16-bit PCM at [MediaAudio.RATE]; kept until the book is saved. */
    val pcm = File(dir, "audio.pcm")

    val exists: Boolean get() = specFile.isFile

    fun create(spec: Spec) {
        delete()
        dir.mkdirs()
        saveSpec(spec)
    }

    private fun saveSpec(spec: Spec) {
        write(specFile, JSONObject().put("uri", spec.uri).put("title", spec.title).put("language", spec.language)
            .put("sentenceEnd", spec.sentenceEnd).put("reviewText", spec.reviewText).toString())
    }

    fun spec(): Spec? = runCatching {
        val o = JSONObject(specFile.readText())
        Spec(o.getString("uri"), o.getString("title"), o.getString("language"), o.getString("sentenceEnd"), o.optBoolean("reviewText"))
    }.getOrNull()

    fun skipReview() {
        spec()?.let { saveSpec(it.copy(reviewText = false)) }
    }

    fun saveLayout(layout: Layout) {
        write(layoutFile, JSONObject().put("samples", layout.samples).put("duration", layout.durationMs).put("video", layout.video)
            .put("pieces", JSONArray().apply { for ((a, b) in layout.pieces) { put(a); put(b) } }).toString())
    }

    /** The layout of the sound, when it was decoded completely and is still on disk. */
    fun layout(): Layout? = runCatching {
        val o = JSONObject(layoutFile.readText())
        val a = o.getJSONArray("pieces")
        val layout = Layout(o.getLong("samples"), o.getLong("duration"), o.getBoolean("video"),
            List(a.length() / 2) { a.getLong(it * 2) to a.getLong(it * 2 + 1) })
        layout.takeIf { pcm.length() == it.samples * 2 && it.pieces.isNotEmpty() }
    }.getOrNull()

    fun savePiece(index: Int, r: Recognized) {
        val words = JSONArray().apply { for (w in r.words) { put(w.text); put(w.startMs); put(w.endMs) } }
        val o = JSONObject().put("text", r.text).put("words", words)
        r.seconds?.let { o.put("seconds", it) }
        r.cost?.let { o.put("cost", it) }
        reviewFile(index).delete()
        write(pieceFile(index), o.toString())
    }

    fun piece(index: Int): Recognized? = runCatching {
        val o = JSONObject(pieceFile(index).readText())
        val a = o.getJSONArray("words")
        Recognized(o.getString("text"), List(a.length() / 3) { TimedWord(a.getString(it * 3), a.getLong(it * 3 + 1), a.getLong(it * 3 + 2)) },
            if (o.has("seconds")) o.getDouble("seconds") else null, if (o.has("cost")) o.getDouble("cost") else null)
    }.getOrNull()

    fun doneCount(total: Int): Int = (0 until total).count { pieceFile(it).isFile }

    fun canSkipReview(): Boolean = spec()?.reviewText == true &&
        layout()?.pieces?.size?.let { doneCount(it) == it } == true

    fun review(index: Int): String? = reviewFile(index).takeIf { it.isFile }?.readText()

    fun saveReview(index: Int, content: String) = write(reviewFile(index), content)

    /** Why it stopped last time (shown with «Продолжить»); null: it was not stopped by an error. */
    fun failure(): String? = if (failureFile.isFile) runCatching { failureFile.readText() }.getOrNull() else null

    fun markFailed(message: String) { if (dir.isDirectory) write(failureFile, message) }

    fun clearFailure() { failureFile.delete() }

    fun delete() { dir.deleteRecursively() }

    private fun pieceFile(index: Int) = File(dir, "piece-$index.json")
    private fun reviewFile(index: Int) = File(dir, "review-$index.json")

    /** Through a temporary file: a piece is either whole on disk or missing. */
    private fun write(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }
}
