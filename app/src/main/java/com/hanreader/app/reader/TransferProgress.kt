package com.hanreader.app.reader

import android.content.Context
import android.content.SharedPreferences
import com.hanreader.app.BackupFormatException
import com.hanreader.app.lang.Languages
import org.json.JSONArray
import org.json.JSONObject

internal const val TRANSFER_DAY = 86_400_000L
internal enum class Round { INTRO, PRACTICE, DELAYED, REVIEW }
internal enum class Aid(val label: String) {
    READING("чтение"), MEANING("значение"), TRANSLATION("перевод фразы")
}
internal val Aid.bit get() = 1 shl ordinal

/** One stable sense ID. No source text, answers, book IDs or account data are persisted. */
internal data class SenseProgress(
    val round: Round = Round.INTRO,
    val due: Long = 0,
    val opened: Boolean = false,
    val streak: Int = 0,
    val attempts: Int = 0,
    val meanings: Int = 0,
    val events: Int = 0,
    val unassisted: Int = 0,
    val independent: Int = 0,
    val aided: Int = 0,
    val lastAid: Int = 0,
    val firstDelayed: Int = 0,
    val firstGap: Long = 0,
    val lastStudy: Long = 0,
    val produced: Int = 0,
    val used: Int = 0,
    val readingHelp: Int = 0,
    val meaningHelp: Int = 0,
    val phraseHelp: Int = 0,
    val recalledAlone: Int = 0,
    val recallTrials: Int = 0,
    val independentPhrases: Int = 0,
    val expressed: Int = 0,
    val usedTarget: Int = 0,
    val exampleShownAt: Long = 0
) {
    // Reading a model answer is exposure even when the learner closes without grading.
    val expressAfter: Long get() = maxOf(lastStudy, exampleShownAt) + TRANSFER_DAY
    fun canExpress(now: Long): Boolean = round == Round.REVIEW && now >= expressAfter

    // DELAYED is visited once. An unanswered opening survives Back or process death.
    // A fresh answer sets firstDelayed, but a later practice answer never does.
    val skippedDelayed: Int get() = if (firstDelayed == 0 &&
        (round == Round.DELAYED && opened || round == Round.REVIEW)) 1 else 0

    fun enroll(now: Long) = if (round == Round.INTRO) copy(
        round = Round.PRACTICE, due = now + TRANSFER_DAY, lastStudy = now
    ) else this

    /** A reopened held-out item remains practice, even after a process restart or a skip. */
    fun begin(now: Long): Trial? {
        if (round == Round.INTRO || now < due) return null
        return Trial(copy(opened = true), fresh = !opened, now = now)
    }

    fun production(correct: Boolean) = copy(produced = produced + 1, used = used + if (correct) 1 else 0)

    /** Independent attempt before the example. Using the expression and conveying the idea are separate. */
    fun phraseAttempt(communicated: Boolean, target: Boolean) = copy(
        independentPhrases = independentPhrases + 1,
        expressed = expressed + if (communicated) 1 else 0,
        usedTarget = usedTarget + if (target) 1 else 0
    )

    fun array(): JSONArray = JSONArray(listOf(round.ordinal, due, if (opened) 1 else 0, streak, attempts,
        meanings, events, unassisted, independent, aided, lastAid, firstDelayed, firstGap, lastStudy,
        produced, used, readingHelp, meaningHelp, phraseHelp)).apply {
        // Preserve the exact old representation until a new observation is recorded.
        val extra = listOf(recalledAlone, recallTrials, independentPhrases, expressed, usedTarget)
        if (extra.any { it != 0 } || exampleShownAt != 0L) {
            extra.forEach { put(it) }
            put(exampleShownAt)
        }
    }
}

