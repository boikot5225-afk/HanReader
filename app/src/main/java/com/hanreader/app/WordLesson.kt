package com.hanreader.app

internal data class Usage(val text: String, val translation: String)

internal data class WordLesson(
    val explanation: String,
    val examples: List<Usage>,
    val combinations: List<Usage>,
    val generated: Boolean = false
) {
    fun practiceExample(card: WordCard): Usage? {
        val recent = CardLearning.recent(card)
        if (recent.isEmpty()) return null
        val streak = recent.takeWhile { !it.correct }.size
        if (streak > 0) return examples[(streak - 1) % examples.size]
        // Revisit the source after a successful recovery and regularly thereafter.
        if (recent.getOrNull(1)?.correct == false || recent.size % 3 == 0) return null
        return examples[(recent.size - 1) % examples.size]
    }
}

/** Hand-authored lessons for specific senses. Don't infer compound meaning by joining dictionary glosses. */
internal object ChineseLessons {
    private data class Entry(val sense: Regex, val lesson: WordLesson)
    private fun lesson(sense: String, explanation: String, short: Usage, medium: Usage, vararg phrases: Usage) =
        Entry(Regex(sense, RegexOption.IGNORE_CASE), WordLesson(explanation, listOf(short, medium), phrases.toList()))

    private val lessons = mapOf(
        "拆开" to lesson("вскры|откры|распаков|раскры|разверну",
            "拆 chāi — разбирать, 开 kāi — разомкнуть. Первая часть называет действие, вторая показывает его результат.",
            Usage("请拆开包装。", "Распакуйте, пожалуйста."), Usage("他小心地拆开了包裹。", "Он осторожно распаковал посылку."),
            Usage("拆开包装", "распаковать"), Usage("拆开信封", "вскрыть конверт")),
        "出示" to lesson("предъяв|показ|показыв",
            "出 chū — наружу, 示 shì — показывать. Обычно речь о документе, который показывают для проверки.",
            Usage("请出示证件。", "Предъявите документы."), Usage("进门时要出示学生证。", "При входе нужно предъявить студенческий билет."),
            Usage("出示护照", "предъявить паспорт"), Usage("出示车票", "показать билет")),
        "刑侦" to lesson("уголов|кримин|расслед|розыск",
            "Сокращение от 刑事侦查. 刑事 xíngshì — уголовный, 侦查 zhēnchá — расследовать.",
            Usage("他做刑侦工作。", "Он занимается уголовными расследованиями."), Usage("她刚调到刑侦部门。", "Её недавно перевели в уголовный розыск."),
            Usage("刑侦队", "группа уголовного розыска"), Usage("刑侦工作", "расследование преступлений")),
        "矛盾" to lesson("противореч|конфликт|разногласи",
            "矛 máo — копьё, 盾 dùn — щит. Продавец хвалит непробиваемый щит и копьё, пробивающее всё. Что будет, если ударить этим копьём в этот щит?",
            Usage("这不矛盾。", "Здесь нет противоречия."), Usage("他的话前后矛盾。", "Его слова противоречат друг другу."),
            Usage("解决矛盾", "разрешить конфликт"), Usage("自相矛盾", "противоречить самому себе")),
        "权力" to lesson("власт|полномоч",
            "权 quán — полномочия, 力 lì — сила. 权力 обозначает возможность принимать обязательные для других решения. Созвучное 权利 означает право.",
            Usage("他没有这个权力。", "У него нет таких полномочий."), Usage("任何人都不能滥用权力。", "Никто не должен злоупотреблять властью."),
            Usage("行使权力", "осуществлять полномочия"), Usage("滥用权力", "злоупотреблять властью")),
        "百口莫辩" to lesson("оправд|защит|объясн|доказ|возраз",
            "Идиома. 百口 — даже сотня ртов, 莫辩 — невозможно оправдаться. Образ передаёт бессилие перед обвинениями.",
            Usage("我真是百口莫辩。", "Я никак не могу оправдаться."), Usage("大家都不信他，他百口莫辩。", "Никто ему не верит, и он не может оправдаться."),
            Usage("让人百口莫辩", "лишить человека возможности оправдаться")),
        "辩护" to lesson("защит|защищ|оправд",
            "辩 biàn — приводить доводы, 护 hù — защищать. За кого выступают, часто указывают после 为.",
            Usage("他为我辩护。", "Он выступил в мою защиту."), Usage("律师正在为被告辩护。", "Адвокат защищает подсудимого."),
            Usage("为自己辩护", "защищать себя"), Usage("辩护律师", "адвокат защиты")),
        "辩" to lesson("спор|доказыв|аргумент|возраж",
            "辩 biàn — спорить, приводить доводы. В речи часто встречается в сочетаниях. В 辩论 акцент на дискуссии, в 辩护 — на защите.",
            Usage("别跟他辩。", "Не спорь с ним."), Usage("这件事没什么好辩的。", "Здесь не о чем спорить."),
            Usage("争辩", "спорить"), Usage("辩论", "дискутировать")),
        "口供" to lesson("показани|допрос|признани",
            "口 kǒu — рот, устная речь. 供 gòng здесь связано с дачей показаний. Обычно речь о показаниях подозреваемого или обвиняемого.",
            Usage("他改了口供。", "Он изменил показания."), Usage("警方正在核实他的口供。", "Полиция проверяет его показания."),
            Usage("核实口供", "проверить показания"), Usage("推翻口供", "отказаться от прежних показаний")),
        "开庭" to lesson("суд|заседани",
            "开 kāi — начинать, 庭 tíng — суд. Вместе обозначают начало судебного заседания.",
            Usage("明天开庭。", "Завтра состоится судебное заседание."), Usage("法官宣布现在开庭。", "Судья объявил заседание открытым."),
            Usage("开庭时间", "время начала заседания"), Usage("公开开庭", "проводить открытое заседание")),
        "民主" to lesson("демократ",
            "民 mín — народ, 主 zhǔ — хозяин. В основе понятия лежит идея участия народа в управлении.",
            Usage("他们支持民主。", "Они поддерживают демократию."), Usage("大家都在讨论民主制度。", "Все обсуждают демократическую систему."),
            Usage("民主制度", "демократическая система"), Usage("民主选举", "демократические выборы")),
        "所" to lesson("частица|перед глаголом",
            "所 suǒ перед глаголом указывает на объект действия. В 他所说的话 человек говорит, а 话 — то, что он говорит.",
            Usage("这是我所知道的。", "Это то, что я знаю."), Usage("我记得他所说的话。", "Я помню то, что он сказал."),
            Usage("所涉及的问题", "затрагиваемые вопросы"), Usage("所需要的东西", "то, что нужно")),
        "一股" to lesson("запах",
            "一 yī — один, 股 gǔ здесь употребляется как счётное слово. Перед 气味 и 味儿 указывает на ощутимый запах.",
            Usage("有一股香味。", "Чувствуется аромат."), Usage("屋里有一股奇怪的味道。", "В комнате странно пахнет."),
            Usage("一股烟味", "запах дыма"), Usage("一股难闻的气味", "неприятный запах"))
    )

