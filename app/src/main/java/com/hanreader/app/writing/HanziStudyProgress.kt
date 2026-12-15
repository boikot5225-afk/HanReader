package com.hanreader.app.writing

import android.content.Context
import android.util.AtomicFile
import com.hanreader.app.WordCard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class LearningStage(val label: String) {
    New("Новый"), Learning("Изучаемый"), Consolidating("Закрепляемый"), Mastered("Освоенный")
}

internal enum class HanziGoal { Recognize, Write }
internal enum class HanziSkill(val title: String) {
    Structure("Структура"), Memory("Самостоятельное письмо"), Dictation("Диктант"),
}

internal data class HanziSkillProgress(val successes: Int = 0, val attempts: Int = 0, val due: Long = 0) {
    fun rate(remembered: Boolean, now: Long): HanziSkillProgress {
        if (remembered && successes > 0 && due > now) return copy(attempts = attempts + 1)
        val level = if (remembered) successes + 1 else (successes - 2).coerceAtLeast(0)
        val days = listOf(1, 3, 7, 14, 30, 60)
        val delay = if (remembered) days[(level - 1).coerceAtMost(days.lastIndex)] * 86_400_000L else 600_000L
        return HanziSkillProgress(level, attempts + 1, now + delay)
    }
}

internal enum class HanziStatus(val label: String) {
    Unchecked("не проверено"), Weak("требует повторения"), Confident("уверенно"),
}

/** Confident only after repeated success with the next check still ahead; one good attempt is not enough. */
internal fun HanziSkillProgress.status(now: Long) = when {
    attempts == 0 -> HanziStatus.Unchecked
    successes >= 2 && due > now -> HanziStatus.Confident
    else -> HanziStatus.Weak
}

/** Recognition comes from the reading reviews of saved words with the sign, the best one counts. */
internal fun recognitionStatus(sign: String, cards: List<WordCard>, markedKnown: Boolean, now: Long): HanziStatus {
    val reviewed = cards.filter { sign in it.word && (it.successfulReviews > 0 || it.recognitionLapses > 0) }
    return when {
        reviewed.any { it.successfulReviews >= 2 && it.nextReviewAt > now } -> HanziStatus.Confident
        reviewed.isNotEmpty() -> HanziStatus.Weak
        markedKnown -> HanziStatus.Confident
        else -> HanziStatus.Unchecked
    }
}

/** [soft]: a remark about a sign that was still accepted (proportions, stroke order). */
internal data class HanziMistake(val issue: HandwritingIssue, val skill: HanziSkill, val component: String?,
    val confusedWith: String?, val at: Long, val soft: Boolean = false, val stroke: Int? = null)

