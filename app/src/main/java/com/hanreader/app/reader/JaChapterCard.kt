package com.hanreader.app.reader

import com.hanreader.app.ja.JaCardMeaning
import com.hanreader.app.ja.JaEngine
import com.hanreader.app.lang.LanguageModule

/** The meaning of the place [here] for a card of the dictionary form [word]: 動きません «не двигаются» gives 動く «двигаться». */
internal fun chapterCardMeaning(engine: LanguageModule, chapter: ChapterContent, word: String, here: MeaningGroup): String {
    if (engine !is JaEngine || !here.source.contextual || here.source == MeaningSource.USER) return here.meaning
    val token = (chapter.blocks.getOrNull(here.block) as? ReaderBlock.Text)?.tokens?.firstOrNull { it.start == here.start && it.end == here.end }
        ?: return here.meaning
    return JaCardMeaning.of(engine, word, engine.lemmaReading(token), token.text, here.meaning)
}
