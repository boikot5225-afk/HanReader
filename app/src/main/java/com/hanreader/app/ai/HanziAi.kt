package com.hanreader.app.ai

import org.json.JSONArray
import org.json.JSONObject

/** A component of the sign as the checked data describes it; [role] is "semantic", "phonetic" or null (unknown). */
data class HanziAiPart(val ids: String, val role: String?, val meaning: String?)

/** «Разобрать с ИИ»: the meaning of a sign through its components; [hint] only when a memory hint was asked for. */
data class HanziAiExplanation(val meaning: String, val parts: List<Pair<String, String>>, val usage: String?, val hint: String?)

/** A dictation sentence: [word] is one of the user's words and occurs in [sentence]. */
data class HanziAiSentence(val sentence: String, val word: String, val translation: String)

/**
 * Requests about one sign for the writing trainer. Only the sign, its checked analysis and the
 * user's words are sent; the answer is data and is checked against what was sent.
 */
object HanziAi {
    const val EXPLAIN = "hanzi_explain"
    const val SENTENCES = "hanzi_sentences"
    const val KANJI_EXPLAIN = "kanji_explain"
    const val KANJI_SENTENCES = "kanji_sentences"
    private const val MAX_WORDS = 12
    private const val MAX_KNOWN = 800

    fun explainPayload(sign: String, reading: String, gloss: String, structure: String?, radical: String?,
        parts: List<HanziAiPart>, words: List<String>, hint: Boolean, language: String = "zh"): JSONObject =
        JSONObject().put("task", if (language.startsWith("ja")) KANJI_EXPLAIN else EXPLAIN).put("target_language", "ru").put("sign", sign).put("reading", reading)
            .put("gloss", gloss).put("structure", structure ?: JSONObject.NULL).put("radical", radical ?: JSONObject.NULL)
            .put("parts", JSONArray(parts.map { part ->
                JSONObject().put("ids", part.ids).put("role", part.role ?: JSONObject.NULL).put("meaning", part.meaning ?: JSONObject.NULL)
            }))
            .put("words", JSONArray(words.take(MAX_WORDS))).put("want_hint", hint)

    /** Only verified graphic data and generated alternatives. Never include personal notes or ink. */
    fun personalize(payload: JSONObject, placement: List<String>, focus: String?, anchors: List<String>,
        variant: Int, previous: String?): JSONObject {
        require(variant in 0..2)
        val ids = payload.getJSONArray("parts")
        require(placement.size == ids.length() && placement.size >= 2)
        val parts = placement.indices.map { ids.getJSONObject(it).getString("ids") }
        val layout = parts.indices.joinToString(", ") { "${placement[it]} ${parts[it]}" }
        return JSONObject(payload.toString()).put("layout", layout)
            .put("focus", focus?.takeIf { id -> parts.any { id in it } })
            .put("anchors", JSONArray(anchors.distinct().take(3)))
            .put("variant", variant).put("avoid", previous?.take(300))
    }

    fun checkedExplanation(payload: JSONObject, answer: HanziAiExplanation): HanziAiExplanation {
        if (!payload.has("layout")) return answer
        val layout = payload.getString("layout")
        val hint = answer.hint.orEmpty().trim()
        val focus = payload.optString("focus")
        val previous = payload.optString("avoid")
        val valid = hint.contains(layout, ignoreCase = true) && hint.length <= 240 &&
            (focus.isBlank() || focus in hint) && hint != previous && hint.substringAfter(layout, "").trim().length >= 10
        if (!valid) throw AiResponseFailure(AiResponseProblem.VALUE)
        return answer
    }

    fun sentencesPayload(sign: String, words: List<Pair<String, String>>, known: Set<String>, language: String = "zh"): JSONObject =
        JSONObject().put("task", if (language.startsWith("ja")) KANJI_SENTENCES else SENTENCES).put("target_language", "ru").put("sign", sign)
            .put("words", JSONArray(words.take(MAX_WORDS).map { (word, translation) ->
                JSONObject().put("word", word).put("translation", translation)
            }))
            .put("known", known.take(MAX_KNOWN).joinToString(""))