internal data class Trial(val state: SenseProgress, val fresh: Boolean, val now: Long) {
    fun answer(meaning: Boolean, event: Boolean, aids: Int, recalled: Boolean): SenseProgress {
        require(aids in 0..7)
        fun n(pass: Boolean) = if (pass) 1 else 0
        val solo = aids == 0
        val success = solo && recalled && meaning && event
        val delayed = state.round == Round.DELAYED
        val first = delayed && fresh && state.firstDelayed == 0
        val next = when {
            delayed || state.round == Round.REVIEW -> Round.REVIEW
            success -> Round.DELAYED
            else -> Round.PRACTICE
        }
        val run = if (success) (state.streak + 1).coerceAtMost(6) else 0
        val days = when {
            !success -> 1
            next == Round.DELAYED -> 7
            else -> listOf(1, 3, 14, 30, 45, 60, 90)[run]
        }
        return state.copy(
            round = next, due = now + days * TRANSFER_DAY, lastStudy = now, streak = run,
            opened = false, attempts = state.attempts + 1, meanings = state.meanings + n(meaning),
            events = state.events + n(event), unassisted = state.unassisted + n(solo),
            independent = state.independent + n(success), aided = state.aided + n(!solo), lastAid = aids,
            firstDelayed = when {
                !first -> state.firstDelayed
                !solo -> 3
                success -> 1
                else -> 2
            },
            firstGap = if (first) (now - state.lastStudy).coerceAtLeast(0) else state.firstGap,
            readingHelp = state.readingHelp + n(aids and Aid.READING.bit != 0),
            meaningHelp = state.meaningHelp + n(aids and Aid.MEANING.bit != 0),
            phraseHelp = state.phraseHelp + n(aids and Aid.TRANSLATION.bit != 0),
            recalledAlone = state.recalledAlone + n(solo && recalled),
            recallTrials = state.recallTrials + n(solo)
        )
    }
}

internal data class PracticeTotals(
    val listens: Int = 0, val understood: Int = 0, val repeats: Int = 0,
    val orders: Int = 0, val ordered: Int = 0,
    val retellings: Int = 0, val fact: Int = 0, val cause: Int = 0, val connection: Int = 0
) {
    fun listening(ok: Boolean, repetitions: Int) = copy(listens = listens + 1,
        understood = understood + if (ok) 1 else 0, repeats = repeats + repetitions.coerceIn(0, 100))
    fun sequence(ok: Boolean) = copy(orders = orders + 1, ordered = ordered + if (ok) 1 else 0)
    fun retell(what: Boolean, why: Boolean, result: Boolean) = copy(retellings = retellings + 1,
        fact = fact + if (what) 1 else 0, cause = cause + if (why) 1 else 0, connection = connection + if (result) 1 else 0)
    fun array() = JSONArray(listOf(listens, understood, repeats, orders, ordered, retellings, fact, cause, connection))
}

