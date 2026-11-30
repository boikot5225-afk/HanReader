package com.hanreader.app.ai

import com.hanreader.app.ja.JaScript
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.HskSystem
import com.hanreader.app.zh.isHan
import org.json.JSONArray
import org.json.JSONObject

internal enum class TextGenre(val label: String) {
    STORY("Рассказ"), ADVENTURE("Приключения"), DETECTIVE("Детектив"),
    FANTASY("Фэнтези"), HORROR("Хоррор"), DIALOGUE("Диалог"), ARTICLE("Научпоп")
}

internal enum class TextLength(val label: String, val words: String, val characters: String, val maxTokens: Int) {
    SHORT("Короткий", "180–300", "400–650", 2300),
    LONG("Подлиннее", "450–700", "850–1400", 4200)
}

internal enum class TextModel(val id: String, val label: String) {
    PRO("deepseek-v4-pro", "Pro"), FLASH("deepseek-flash", "Flash")
}

internal data class TextSpec(val language: String, val level: String, val genre: TextGenre, val length: TextLength, val topic: String) {
    init {
        require(language in Languages.ALL.map { it.tag })
        require(level.isNotBlank() && level.length <= 40 && topic.length <= GeneratedText.TOPIC_LIMIT)
    }
}

internal data class GeneratedChapter(val title: String, val paragraphs: List<String>, val synopsis: String) {
    init {
        require(title.length in 1..120 && title.isNotBlank() && !title.any(Char::isISOControl))
        require(paragraphs.size in 1..40 && paragraphs.all { it.length in 1..2500 && it.isNotBlank() } &&
            paragraphs.sumOf { it.length } <= 16_000)
        require(synopsis.length <= 1200 && synopsis.isNotBlank())
    }
}

internal object GeneratedText {
    const val TASK = "generate_reading"
    const val TOPIC_LIMIT = 400

    fun levels(language: String, hsk: HskSystem): List<String> = when (language) {
        Languages.CHINESE.tag -> hsk.levels.map { "${hsk.title} ${hsk.levelTitle(it)}" }
        Languages.JAPANESE.tag -> (5 downTo 1).map { "JLPT N$it" }
        else -> listOf("A1", "A2", "B1", "B2", "C1", "C2")
    }

    fun payload(spec: TextSpec, previous: GeneratedChapter? = null, number: Int = 1): JSONObject {
        val cjk = spec.language.startsWith("ja") || spec.language.startsWith("zh")
        return JSONObject().put("task", TASK).put("language", spec.language).put("level", spec.level)
            .put("genre", spec.genre.label).put("chapter_number", number)
            .put("length", if (cjk) "${spec.length.characters} знаков" else "${spec.length.words} слов")
            .apply {
                if (spec.topic.isNotBlank()) put("topic", spec.topic)
                if (previous != null) {
                    put("synopsis_so_far", previous.synopsis)
                    put("previous_ending", previous.paragraphs.joinToString("\n\n").takeLast(2500))
                }
            }
    }

    fun parse(reply: AiReply, spec: TextSpec): GeneratedChapter {
        if (!reply.finished) throw AiFailure("DeepSeek обрезал текст. Выбери меньшую длину или попробуй ещё раз.")
        return try {
            val root = AiContext.strictObject(reply.content)
            val chapter = readChapter(root)
            val text = chapter.paragraphs.joinToString(" ")
            val correctScript = when (spec.language) {
                Languages.JAPANESE.tag -> text.any(JaScript::isKana)
                Languages.CHINESE.tag -> text.any { it.isHan() }
                else -> text.any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
            }
            require(correctScript)
            chapter
        } catch (_: Exception) {
            throw AiFailure("DeepSeek прислал неполный текст или ответ на другом языке. Можно попробовать ещё раз.")
        }
    }

    fun readChapter(root: JSONObject): GeneratedChapter {
        fun string(value: Any) = (value as String).trim().also { s ->
            require(s.none { it.isISOControl() && it !in "\n\r\t" })
        }
        val paragraphs = root.getJSONArray("paragraphs")
        require(paragraphs.length() in 1..40)
        return GeneratedChapter(string(root.get("title")), List(paragraphs.length()) { string(paragraphs.get(it)) },
            string(root.get("synopsis")))
    }

    fun writeChapter(chapter: GeneratedChapter): JSONObject = JSONObject().put("title", chapter.title)
        .put("paragraphs", JSONArray(chapter.paragraphs)).put("synopsis", chapter.synopsis)
}
