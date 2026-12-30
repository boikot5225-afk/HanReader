package com.hanreader.app.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** Over the text one meaning is written, in the card all of them. */
class InlineGlossTest {
    @Test fun writesTheFirstMeaning() {
        for ((all, first) in listOf(
            "смотреть; выглядеть" to "смотреть",
            "просторный, воздушный" to "просторный",
            "один, единственный; холостой" to "один",
            "рассказывать, сказать ·" to "рассказывать ·",
            "говорят, что; это так" to "говорят, что",
            "останавливать(ся), прекращать" to "останавливать(ся)",
            "житель, представитель (-ец)" to "житель",
            "для книг (счёт)" to "для книг (счёт)",
            "злой (на кого; за что)" to "злой (на кого; за что)",
            "революция + партия" to "революция + партия",
            "дом" to "дом", "" to ""
        )) assertEquals(all, first, inlineGloss(all))
    }

    @Test fun keepsAPhraseWhole() {
        for (phrase in listOf("да, конечно", "ну, тогда", "быть (там), чтобы", "(послелог), в")) assertEquals(phrase, inlineGloss(phrase))
        // A translation chosen for this very place is not a list of synonyms.
        assertEquals("дом, милый дом ·", inlineGloss("дом, милый дом ·", exact = true))
        assertEquals("ждать", inlineGloss("ждать; ожидать", exact = true))
    }
}
