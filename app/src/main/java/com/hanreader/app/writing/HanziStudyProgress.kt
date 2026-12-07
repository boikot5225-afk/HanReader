package com.hanreader.app.writing

import android.content.Context
import android.util.AtomicFile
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

internal data class HanziMistake(val issue: HandwritingIssue, val skill: HanziSkill, val component: String?,
    val confusedWith: String?, val at: Long)

internal data class HanziProfile(
    val goal: HanziGoal? = null,
    val recognized: Boolean = false,
    val skills: Map<HanziSkill, HanziSkillProgress> = emptyMap(),
    val mistakes: List<HanziMistake> = emptyList(),
    val correction: HanziMistake? = null,
) {
    fun skill(skill: HanziSkill) = skills[skill] ?: HanziSkillProgress()
    fun record(skill: HanziSkill, issue: HandwritingIssue?, component: String?, confusedWith: String?, now: Long): HanziProfile {
        val mistake = issue?.let { HanziMistake(it, skill, component, confusedWith, now) }
        val previous = skill(skill)
        return copy(skills = skills + (skill to previous.rate(mistake == null, now)),
            mistakes = if (mistake != null) (listOf(mistake) + mistakes).take(24) else mistakes,
            correction = mistake ?: correction?.takeUnless { it.skill == skill })
    }
}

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

    private fun inkFile(sign: String) = AtomicFile(File(inkDir, "${sign.codePointAt(0).toString(16)}.json"))

    private fun encodeMistake(item: HanziMistake) = JSONObject().put("issue", item.issue.name).put("skill", item.skill.name)
        .put("part", item.component).put("similar", item.confusedWith).put("at", item.at)

    private fun decodeMistake(json: JSONObject): HanziMistake? {
        val issue = HandwritingIssue.entries.firstOrNull { it.name == json.optString("issue") } ?: return null
        val skill = HanziSkill.entries.firstOrNull { it.name == json.optString("skill") } ?: return null
        return HanziMistake(issue, skill, json.optString("part").ifBlank { null },
            json.optString("similar").ifBlank { null }, json.optLong("at"))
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
