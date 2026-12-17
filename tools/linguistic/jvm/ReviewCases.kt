package com.hanreader.app.ai

/** The public workflow exercises the same decisions as the app, without a model or API key. */
fun main() {
    var cases = 0
    fun route(language: String, word: String, gloss: String, expected: Boolean, lemma: String = word,
              following: String = "", base: String = "слово", proposed: Boolean = false, expanded: Boolean = false) {
        val text = word + following
        val term = AiTerm("t", word, lemma, base, 0, word.length, text)
        check(TranslationReview.needsReview(language, text, term, gloss, proposed, expanded) == expected) {
            "Unexpected review decision for $language $text"
        }
        cases++
    }
    fun guard(language: String, word: String, base: String, gloss: String, expected: Boolean, reading: String? = null) {
        val term = AiTerm("t", word, word, base, 0, word.length, word, reading)
        check(TranslationReview.suspectSingleWord(language, term, gloss) == expected) {
            "Unexpected single-word guard for $language $word / $gloss"
        }
        cases++
    }
    route("en-US", "house", "дом", false)
    route("en-US", "house", "дом", true, proposed = true)
    route("en-US", "house", "дом", true, expanded = true)
    route("en-US", "house", "дом", true, base = "")
    route("en-US", "walk", "идти", true, following = " away")
    route("en-US", "walk", "идти", false, following = " somewhere")
    route("en-US", "had", "имел", true, lemma = "have")
    route("en-US", "elbow room", "свобода", true)
    route("es-ES", "salió", "вышел", true, lemma = "salir")
    route("es-ES", "camisa", "рубашка", false)
    route("zh-CN", "书", "книга", false)
    route("zh-CN", "张", "Чжан", true)
    route("zh-CN", "张", "развернуть", false)
    route("zh-CN", "个", "один", true)
    guard("en-US", "a", "артикль", "какой-то", false)
    guard("en-US", "the", "определённый артикль", "под дождь", true)
    guard("es-ES", "una", "неопределённый артикль", "на", true)
    guard("es-ES", "se", "показатель возвратности", "себя", true)
    guard("es-ES", "se", "ему", "себя", false)
    guard("es-ES", "para", "про (себя)", "для", true)
    guard("es-ES", "de", "род. падеж (выше чего?)", "НИЖЕ", true)
    guard("zh-CN", "了", "частица завершения", "увидел", true, "le")
    guard("zh-CN", "着", "аспектная частица", "продолжающееся действие", false, "zhe")
    guard("zh-CN", "着", "попасть", "попал", false, "zháo")
    println("Passed $cases offline translation review cases")
}
