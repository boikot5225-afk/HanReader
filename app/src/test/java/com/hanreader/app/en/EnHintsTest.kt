package com.hanreader.app.en

import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.TokenKind
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** The engine as the app loads it: dictionary, context rules, checked hints and usage. */
class EnHintsTest {
    companion object {
        val engine by lazy {
            val dir = File("src/main/assets/en")
            fun open(name: String) = File(dir, name).inputStream()
            fun rules(name: String) = File(dir, name).useLines { ContextRules.parse(it) }
            EnEngine(EnDictionary.read(open("dict.tsv"), open("forms.tsv"), open("ranks.tsv"), open("manual.tsv")),
                rules = rules("context.tsv"), hints = open("hints.tsv").use(EnHints::read), usage = rules("usage.tsv"))
        }
    }

    private fun tokens(text: String) = engine.chapter(listOf(text), TextOptions())(text).tokens
    private fun hint(text: String, word: String) = engine.glossShort(tokens(text).first { it.text == word }).orEmpty()

    @Test fun frequentWordsHaveTheirUsualMeaning() {
        for ((word, meaning) in listOf("would" to "бы", "our" to "наш", "red" to "красный", "people" to "люди", "never" to "никогда",
            "do" to "делать", "see" to "видеть", "may" to "мочь", "make" to "делать", "been" to "быть", "bed" to "кровать",
            "book" to "книга", "things" to "вещь", "means" to "средство", "could" to "мог", "colour" to "цвет", "feed" to "кормить"))
            assertTrue("$word: ${engine.glossShort(word)}", engine.glossShort(word)!!.startsWith(meaning))
        assertTrue(engine.cardTranslation("would", null)!!.startsWith("бы"))
        // Labels, footnote numbers and stress marks are not the meaning.
        for (word in engine.dictionary.rankedWords.filterValues { it <= 3000 }.keys.filter { it[0].isLowerCase() && it != "marie" && it != "sam" }) {
            val short = engine.glossShort(word) ?: continue
            assertFalse("$word: $short", short.contains('\u0301') || Regex("\\[\\d+]|^(?:вариант|то же|разг\\.|матем\\.|неисч\\.)").containsMatchIn(short))
        }
    }

    @Test fun neighboursChooseTheMeaning() {
        for ((text, word, meaning) in listOf(
            Triple("He missed the train.", "missed", "опоздать"), Triple("I miss you.", "miss", "скучать"),
            Triple("The alarm went off.", "went", "сработать"), Triple("The lights went out.", "went", "погаснуть"),
            Triple("I used to live in London.", "used", "раньше"), Triple("He is used to it.", "used", "привыкший"),
            Triple("He used a knife.", "used", "использовать"), Triple("They played tennis on the court.", "court", "корт"),
            Triple("The court found him guilty.", "court", "суд"), Triple("Our team won the match.", "match", "матч"),
            Triple("He struck a match.", "match", "спичка"), Triple("She was mean to him.", "mean", "злой"),
            Triple("What does it mean?", "mean", "значить"), Triple("What music do you like?", "like", "нравиться"),
            Triple("At first I was afraid.", "At", "сначала"), Triple("Well, let us go.", "Well", "ну"),
            Triple("Look at that bird!", "Look", "смотреть"), Triple("For the first time she smiled.", "first", "первый раз"),
            Triple("There was a light in the window.", "light", "свет"), Triple("It is a light bag.", "light", "лёгкий"),
            Triple("He walked quickly down the steps.", "down", "вниз"), Triple("I see the two houses.", "I", "я"),
            Triple("I see the two houses.", "two", "два"), Triple("She is coming to meet me.", "coming", "приходить"),
            Triple("There is some soup left.", "left", "оставаться"), Triple("A woman in a red scarf waved.", "red", "красный")))
            assertTrue("$text ${hint(text, word)}", hint(text, word).startsWith(meaning))
        assertTrue(tokens("Leaves fall in the fall.").none { it.pinyin == IN_PHRASE })
    }

    @Test fun peopleAreNotOrdinaryWords() {
        fun names(text: String) = tokens(text).let { t -> engine.sureNames(t).map { t[it.first].text } }
        assertEquals(listOf("Rose", "Will"), names("Rose gave Will a rose."))
        assertEquals(listOf("Mark"), names("Mark will mark the papers."))
        assertEquals(listOf("John's"), names("John's car is red."))
        assertEquals(emptyList<String>(), names("Will you come in May?"))
        assertTrue(hint("It may rain in May.", "May").startsWith("май"))
        assertTrue(hint("Will you come?", "Will").startsWith("буду"))
        assertEquals("мистер", hint("Mr. Smith is here.", "Mr"))
    }

    @Test fun correctedHintsDoNotPayForStoredAnswersAgain() {
        // What 0.53.1 sent and keyed: the first dictionary sense and its dictionary form.
        fun before(text: String, word: String) = engine.before(tokens(text).first { it.text == word }).let { it.base to it.lemma }
        assertEquals("опоздает ли автобус." to "would", before("She would come.", "would"))
        assertEquals("промахнуться" to "miss", before("He missed the train.", "missed"))
        assertEquals("светить", before("Look at that bird!", "Look").first)
        val text = "He saw our old house."
        for (t in tokens(text).filter { it.kind == TokenKind.HAN }) assertNotNull(engine.before(t).base)
    }
}
