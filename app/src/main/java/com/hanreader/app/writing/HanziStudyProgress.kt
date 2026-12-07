package com.hanreader.app.writing

import android.content.Context
import android.util.AtomicFile
import com.hanreader.app.WordCard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
    val confusedWith: String?, val at: Long, val soft: Boolean = false)

internal data class HanziProfile(
    val goal: HanziGoal? = null,
    val recognized: Boolean = false,
    val skills: Map<HanziSkill, HanziSkillProgress> = emptyMap(),
    val mistakes: List<HanziMistake> = emptyList(),
    val correction: HanziMistake? = null,
) {
    fun skill(skill: HanziSkill) = skills[skill] ?: HanziSkillProgress()
    /**
     * A remark keeps the success and goes to the history only. It becomes the next correction
     * when the same remark was already among the recent ones: a habit, not a single slip.
     */
    fun record(skill: HanziSkill, issue: HandwritingIssue?, component: String?, confusedWith: String?, now: Long,
        remark: HandwritingIssue? = null): HanziProfile {
        val mistake = issue?.let { HanziMistake(it, skill, component, confusedWith, now) }
        val note = if (mistake == null) remark?.let { HanziMistake(it, skill, component, null, now, soft = true) } else null
        val habit = note?.takeIf { mistakes.take(5).any { it.issue == note.issue && it.skill == skill } }
        val logged = mistake ?: note
        val previous = skill(skill)
        return copy(skills = skills + (skill to previous.rate(mistake == null, now)),
            mistakes = if (logged != null) (listOf(logged) + mistakes).take(24) else mistakes,
            correction = mistake ?: habit ?: correction?.takeUnless { it.skill == skill })
    }

    fun toggleGoal(target: HanziGoal) = copy(goal = if (goal == target) null else target)
}

/** Character progress and the last handwriting of each sign, as stored: one JSON text per sign. */
data class HanziBackup(val profiles: Map<String, String>, val ink: Map<String, String>)

internal class HanziProgressStore(context: Context) {
    private val storage = context.getSharedPreferences("hanzi_character_progress", Context.MODE_PRIVATE)
    private val inkDir = File(context.filesDir, "hanzi-ink")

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
        HanziBackup(storage.all.mapNotNull { (sign, value) -> (value as? String)?.let { sign to it } }.toMap(), ink)
    }

    /** Replaces everything with the copy; entries that do not parse are skipped. */
    fun restore(backup: HanziBackup) = synchronized(inkLock) {
        val editor = storage.edit().clear()
        backup.profiles.forEach { (sign, json) -> if (sign.isNotEmpty() && decode(json) != null) editor.putString(sign, json) }
        editor.commit()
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

    private fun decodeMistake(json: JSONObject): HanziMistake? {
        val issue = HandwritingIssue.entries.firstOrNull { it.name == json.optString("issue") } ?: return null
        val skill = HanziSkill.entries.firstOrNull { it.name == json.optString("skill") } ?: return null
        return HanziMistake(issue, skill, json.optString("part").ifBlank { null },
            json.optString("similar").ifBlank { null }, json.optLong("at"), json.optBoolean("soft"))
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
            json.optJSONObject("correction")?.let(::decodeMistake))
    }.getOrNull()

    private companion object {
        val inkLock = Any()
    }
}
