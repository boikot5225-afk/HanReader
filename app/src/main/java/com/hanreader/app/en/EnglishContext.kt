package com.hanreader.app.en

import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.reader.RToken
import com.hanreader.app.zh.TokenKind

private val handgun = Regex("""\b(?:pistol|revolver|handgun|gun|holster)\b""", RegexOption.IGNORE_CASE)
private val heating = Regex("""\b(?:gas|electric|water|space|wall|radiator|thermostat|degrees|temperature|cold|chilly|warm\w*|heat|plug\w*|repair\w*|paint|glue|nail|heat gun)\b""", RegexOption.IGNORE_CASE)
private val streetCues = setOf("street", "streets", "avenue", "sidewalk", "downtown", "intersection", "city", "neighborhood")
private val streetAfterComma = Regex("""\b(?:avenue|street|road|boulevard),\s+the\s+$""", RegexOption.IGNORE_CASE)
private val moneyCues = setOf("bank", "cash", "money", "dollars", "bucks", "salary", "rent", "wallet", "pay", "paid",
    "paying", "owe", "owed", "loan", "borrow", "lend", "currency", "ransom", "earned", "spend", "spent", "raise")
private val foodCues = setOf("bake", "baked", "knead", "kneaded", "bread", "flour", "cookie", "pizza", "pastry", "yeast", "oven")
private val numbers = setOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
    "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty",
    "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "hundred")
private val patients = setOf("me", "you", "him", "her", "it", "us", "them")
private val literalTie = Regex("""\b(?:shoelaces?|laces?|shoes?|rope|knots?|bow|necktie|apron|string|ribbon|parcel|package|scarf|cord)\b""", RegexOption.IGNORE_CASE)
private val reaction = Regex("""\b(?:huh|smokes in here)[?!,\s]+$""", RegexOption.IGNORE_CASE)
private val address = Regex("""^[,\s]+pal\b""", RegexOption.IGNORE_CASE)
private val question = Regex("""^,?\s*huh\s*\?\s+tie\s+that\s+for\s+me,?\s+pal\b""", RegexOption.IGNORE_CASE)
private val phoneCue = Regex("""\b(?:one moment|hold on|operator|phone|switchboard|extension|connecting)\b""", RegexOption.IGNORE_CASE)
private val conditional = Regex("""\bif (?:it (?:hadn['’]t been|weren['’]t|wasn['’]t|had not been|were not|was not)|not)\s+$""", RegexOption.IGNORE_CASE)
private val speech = Regex("""[”"]\s*(?:[\p{L}’'-]+\s+){1,4}$""")

internal val passengerNouns = setOf("child", "children", "kid", "kids", "passenger", "passengers", "guests",
    "sister", "brother", "son", "daughter", "parents", "mother", "father", "friend", "friends", "students")
internal val eventNouns = setOf("meeting", "interview", "visit", "trip", "flight", "concert", "game", "match",
    "appointment", "wedding", "picnic", "party", "event", "decision", "discussion", "exam", "test", "vote")
private val languages = setOf("japanese", "english", "russian", "spanish", "chinese", "german", "french",
    "italian", "korean", "portuguese", "arabic", "language", "languages")
private val determiners = setOf("a", "an", "the", "my", "your", "his", "her", "our", "their", "some")
private val pickupPlaces = setOf("airport", "station", "school", "hotel", "terminal", "office", "hospital", "home")
private val phrasalVerbs = setOf("pick up", "put off", "find out", "run out", "call off", "turn down", "take off", "look up")

/** A nearby object licenses a sense, never a new word boundary. Offset 1 is either
 * the particle or the first word of the independently tappable intervening object. */