internal data class HanziProfile(
    val goal: HanziGoal? = null,
    val recognized: Boolean = false,
    val skills: Map<HanziSkill, HanziSkillProgress> = emptyMap(),
    val mistakes: List<HanziMistake> = emptyList(),
    val correction: HanziMistake? = null,
    /** Marked by the user as hard to remember. */
    val hard: Boolean = false,
    /** Graded writing without help (memory, dictation), oldest first: true when the sign was written. */
    val recent: List<Boolean> = emptyList(),
    /** Times the sign was forgotten after it was confident; three successes in a row reset it. */
    val lapses: Int = 0,
    val hintsUsed: Int = 0,
    val practice: HanziPracticeHistory = HanziPracticeHistory(),
    val technique: RecallCount = RecallCount(),
    val mnemonic: String = "",
    val learning: HanziLearning = HanziLearning(),
) {
    val stage: LearningStage get() {
        val memory = skill(HanziSkill.Memory)
        return when {
            memory.attempts == 0 && practice.lastExposure == 0L && hintsUsed == 0 &&
                skill(HanziSkill.Structure).attempts == 0 -> LearningStage.New
            memory.successes == 0 || correction?.issue == HandwritingIssue.Recall ||
                recent.lastOrNull() == false && difficult -> LearningStage.Learning
            memory.successes >= 3 && recent.lastOrNull() != false -> LearningStage.Mastered
            else -> LearningStage.Consolidating
        }
    }

    fun skill(skill: HanziSkill) = skills[skill] ?: HanziSkillProgress()

    /**
     * A hard sign gets a step-by-step analysis instead of plain repetition: marked by the user,
     * two misses among the last five graded attempts, or forgotten after it was confident.
     */
    val difficult: Boolean get() = hard || !streak() && (recent.takeLast(5).count { !it } >= 2 || lapses > 0)

    private fun streak() = recent.size >= 3 && recent.takeLast(3).all { it }

    /** The component forgotten most often in the recent mistakes of this sign. */
    fun weakPart(): String? = correction?.component ?: mistakes.asSequence().filter { !it.soft && it.component != null }.take(8)
        .groupingBy { it.component!! }.eachCount().maxByOrNull { it.value }?.key
    /**
     * A remark keeps the success and goes to the history only. It becomes the next correction
     * when the same remark was already among the recent ones: a habit, not a single slip.
     */
    fun record(skill: HanziSkill, issue: HandwritingIssue?, component: String?, confusedWith: String?, now: Long,
        remark: HandwritingIssue? = null, stroke: Int? = null): HanziProfile {
        val mistake = issue?.let { HanziMistake(it, skill, component, confusedWith, now, stroke = stroke) }
        val note = if (mistake == null) remark?.let { HanziMistake(it, skill, component, null, now, soft = true) } else null
        val habit = note?.takeIf { mistakes.take(5).any { it.issue == note.issue && it.skill == skill } }
        val logged = mistake ?: note
        val previous = skill(skill)
        val graded = skill != HanziSkill.Structure
        val history = if (graded) (recent + (mistake == null)).takeLast(8) else recent
        // Confident before this check: its due date has usually come, so the level counts, not the status.
        val lapse = graded && mistake != null && previous.successes >= 2
        val rated = previous.rate(mistake == null, now)
        // A recovered lapse needs an overnight check even if the old interval was several weeks.
        val next = if (skill == HanziSkill.Memory && mistake == null &&
            correction?.skill == skill && correction.issue == HandwritingIssue.Recall)
            rated.copy(due = now + 86_400_000L) else rated
        val updated = copy(skills = skills + (skill to next),
            mistakes = if (logged != null) (listOf(logged) + mistakes).take(24) else mistakes,
            correction = mistake ?: habit ?: correction?.takeUnless { it.skill == skill },
            recent = history, lapses = lapses + if (lapse) 1 else 0)
        return if (updated.streak()) updated.copy(lapses = 0) else updated
    }

    fun toggleGoal(target: HanziGoal) = copy(goal = if (goal == target) null else target)

    fun reviewSoon(skill: HanziSkill, now: Long): HanziProfile {
        val progress = skill(skill)
        val retryAt = now + 600_000
        val due = progress.due.takeIf { it > 0 }?.let { minOf(it, retryAt) } ?: retryAt
        return copy(skills = skills + (skill to progress.copy(due = due)))
    }

    fun recordHint(skill: HanziSkill, now: Long): HanziProfile =
        reviewSoon(skill, now).copy(hintsUsed = (hintsUsed.toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
}

/**
 * A component (氵, 攵, 青) across all signs: its own interval and the signs where it was forgotten.
 * A sign written correctly later leaves [misses]; a weak component gets its own exercises.
 */
internal data class HanziPartProgress(val progress: HanziSkillProgress = HanziSkillProgress(), val misses: List<String> = emptyList(),
    val accuracy: RecallCount = RecallCount(),
    val lastIndependent: Long = 0,
    val delayed: Map<Int, RecallCount> = emptyMap(),
    val transferSites: List<String> = emptyList()) {
    // Only the first test after a successful recall is eligible. Repeated attempts cannot inflate it.
    fun record(passed: Boolean, sign: String?, now: Long, assisted: Boolean = false): HanziPartProgress {
        val gap = now - lastIndependent
        val day = when {
            lastIndependent <= 0 -> null
            gap in 20 * 3600000L..36 * 3600000L -> 1
            gap in 6 * 86400000L..8 * 86400000L -> 7
            gap in 27 * 86400000L..33 * 86400000L -> 30
            else -> null
        }
        val success = passed && !assisted
        val stats = if (day == null) delayed else delayed +
            (day to delayed.getOrDefault(day, RecallCount()).add(success))
        if (assisted && passed) return copy(lastIndependent = 0, delayed = stats)
        val unresolved = if (success) misses - sign.orEmpty() else (listOfNotNull(sign) + misses).distinct().take(8)
        // Retain the source signs until the first delayed check, even after both are repaired.
        val sites = when {
            unresolved.size >= 2 -> unresolved.take(2)
            success && transferSites.isNotEmpty() && misses.isEmpty() && now >= progress.due -> emptyList()
            else -> transferSites
        }
        val next = progress.rate(success, now)
        val due = when {
            unresolved.isNotEmpty() -> minOf(next.due, now + 600000L)
            sites.isNotEmpty() && misses.isNotEmpty() -> now + 86400000L
            else -> next.due
        }
        return HanziPartProgress(next.copy(due = due), unresolved, accuracy.add(success),
            if (success) now else 0, stats, sites)
    }

    fun written(sign: String) = if (sign in misses) copy(misses = misses - sign) else this

    fun weak(now: Long) = misses.size >= 2 || misses.isNotEmpty() && progress.status(now) != HanziStatus.Confident
}

/** Character progress and the last handwriting of each sign, as stored: one JSON text per sign. */
data class HanziBackup(val profiles: Map<String, String>, val ink: Map<String, String>, val parts: Map<String, String> = emptyMap())

internal class HanziProgressStore(context: Context, script: WritingScript = WritingScript.CHINESE) {
    private val storage = context.getSharedPreferences(script.progressPrefs, Context.MODE_PRIVATE)
    private val partStorage = context.getSharedPreferences(script.partPrefs, Context.MODE_PRIVATE)
    private val inkDir = File(context.filesDir, script.inkDir)

    fun parts(): Map<String, HanziPartProgress> = partStorage.all.mapNotNull { (part, value) ->
        (value as? String)?.let { decodePart(it) }?.let { part to it }
    }.toMap()

    fun savePart(part: String, value: HanziPartProgress) {
        val json = JSONObject().put("skill", JSONArray().put(value.progress.successes).put(value.progress.attempts).put(value.progress.due))
            .put("misses", JSONArray(value.misses)).put("accuracy", value.accuracy.encodeCount())
            .put("transferSites", JSONArray(value.transferSites))
            .put("lastIndependent", value.lastIndependent)
            .put("delayed", JSONObject().apply {
                value.delayed.forEach { (day, count) -> put(day.toString(), count.encodeCount()) }
            })
        partStorage.edit().putString(part, json.toString()).apply()
    }

    fun all(): Map<String, HanziProfile> = storage.all.mapNotNull { (sign, value) ->
        (value as? String)?.let { decode(it) }?.let { sign to it }
    }.toMap()

    fun save(sign: String, profile: HanziProfile) {
        val json = JSONObject().put("goal", profile.goal?.name).put("known", profile.recognized)
            .put("skills", JSONObject().apply { profile.skills.forEach { (skill, progress) ->
                put(skill.name, JSONArray().put(progress.successes).put(progress.attempts).put(progress.due))
            } })
            .put("mistakes", JSONArray(profile.mistakes.map(::encodeMistake)))
            .put("correction", profile.correction?.let(::encodeMistake))
            .put("hard", profile.hard).put("recent", profile.recent.joinToString("") { if (it) "1" else "0" })
            .put("lapses", profile.lapses).put("hintsUsed", profile.hintsUsed)
            .put("technique", JSONArray().put(profile.technique.checks).put(profile.technique.correct))
            .put("mnemonic", profile.mnemonic)
            .put("learning", profile.learning.encode())
            .put("practice", profile.practice.takeUnless { it == HanziPracticeHistory() }?.encode())
        storage.edit().putString(sign, json.toString()).apply()
    }

    fun rememberInk(sign: String, drawing: List<List<StrokePoint>>) = synchronized(inkLock) {
        if (drawing.isEmpty()) return@synchronized
        inkDir.mkdirs()
        val file = inkFile(sign)
        val stream = file.startWrite()
        try {
            val json = JSONArray(drawing.map { stroke -> JSONArray(stroke.map { JSONArray().put(it.x).put(it.y) }) })
            stream.write(json.toString().toByteArray())
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun ink(sign: String): List<List<StrokePoint>> = synchronized(inkLock) { runCatching {
        val json = JSONArray(inkFile(sign).readFully().decodeToString())
        (0 until json.length()).map { s ->
            val stroke = json.getJSONArray(s)
            (0 until stroke.length()).map { p ->
                val point = stroke.getJSONArray(p)
                StrokePoint(point.getDouble(0).toFloat(), point.getDouble(1).toFloat())
            }
        }
    }.getOrDefault(emptyList()) }

    fun export(): HanziBackup = synchronized(inkLock) {
        val ink = inkDir.listFiles().orEmpty().mapNotNull { file ->
            val code = file.name.removeSuffix(".json").takeIf { file.name.endsWith(".json") }?.toIntOrNull(16)
                ?.takeIf(Character::isValidCodePoint) ?: return@mapNotNull null
            runCatching { String(Character.toChars(code)) to AtomicFile(file).readFully().decodeToString() }.getOrNull()
        }.toMap()
        HanziBackup(storage.all.mapNotNull { (sign, value) -> (value as? String)?.let { sign to it } }.toMap(), ink,
            partStorage.all.mapNotNull { (part, value) -> (value as? String)?.let { part to it } }.toMap())
    }

    /** Replaces everything with the copy; entries that do not parse are skipped. */
    fun restore(backup: HanziBackup) = synchronized(inkLock) {
        val editor = storage.edit().clear()
        backup.profiles.forEach { (sign, json) -> if (sign.isNotEmpty() && decode(json) != null) editor.putString(sign, json) }
        editor.commit()
        val parts = partStorage.edit().clear()
        backup.parts.forEach { (part, json) -> if (part.isNotEmpty() && decodePart(json) != null) parts.putString(part, json) }
        parts.commit()
        inkDir.deleteRecursively()
        backup.ink.forEach { (sign, json) ->
            val drawing = runCatching { JSONArray(json) }.getOrNull() ?: return@forEach
            if (sign.isEmpty()) return@forEach
            inkDir.mkdirs()
            val file = inkFile(sign)
            val stream = file.startWrite()
            try {
                stream.write(drawing.toString().toByteArray())
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
        }
    }

    private fun inkFile(sign: String) = AtomicFile(File(inkDir, "${sign.codePointAt(0).toString(16)}.json"))

    private fun encodeMistake(item: HanziMistake) = JSONObject().put("issue", item.issue.name).put("skill", item.skill.name)
        .put("part", item.component).put("similar", item.confusedWith).put("at", item.at).put("soft", item.soft)
        .put("stroke", item.stroke)

    private fun decodeMistake(json: JSONObject): HanziMistake? {
        val issue = HandwritingIssue.entries.firstOrNull { it.name == json.optString("issue") } ?: return null
        val skill = HanziSkill.entries.firstOrNull { it.name == json.optString("skill") } ?: return null
        return HanziMistake(issue, skill, json.optString("part").ifBlank { null },
            json.optString("similar").ifBlank { null }, json.optLong("at"), json.optBoolean("soft"),
            json.optInt("stroke", -1).takeIf { it >= 0 })
    }

    private fun decode(value: String): HanziProfile? = runCatching {
        val json = JSONObject(value)
        val skills = HanziSkill.entries.mapNotNull { skill ->
            val data = json.optJSONObject("skills")?.optJSONArray(skill.name) ?: return@mapNotNull null
            skill to HanziSkillProgress(data.optInt(0), data.optInt(1), data.optLong(2))
        }.toMap()
        val history = json.optJSONArray("mistakes") ?: JSONArray()
        HanziProfile(HanziGoal.entries.firstOrNull { it.name == json.optString("goal") }, json.optBoolean("known"), skills,
            (0 until history.length()).mapNotNull { history.optJSONObject(it)?.let(::decodeMistake) },
            json.optJSONObject("correction")?.let(::decodeMistake), json.optBoolean("hard"),
            json.optString("recent").takeLast(8).map { it == '1' }, json.optInt("lapses"),
            json.optInt("hintsUsed").coerceAtLeast(0), HanziPracticeHistory.decode(json.optJSONObject("practice")),
            json.optJSONArray("technique")?.let { RecallCount(it.optInt(0), it.optInt(1)) } ?: RecallCount(),
            json.optString("mnemonic").take(240), HanziLearning.decode(json.optJSONObject("learning")))
    }.getOrNull()

    private fun decodePart(value: String): HanziPartProgress? = runCatching {
        val json = JSONObject(value)
        val data = json.getJSONArray("skill")
        val misses = json.optJSONArray("misses") ?: JSONArray()
        HanziPartProgress(HanziSkillProgress(data.optInt(0), data.optInt(1), data.optLong(2)),
            (0 until misses.length()).mapNotNull { misses.optString(it).ifBlank { null } }, json.optJSONArray("accuracy").readCount(),
            json.optLong("lastIndependent"), listOf(1, 7, 30).mapNotNull { day ->
                json.optJSONObject("delayed")?.optJSONArray(day.toString())?.let { day to it.readCount() }
            }.toMap(), (0..1).mapNotNull { json.optJSONArray("transferSites")?.optString(it)?.takeIf(String::isNotBlank) })
    }.getOrNull()

    private companion object {
        val inkLock = Any()
    }
}
