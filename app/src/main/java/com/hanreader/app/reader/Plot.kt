package com.hanreader.app.reader

internal enum class PlotBasis(val label: String) {
    FACT("Сказано прямо"),
    INFERENCE("Можно сделать вывод"),
    GUESS("Недостаточно данных")
}

internal data class PlotClaim(val text: String, val basis: PlotBasis, val explanation: String)
internal data class PlotStory(val text: String, val claims: List<PlotClaim>)

/** Original exercises, deliberately independent of the reader's chapter and vocabulary. */
internal object PlotBank {
    private fun fact(text: String, why: String) = PlotClaim(text, PlotBasis.FACT, why)
    private fun inference(text: String, why: String) = PlotClaim(text, PlotBasis.INFERENCE, why)
    private fun guess(text: String, why: String) = PlotClaim(text, PlotBasis.GUESS, why)

    private val stories = mapOf(
        "zh" to listOf(
            PlotStory("上车地点从东门改到了西门。小周一直在东门等，没赶上校车。", listOf(
                inference("Сяочжоу пропустил автобус из-за того, что ждал не у тех ворот.",
                    "Посадку перенесли к западным воротам, а он остался у восточных. Это объясняет опоздание."),
                guess("Сяочжоу не прочитал объявление.",
                    "Мы знаем, где он ждал. Видел ли он объявление, автор не сообщает."),
                fact("Сяочжоу не успел на школьный автобус.",
                    "没赶上校车 прямо означает, что он не успел на школьный автобус.")
            )),
            PlotStory("以前只有大学生可以报名。现在，所有年满十八岁的人都可以报名。小何今年二十岁，没上过大学。", listOf(
                fact("Сяохэ двадцать лет.", "小何今年二十岁 прямо называет возраст."),
                inference("Теперь Сяохэ может подать заявку.",
                    "Участвовать в отборе можно с 18 лет. Сяохэ уже 20, прежнее требование об учёбе отменили."),
                guess("Сяохэ уже подал заявку.", "Правила разрешают подать заявку. О решении Сяохэ ничего не сказано.")
            ))
        ),
        "en" to listOf(
            PlotStory("The lift was out of order. The only other way upstairs was the staircase. Tom went upstairs.", listOf(
                guess("Том спешил на встречу.", "Цель подъёма и спешка в рассказе не упомянуты."),
                fact("Лифт не работал.", "Out of order означает «не работает»."),
                inference("Том поднялся по лестнице.",
                    "Подняться можно было лишь на лифте или по лестнице. Лифт не работал, а Том оказался наверху.")
            )),
            PlotStory("The shop closes at six on Fridays. Last Friday, Mia arrived at seven in the evening. The door was locked.", listOf(
                inference("Мия пришла после закрытия.", "В пятницу магазин закрывается в шесть, а Мия пришла в семь вечера."),
                fact("Дверь была заперта.", "The door was locked сообщает это прямо."),
                guess("Мия забыла расписание.", "Она могла помнить часы работы и всё равно опоздать.")
            ))
        ),
        "es" to listOf(
            PlotStory("Solo se podía entrar con una invitación. A Luis se le había olvidado la suya en casa. El guardia no lo dejó pasar.", listOf(
                fact("Охранник не пропустил Луиса.", "No lo dejó pasar прямо описывает отказ."),
                guess("Луис вернулся домой за приглашением.", "О дальнейших действиях Луиса ничего не сказано."),
                inference("Причиной отказа стало отсутствие приглашения.",
                    "Вход был только по приглашению, а Луис забыл своё дома. Вместе эти детали объясняют отказ.")
            )),
            PlotStory("La biblioteca abre de lunes a viernes. Ayer era domingo. Ana devolvió un libro por el buzón de la entrada.", listOf(
                guess("Ана опоздала со сдачей книги.", "В рассказе нет срока возврата."),
                inference("Вчера был нерабочий день библиотеки.", "Воскресенье не входит в расписание с понедельника по пятницу."),
                fact("Ана вернула книгу через ящик у входа.", "Por el buzón de la entrada прямо указывает способ возврата.")
            ))
        ),
        "ja" to listOf(
            PlotStory("試合は雨で中止になりました。健太は試合を見るために駅まで来ていました。駅で中止を知り、家に帰りました。", listOf(
                inference("Кэнта вернулся домой из-за отмены матча.",
                    "Он ехал смотреть матч и повернул домой, когда узнал об отмене. Это объясняет его решение."),
                fact("Матч отменили из-за дождя.", "雨で中止 прямо называет причину отмены."),
                guess("Кэнте вернули деньги за билет.", "Нет сведений о покупке билета или возврате денег.")
            )),
            PlotStory("この店では現金しか使えません。美咲はカードしか持っていませんでした。何も買わずに店を出ました。", listOf(
                guess("Мисаки собиралась купить подарок.", "Не сказано, что она хотела приобрести."),
                fact("Мисаки ушла без покупок.", "何も買わずに означает «ничего не купив»."),
                inference("У Мисаки не было подходящего способа оплаты.",
                    "В магазине принимают только наличные, а у Мисаки была только карта.")
            ))
        )
    )

    fun forLanguage(language: String): List<PlotStory> =
        stories[language.substringBefore('-').lowercase()].orEmpty()
}

/** Keep actual adjacent text together. Cut unusually long paragraphs at a nearby boundary.
 * Offsets refer to the displayed string, so e.g. traditional characters remain unchanged. */
internal fun plotPassages(chapter: ChapterContent): List<String> = buildList {
    val passage = StringBuilder()
    fun flush() {
        if (passage.isNotEmpty()) add(passage.toString())
        passage.clear()
    }
    for (block in chapter.blocks) {
        if (block !is ReaderBlock.Text || block.heading) {
            flush()
            continue
        }
        val text = block.shown.trim()
        if (text.isEmpty()) continue
        if (passage.length + text.length >= 420) flush()
        var start = 0
        while (text.length - start > 420) {
            val limit = start + 420
            var end = limit
            while (end > start + 210 && text[end - 1] !in "。！？.!?\n ") end--
            if (end == start + 210) end = limit
            if (text[end - 1].isHighSurrogate()) end--
            val piece = text.substring(start, end).trim()
            if (piece.isNotEmpty()) add(piece)
            start = end
        }
        if (passage.isNotEmpty()) passage.append('\n')
        passage.append(text.substring(start).trim())
    }
    flush()
}