    private val disassemble = lesson("разобр|разбир|разъедин",
        "拆 chāi — разбирать, 开 kāi указывает на результат. Целый предмет разделили на части.",
        Usage("拆开这台机器。", "Разбери этот механизм."), Usage("他把旧钟拆开了。", "Он разобрал старые часы."),
        Usage("拆开机器", "разобрать механизм"), Usage("拆开闹钟", "разобрать будильник"))

    fun find(card: WordCard): WordLesson? {
        if (!card.language.startsWith("zh")) return null
        val entry = lessons[card.word] ?: return null
        val matches = entry.sense.containsMatchIn(card.translation)
        if (card.word == "拆开" && disassemble.sense.containsMatchIn(card.translation)) {
            // A mixed gloss does not establish which sense applies in this particular sentence.
            return if (matches) null else disassemble.lesson
        }
        return entry.lesson.takeIf { matches }
    }
}

/** A contiguous clause from a saved example. Never attach the full translation to a fragment. */
internal fun shortContext(card: WordCard, text: String): String? {
    val limit = if (card.language.startsWith("zh") || card.language.startsWith("ja")) 26 else 75
    if (text.length <= limit || text.length > 4000) return null
    val range = WritingExercise.occurrences(text, card.word, card.language).singleOrNull() ?: return null
    val breaks = "。？！；，、,.!?;\n"
    val start = text.lastIndexOfAny(breaks.toCharArray(), range.first - 1) + 1
    val end = text.indexOfAny(breaks.toCharArray(), range.last + 1).takeIf { it >= 0 } ?: text.length
    val clip = text.substring(start, end).trim()
    if (clip.length > limit || !WordPractice.hasContext(card, clip)) return null
    return (if (start > 0) "…" else "") + clip + (if (end < text.lastIndex) "…" else "")
}