private fun verbSense(lemma: String, at: (Int) -> String?): String? {
    val adjacent = at(1) == lemma.substringAfter(' ')
    val first = if (adjacent) 2 else 1
    val noun = if (at(first) in determiners && (at(first) != "her" || at(first + 1) in passengerNouns ||
        at(first + 1) in eventNouns || at(first + 1) in setOf("offer", "request", "invitation", "phone")))
        first + 1 else first
    val obj = at(noun)
    val after = if (adjacent) noun + 1 else noun + 2
    return when (lemma) {
        "find out" -> "узнать, выяснить"
        "run out" -> when {
            at(2) == "of" -> null // Exhausted supplies have their own three-word head.
            at(-1) in setOf("milk", "food", "fuel", "paper", "money", "supplies", "water") -> "закончиться"
            at(-1) in setOf("time", "visa", "contract") -> "истечь"
            else -> null
        }
        "pick up" -> when {
            obj in languages && (at(after) == null || at(after) in setOf("at", "in", "from", "by", "while", "during", "on", "and")) ->
                "освоить язык на практике"
            obj in setOf("phone", "receiver") && at(after) != "from" -> "снять трубку"
            obj in setOf("cold", "flu", "virus", "infection") -> "подхватить болезнь"
            obj in passengerNouns || obj in patients && obj != "it" -> when {
                at(after) in setOf("off", "from") && (at(after + 1) in setOf("floor", "ground", "bed") ||
                    at(after + 1) == "the" && at(after + 2) in setOf("floor", "ground", "bed")) -> "поднять"
                at(after) in setOf("at", "from") || at(-1) in setOf("bus", "taxi", "driver", "shuttle") ||
                    at(-2) in setOf("bus", "taxi", "driver", "shuttle") || obj in setOf("passenger", "passengers", "children", "kids") ->
                    "забрать, подвезти"
                else -> null
            }
            at(after) in setOf("at", "from") && (at(after + 1) in pickupPlaces ||
                at(after + 1) == "the" && at(after + 2) in pickupPlaces) -> "забрать"
            else -> null
        }
        "put off" -> when {
            !adjacent && obj in patients && obj != "it" -> "оттолкнуть, отбить желание"
            obj == "it" || obj in eventNouns || adjacent && at(noun + 1) in eventNouns ||
                at(first) in setOf("until", "till") ||
                at(-1) in eventNouns || at(-2) in eventNouns -> "отложить, перенести на более поздний срок"
            else -> null
        }
        "call off" -> if (obj in eventNouns || at(-2) in eventNouns) "отменить" else null
        "turn down" -> when (obj) {
            "volume", "music", "radio" -> "убавить громкость"
            "offer", "invitation", "request" -> "отклонить"
            "job" -> "отказаться от работы"
            else -> null
        }
        "take off" -> if (at(-1) in setOf("plane", "aircraft", "helicopter", "jet", "flight")) "взлететь" else null
        "look up" -> if (obj in setOf("meaning", "definition", "address", "number")) "найти в справочнике" else null
        else -> null
    }
}