internal data class TransferProgress(
    val senses: Map<String, SenseProgress> = emptyMap(),
    val totals: PracticeTotals = PracticeTotals(),
    val books: Map<String, BookReview> = emptyMap()
) {
    fun withBook(id: String, review: BookReview, validIds: Set<String>): TransferProgress {
        val keep = books.filterKeys { it in validIds }.toMutableMap()
        if (id !in keep && keep.size >= BOOK_LIMIT) {
            val retired = keep.entries.firstOrNull { it.value.finished } ?: return this
            keep.remove(retired.key)
        }
        keep[id] = review
        return copy(books = keep)
    }
    operator fun get(id: String) = senses[id] ?: SenseProgress()
    fun update(id: String, value: SenseProgress) = copy(senses = senses + (id to value))
    fun encode(): String {
        val entries = JSONObject()
        for ((id, state) in senses.toSortedMap()) entries.put(id, state.array())
        val doc = JSONObject().put("v", 1).put("items", entries).put("totals", totals.array())
        if (books.isNotEmpty()) {
            val pairs = JSONObject()
            for ((id, b) in books) pairs.put(id, JSONArray(listOf(b.first, b.second, b.result.ordinal, b.due)))
            doc.put("books", pairs)
        }
        return doc.toString()
    }

    companion object {
        private fun JSONArray.num(i: Int, max: Long): Long {
            val v = get(i)
            require(v is Int || v is Long)
            return getLong(i).also { require(it in 0..max) }
        }
        private fun JSONArray.count(i: Int, max: Int = 100_000_000) = num(i, max.toLong()).toInt()
        private fun JSONArray.time(i: Int) = num(i, 253402300799999L)
        fun decode(data: String, language: String): TransferProgress {
            require(data.length <= 256_000)
            val doc = JSONObject(data)
            require(doc.getInt("v") == 1)
            val items = doc.getJSONObject("items")
            require(items.length() <= 512)
            val records = items.keys().asSequence().associateWith { id ->
                require(TransferBank.byId(id)?.language == language)
                val a = items.getJSONArray(id)
                val extended = a.length() == 25
                require(a.length() == 19 || extended)
                val count = a.count(4)
                val unassisted = a.count(7, count)
                val production = a.count(14)
                val recallTrials = if (extended) a.count(20, unassisted) else 0
                val phrases = if (extended) a.count(21) else 0
                SenseProgress(Round.entries[a.count(0, Round.entries.lastIndex)], a.time(1), a.count(2, 1) == 1,
                    a.count(3, 6), count, a.count(5, count), a.count(6, count), unassisted,
                    a.count(8, unassisted), a.count(9, count), a.count(10, 7), a.count(11, 3),
                    a.time(12), a.time(13), production, a.count(15, production),
                    a.count(16, count), a.count(17, count), a.count(18, count),
                    recalledAlone = if (extended) a.count(19, recallTrials) else 0,
                    recallTrials = recallTrials, independentPhrases = phrases,
                    expressed = if (extended) a.count(22, phrases) else 0,
                    usedTarget = if (extended) a.count(23, phrases) else 0,
                    exampleShownAt = if (extended) a.time(24) else 0).also {
                    require(it.unassisted + it.aided == count && it.independent <= minOf(it.meanings, it.events))
                    // Some independent successes may predate the recall question.
                    require(it.independent <= unassisted - recallTrials + it.recalledAlone)
                }
            }
            val a = doc.getJSONArray("totals")
            require(a.length() == 9)
            val totals = PracticeTotals(a.count(0), a.count(1, a.count(0)), a.count(2), a.count(3),
                a.count(4, a.count(3)), a.count(5), a.count(6, a.count(5)), a.count(7, a.count(5)), a.count(8, a.count(5)))
            val pairs = if (doc.has("books")) doc.getJSONObject("books") else JSONObject()
            require(pairs.length() <= BOOK_LIMIT)
            val books = pairs.keys().asSequence().associateWith { id ->
                val row = pairs.getJSONArray(id)
                require(row.length() == 4 && historyId.matches(id))
                val first = row.getString(0)
                val second = row.getString(1)
                require(historyId.matches(first) && historyId.matches(second) && first != second)
                BookReview(first, second, BookResult.entries[row.count(2, BookResult.entries.lastIndex)], row.time(3))
                    .also { require(it.finished == (it.due == 0L)) }
            }
            return TransferProgress(records, totals, books)
        }
    }
}

internal object TransferStore {
    const val NAME = "reading-outcomes-v1"
    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun read(prefs: SharedPreferences, language: String): TransferProgress =
        prefs.getString(language, null)?.let { TransferProgress.decode(it, language) } ?: TransferProgress()

    @Synchronized fun change(context: Context, language: String, transform: (TransferProgress) -> TransferProgress) {
        val prefs = prefs(context)
        val current = read(prefs, language)
        val updated = transform(current)
        if (current != updated) prefs.edit().putString(language, updated.encode()).apply()
    }

    fun export(context: Context): String {
        val all = prefs(context).all
        val doc = JSONObject()
        Languages.ALL.map { it.tag }.sorted().forEach { tag ->
            (all[tag] as? String)?.let { doc.put(tag, TransferProgress.decode(it, tag).encode()) }
        }
        return doc.toString()
    }

    fun validate(raw: String): Map<String, String> = try {
        require(raw.length <= 1_100_000)
        val data = JSONObject(raw)
        data.keys().asSequence().associateWith { tag ->
            require(Languages.ALL.any { it.tag == tag })
            TransferProgress.decode(data.getString(tag), tag).encode()
        }
    } catch (_: Exception) {
        throw BackupFormatException("Повреждён прогресс практики чтения.")
    }

    @Synchronized fun restore(context: Context, raw: String) {
        val replacement = validate(raw)
        val editor = prefs(context).edit().clear()
        replacement.forEach { (tag, data) -> editor.putString(tag, data) }
        check(editor.commit())
    }
}
