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

// Request-only vocabulary. GeneratedBook deliberately keeps it out of EPUB metadata and continuations.
internal data class StoryWords(val targets: List<Pair<String, String>>, val familiar: List<String>) {
    init {
        require(targets.size in 1..5 && targets.all { (w, meaning) ->
            w.isNotBlank() && w.length <= 40 && meaning.isNotBlank() && meaning.length <= 240
        })
        require(familiar.size <= 24 && familiar.all { it.isNotBlank() && it.length <= 32 })
    }
}

internal data class TextSpec(val language: String, val level: String, val genre: TextGenre, val length: TextLength, val topic: String,
    val practice: StoryWords? = null) {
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

    private val japaneseWriting = mapOf(
        "JLPT N5" to """
            Пиши короткими предложениями с частыми словами и простой грамматикой, обычно в форме です・ます.
            Используй базовые кандзи в привычных словах: 人、日、山、川、学校、先生、本、男の人、小さい、見ました、行きます.
            Если привычное написание требует сложного кандзи, предпочти простое слово или естественное написание каной.
        """.trimIndent(),
        "JLPT N4" to """
            Используй обычное написание знакомых слов: 駅、町、図書館、買い物、待ち合わせ.
            Допустимы простые придаточные, разговорные формы, конструкции с て и короткие диалоги.
            Подбирай частые кандзи и понятные составные слова.
        """.trimIndent(),
        "JLPT N3" to """
            Пиши связными абзацами с привычными кандзи и распространёнными составными словами:
            連絡、理由、準備、変化. Используй придаточные и естественные связки между предложениями.
            Значение менее частых слов должно быть понятно из ситуации.
        """.trimIndent(),
        "JLPT N2" to """
            Используй обычную японскую орфографию, более точную и абстрактную лексику:
            状況、影響、解釈、判断. Варьируй длину предложений, подчинённые конструкции и регистр по жанру.
        """.trimIndent(),
        "JLPT N1" to """
            Пиши естественным японским для взрослого читателя, с соответствующим жанру регистром и идиоматикой.
            Используй литературную, официальную или специальную лексику, когда она нужна по смыслу.
            Не усложняй письмо искусственно редкими вариантами кандзи.
        """.trimIndent()
    )

    fun levels(language: String, hsk: HskSystem): List<String> = when (language) {
        Languages.CHINESE.tag -> hsk.levels.map { "${hsk.title} ${hsk.levelTitle(it)}" }
        Languages.JAPANESE.tag -> japaneseWriting.keys.toList()
        else -> listOf("A1", "A2", "B1", "B2", "C1", "C2")
    }

    fun payload(spec: TextSpec, previous: GeneratedChapter? = null, number: Int = 1): JSONObject {
        val cjk = spec.language.startsWith("ja") || spec.language.startsWith("zh")
        return JSONObject().put("task", TASK).put("language", spec.language).put("level", spec.level)
            .put("genre", spec.genre.label).put("chapter_number", number)
            .put("length", if (cjk) "${spec.length.characters} знаков" else "${spec.length.words} слов")
            .apply {
                if (spec.language == Languages.JAPANESE.tag) {
                    japaneseWriting[spec.level]?.let { put("writing_guide", it) }
                }
                if (spec.topic.isNotBlank()) put("topic", spec.topic)
                if (previous == null) spec.practice?.let { words ->
                    put("targets", JSONArray(words.targets.map { (word, meaning) ->
                        JSONObject().put("word", word).put("meaning", meaning)
                    }))
                    put("familiar", JSONArray(words.familiar))
                }
                if (previous != null) {
                    put("synopsis_so_far", previous.synopsis)
                    put("previous_ending", previous.paragraphs.joinToString("\n\n").takeLast(2500))
                }
            }
    }

    fun parse(reply: AiReply, spec: TextSpec): GeneratedChapter {
        if (!reply.finished) throw AiFailure("DeepSeek обрезал текст. Выбери меньшую длину или попробуй ещё раз.")
        val invalidText = "DeepSeek прислал неполный текст или ответ на другом языке. Можно попробовать ещё раз."
        val chapter = try {
            readChapter(AiContext.strictObject(reply.content))
        } catch (_: Exception) {
            throw AiFailure(invalidText)
        }
        val text = chapter.paragraphs.joinToString(" ")
        val correctScript = when (spec.language) {
            Languages.JAPANESE.tag -> text.any(JaScript::isKana)
            Languages.CHINESE.tag -> text.any { it.isHan() }
            else -> text.any { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }
        }
        if (!correctScript) throw AiFailure(invalidText)
        if (spec.language == Languages.JAPANESE.tag) {
            val kanji = text.filter { it.isHan() }
            val scriptLength = kanji.length + text.count(JaScript::isKana)
            // Catch exceptional kana-only output and isolated kanji in otherwise kana prose.
            // JLPT level and natural spelling are guided by the prompt, not a target density.
            if (kanji.length < (scriptLength + 39) / 40 ||
                (scriptLength >= 60 && kanji.toSet().size < 2)) {
                throw AiFailure("DeepSeek прислал японский текст почти целиком каной. Можно попробовать ещё раз.")
            }
        }
        val missing = spec.practice?.targets.orEmpty().map { it.first }.filterNot { word ->
            chapter.paragraphs.any { paragraph ->
                com.hanreader.app.WritingExercise.occurrences(paragraph, word, spec.language)
                    .any { paragraph.substring(it).equals(word, ignoreCase = true) }
            }
        }
        if (missing.isNotEmpty()) throw AiFailure("В тексте нет слов в заданной форме — " +
            missing.joinToString(" · ") + ". Книга не добавлена. Повторный запрос оплачивается отдельно.")
        return chapter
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