/** Local hints for a few narrative frames. Never change the underlying text or the lexical cache. */
internal fun applyEnglishContext(tokens: MutableList<RToken>, text: String) {
    for (i in tokens.indices) {
        val token = tokens[i]
        if (token.kind != TokenKind.HAN || token.pinyin == IN_PHRASE || token.contextMeaning != null) continue
        val word = EnForms.key(token.text)
        fun at(offset: Int): String? {
            val target = i + 2 * offset
            val other = tokens.getOrNull(target) ?: return null
            if (other.kind != TokenKind.HAN && other.kind != TokenKind.OTHER) return null
            for (gap in minOf(i, target) + 1 until maxOf(i, target) step 2) {
                val space = tokens[gap]
                if (space.kind != TokenKind.SPACE || '\n' in space.text || '\r' in space.text) return null
            }
            return EnForms.key(other.text)
        }
        fun before() = text.substring(maxOf(0, token.start - 100), token.start).substringAfterLast('\n').substringAfterLast('\r')
        fun after(end: Int) = text.substring(end, minOf(text.length, end + 50)).substringBefore('\n').substringBefore('\r')
        fun hint(value: String, key: String = token.pinyin) {
            tokens[i] = token.copy(contextMeaning = value, pinyin = key)
        }
        val lemma = token.phraseLemma
        if (lemma != null && lemma in phrasalVerbs) {
            verbSense(lemma, ::at)?.let { hint(it) }
            continue
        }
        // Call only after checking all words and their separators with at().
        fun phrase(length: Int, lemma: String, meaning: String) {
            val span = i until (i + length * 2) step 2
            if (span.any { tokens[it].phraseLemma != null || tokens[it].contextMeaning != null }) return
            for (j in span) tokens[j] = tokens[j].copy(phraseLemma = lemma, defined = true,
                pinyin = if (j == i) lemma else IN_PHRASE, contextMeaning = if (j == i) meaning else null)
        }
        when (word) {
            "have", "has", "had" -> if (token.phraseLemma == null) {
                when {
                    at(1) == "been" -> hint("вспомогательный глагол перфекта")
                    at(1) == "a" && (at(2) == "nap" ||
                        at(2) in setOf("long", "short", "quick", "little", "brief") && at(3) == "nap") ->
                        hint("вздремнуть (have a nap)")
                }
            }
            "put", "puts", "putting" -> if (at(1) in setOf("the", "my", "your", "his", "her") &&
                at(2) == "heater" && at(3) in setOf("up", "away") && at(4) !in setOf("on", "against", "to", "from")) {
                val nearby = before() + " " + after(tokens[i + 6].end)
                if (handgun.containsMatchIn(nearby) && !heating.containsMatchIn(nearby))
                    phrase(4, "put the heater " + at(3), "убрать пистолет")
            }
            "dark" -> if (token.phraseLemma == "dark figure" &&
                (-5..5).none { at(it) in setOf("crime", "statistics", "reported", "unreported", "data") } &&
                ((-4..-1).any { at(it) in setOf("slim", "tall", "saw", "noticed", "watched", "shadowy") } ||
                    at(2) in setOf("behind", "stood", "moved", "stepped", "walked", "appeared", "emerged")))
                hint("тёмный силуэт")
            "for" -> if (conditional.containsMatchIn(before()) && token.phraseLemma == null)
                hint("если бы не…")
            "top" -> if (at(1) == "of" && at(2) in setOf("my", "his", "her", "your", "their", "the") &&
                at(3) == "head" && at(-2) != "off") phrase(4, "top of the head", "макушка")
            "one" -> if (at(1) == "thing" && token.phraseLemma == null)
                phrase(2, "one thing", "одна вещь")
            "go", "went", "going", "gone", "goes" -> if (token.phraseLemma == "go back" &&
                at(2) in setOf("into", "inside", "outside", "upstairs", "downstairs", "home", "across", "through"))
                hint("вернуться")
            "hell" -> if (at(-1) == "the" && at(1) == "out" && at(2) == "of" &&
                at(-2) in setOf("irritated", "irritates", "annoyed", "annoys", "scared", "scares", "frightened", "beat", "surprised"))
                hint("ужасно (усиление)")
            "close", "closed", "closes", "closing" -> if (at(1) == "off" && at(2) != null &&
                token.phraseLemma == null && token.pinyin == "close/verb")
                phrase(2, "close off", "отгородить; перекрыть")
            "give" -> if (at(1) == "you" && at(2) == "the" && at(3) == "desk" &&
                phoneCue.containsMatchIn(before())) phrase(4, "give you the desk", "соединить со стойкой регистрации")

            "smokes" -> if (at(-1) == null && at(1) == "in" && at(2) == "here" &&
                question.containsMatchIn(after(tokens[i + 4].end)) && !before().trimEnd().endsWith(",")) {
                hint("возможно, расистское обозначение чернокожих", "smoke/noun")
            }
            "tie" -> if (at(1) == "that" && at(2) == "for" && at(3) == "me") {
                val prev = before()
                val next = after(tokens[i + 6].end)
                if (reaction.containsMatchIn(prev) && address.containsMatchIn(next) &&
                    !literalTie.containsMatchIn(prev) && !literalTie.containsMatchIn(next))
                    phrase(4, "tie that for me", "ну как тебе такое?")
            }
            "squash", "squashes", "squashed", "squashing" -> {
                val to = if (at(1) in patients) 2 else 1
                if (at(to) == "to" && at(to + 1) == "a" && at(to + 2) == "pulp")
                    phrase(to + 3, "squash to a pulp", "раздавить в лепёшку")
            }
            "chew", "chewed", "chewing" -> if (at(1) in setOf("my", "your", "his", "her", "our", "their") &&
                at(2) == "muscles" && at(3) == "up")
                phrase(4, "chew up", "болезненно стиснуть мышцы")
            "purred" -> if (speech.containsMatchIn(before()) && at(-1) !in setOf("cat", "kitten", "engine"))
                hint(when (at(-1)) {
                    "she", "woman", "girl", "lady" -> "промурлыкала"
                    "he", "man", "boy", "gentleman" -> "промурлыкал"
                    "they", "we" -> "промурлыкали"
                    else -> "сказать мягким голосом"
                }, "purr/verb")
            "city" -> if (token.phraseLemma == "city block") hint("городской квартал")
            "block", "blocks", "blocked", "blocking" -> {
                if (token.phraseLemma != null) continue
                val punch = if (at(1) in setOf("a", "the", "his", "her", "my", "your")) 2 else 1
                if (at(punch) in setOf("punch", "punches", "blow", "blows")) hint("отбить удар", "block/verb")
                else if (word == "blocks" || word == "block" && token.pinyin == "block/noun") {
                    val distance = at(-1) in numbers || at(-1)?.toIntOrNull() != null
                    val street = (-5..5).any { at(it) in streetCues } || streetAfterComma.containsMatchIn(before())
                    if (at(1) != "of" && (street || distance && at(1) in setOf("away", "down", "north", "south", "east", "west") ||
                            at(-1) == "the" && at(-2) in setOf("along", "around", "across", "down", "up", "on")))
                        hint("квартал", "block/noun")
                }
            }
            "dough", "grand" -> {
                if (token.phraseLemma != null) continue
                val nearby = (-7..7).mapNotNull(::at)
                if (nearby.any { it in foodCues }) continue
                val money = nearby.any { it in moneyCues }
                if (word == "dough" && money) hint("деньги (разг.)", "dough/noun")
                if (word == "grand" && (at(-1) in numbers || at(-1)?.toIntOrNull() != null) &&
                    (at(1) == null || at(1) in setOf("in", "for", "on", "to", "and", "each", "a")) &&
                    (money || at(1) == null)) hint(if (at(-1) in setOf("one", "1")) "тысяча (о деньгах)" else "тысяч (о деньгах)", "grand/noun")
            }
        }
    }
}