    /** The user's words and known signs change with every saved card; the answer is kept for the sign itself. */
    fun key(model: String, payload: JSONObject): String {
        val stable = JSONObject(payload.toString()).apply { remove("words"); remove("known"); remove("avoid") }
        return AiContext.hash(JSONArray(listOf("hanzi-v1", model, stable.toString())).toString())
    }

    private fun text(o: JSONObject, name: String, max: Int, required: Boolean): String? {
        val v = o.opt(name)
        if (v == null || v == JSONObject.NULL) { if (required) throw AiResponseFailure(AiResponseProblem.VALUE); return null }
        val s = (v as? String)?.trim() ?: throw AiResponseFailure(AiResponseProblem.FORMAT)
        if (s.length > max || (required && s.isEmpty()) || s.any { it.isISOControl() && it != '\n' }) throw AiResponseFailure(AiResponseProblem.VALUE)
        return s.ifEmpty { null }
    }

    /** Notes about components that were not sent are dropped; a hint is kept only when it was asked for. */
    fun parseExplain(content: String, parts: Collection<String>, hint: Boolean): HanziAiExplanation {
        val root = AiContext.strictObject(content)
        val array = root.opt("parts") as? JSONArray ?: JSONArray()
        val notes = (0 until minOf(array.length(), 8)).mapNotNull { i ->
            val o = array.opt(i) as? JSONObject ?: return@mapNotNull null
            try {
                val ids = text(o, "ids", 16, true)!!
                if (ids !in parts) null else ids to text(o, "note", 300, true)!!
            } catch (_: AiResponseFailure) { null }
        }.distinctBy { it.first }
        return HanziAiExplanation(text(root, "meaning", 500, true)!!, notes, text(root, "usage", 400, false),
            if (hint) text(root, "hint", 300, false) else null)
    }

    fun json(e: HanziAiExplanation): JSONObject = JSONObject().put("meaning", e.meaning)
        .put("parts", JSONArray(e.parts.map { (ids, note) -> JSONObject().put("ids", ids).put("note", note) }))
        .put("usage", e.usage ?: JSONObject.NULL).put("hint", e.hint ?: JSONObject.NULL)

    private fun String.han() = codePoints().toArray().filter { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
        .map { String(Character.toChars(it)) }

    /**
     * Only sentences with one of [words] containing [sign], made of [known] signs, without digits
     * or Latin letters, and short enough to write by hand. A [japanese] sentence is mostly kana:
     * only its kanji are checked against [known], and two are enough.
     */
    fun parseSentences(content: String, sign: String, words: Collection<String>, known: Set<String>,
        japanese: Boolean = false): List<HanziAiSentence> {
        val root = AiContext.strictObject(content)
        val array = root.opt("sentences") as? JSONArray ?: throw AiResponseFailure(AiResponseProblem.FORMAT)
        return (0 until minOf(array.length(), 5)).mapNotNull { i ->
            val o = array.opt(i) as? JSONObject ?: return@mapNotNull null
            try {
                val sentence = text(o, "sentence", 60, true)!!
                val word = text(o, "word", 12, true)!!
                val translation = text(o, "translation", 300, true)!!
                val signs = sentence.han()
                val allowed = known + word.han()
                val clean = sentence.none { it.isDigit() || it in 'a'..'z' || it in 'A'..'Z' || it == '\n' }
                if (word in words && sign in word && word in sentence && signs.size in (if (japanese) 2 else 4)..20 && clean && signs.all(allowed::contains))
                    HanziAiSentence(sentence, word, translation) else null
            } catch (_: AiResponseFailure) { null }
        }.distinctBy { it.sentence }
    }

    fun json(sentences: List<HanziAiSentence>): JSONObject = JSONObject().put("sentences", JSONArray(sentences.map {
        JSONObject().put("sentence", it.sentence).put("word", it.word).put("translation", it.translation)
    }))
}
