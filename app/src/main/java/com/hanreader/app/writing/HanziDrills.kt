package com.hanreader.app.writing

import com.hanreader.app.WordCard

internal enum class HanziDrillType(val title: String, val skill: HanziSkill) {
    Memory("Письмо по памяти", HanziSkill.Memory),
    MissingPart("Восстановление компонента", HanziSkill.Structure),
    Replace("Замена компонента", HanziSkill.Structure),
    Add("Добавление компонента", HanziSkill.Structure),
    Assemble("Письмо по компонентам", HanziSkill.Structure),
    Layout("Расположение компонентов", HanziSkill.Structure),
    Contrast("Похожие знаки", HanziSkill.Memory),
    Copy("Отложенное копирование", HanziSkill.Memory),
    Order("Порядок черт", HanziSkill.Memory),
    WordAudio("Диктант слов", HanziSkill.Dictation),
    ContextAudio("Контекстный диктант", HanziSkill.Dictation),
    SentenceAudio("Диктант предложений", HanziSkill.Dictation),
    WordUse("Иероглиф в слове", HanziSkill.Memory),
    SavedWord("Слово из твоих карточек", HanziSkill.Memory),
}

internal data class HanziDrill(
    val type: HanziDrillType,
    val subject: String,
    val answer: List<String> = listOf(subject),
    val clue: String = "",
    val part: Int? = null,
    val audio: String? = null,
    val contextAudio: String? = null,
    val contrast: HanziContrast? = null,
    val card: WordCard? = null,
    val recheck: Boolean = false,
    /** Positions of [answer] shown as text: the user only needs to recognise these signs (认写分流). */
    val given: Set<Int> = emptySet(),
) {
    val required: List<Int> get() = answer.indices.filterNot { it in given }
    /** The task draws [part] inside the sign, with the other components shown on the pad. */
    val inPlace: Boolean get() = part != null && (type == HanziDrillType.Layout || type == HanziDrillType.MissingPart)
}

internal fun String.studySigns(): List<String> = codePoints().toArray().asSequence()
    .filter { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
    .map { String(Character.toChars(it)) }.toList()

internal fun writingTargets(profiles: Map<String, HanziProfile>, cards: List<WordCard>): Set<String> {
    val active = cards.asSequence().filter { it.writingIntervalDays < 30 }
        .flatMap { it.word.studySigns().asSequence() }.toSet()
    return profiles.filter { (sign, state) ->
        state.goal == HanziGoal.Write || state.goal == null && sign in active && state.skill(HanziSkill.Memory).attempts > 0
    }.keys
}

internal fun savedSignOrder(cards: List<WordCard>, profiles: Map<String, HanziProfile>): List<String> {
    val counts = cards.asSequence().distinctBy(WordCard::word).flatMap { it.word.studySigns().distinct().asSequence() }
        .groupingBy { it }.eachCount()
    return (counts.keys + profiles.keys).sortedWith(
        compareByDescending<String> { profiles[it]?.goal == HanziGoal.Write }
            .thenByDescending { profiles[it]?.correction != null }.thenByDescending { counts[it] ?: 0 }.thenBy { it },
    )
}

internal class HanziDrills(private val data: HanziComponents, private val familiar: Set<String>) {
    /**
     * Due word cards first, with a few sign exercises between them. The exercises are capped so a
     * review of many cards stays a review: at most [MAX_EXTRAS], half as many with a long queue.
     */
    fun writingSession(dueWords: List<WordCard>, profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long): List<HanziDrill> {
        val extras = daily(profiles, cards, now).take(if (dueWords.size >= 20) MAX_EXTRAS / 2 else MAX_EXTRAS).iterator()
        return buildList {
            for ((i, card) in dueWords.withIndex()) {
                val signs = card.word.studySigns()
                val handwriting = signs.isNotEmpty() && signs.joinToString("") == card.word.trim()
                val given = signs.indices.filter { profiles[signs[it]]?.goal == HanziGoal.Recognize }.toSet()
                val drawable = handwriting && given.size < signs.size &&
                    signs.indices.all { it in given || data[signs[it]] != null }
                add(HanziDrill(HanziDrillType.SavedWord, signs.firstOrNull().orEmpty(),
                    answer = if (drawable) signs else emptyList(), card = card, given = if (drawable) given else emptySet()))
                if (i % 2 == 1 && extras.hasNext()) add(extras.next())
            }
            while (extras.hasNext()) add(extras.next())
        }
    }

    fun afterWord(task: HanziDrill, upcoming: List<HanziDrill>, remembered: Boolean, corrections: List<HanziDrill>): List<HanziDrill> {
        if (remembered || task.recheck) return upcoming
        val practice = corrections.distinct().take(2)
        val next = upcoming.filterNot { it in practice }.toMutableList()
        val step = minOf(1, next.size)
        next.addAll(step, practice)
        next.add(minOf(next.size, 3 + practice.size), task.copy(recheck = true))
        return next
    }

    fun components(sign: String): List<HanziDrill> {
        val entry = data[sign] ?: return emptyList()
        val parts = entry.parts.map { it.ids }
        if (parts.size < 2 || entry.parts.any { !it.isKnown }) return emptyList()
        // The missing component is drawn in its place, between the others: nothing to choose from.
        val missing = parts.indices.mapNotNull { i ->
            if (entry.strokesFor(i).isEmpty()) null else HanziDrill(HanziDrillType.MissingPart, sign,
                clue = parts.mapIndexed { pos, value -> if (i == pos) "□" else value }.joinToString(" + "), part = i)
        }
        val replacements = parts.indices.mapNotNull { i ->
            val other = parts.indices.first { it != i }
            val peer = data.graphicFamily(parts[other], familiar).firstOrNull { candidate ->
                candidate.sign != sign && candidate.structure == entry.structure && candidate.parts.size == parts.size &&
                    candidate.parts[i].isKnown && candidate.parts[i].ids != parts[i] &&
                    parts.indices.all { j -> i == j || candidate.parts[j].ids == parts[j] }
            } ?: return@mapNotNull null
            HanziDrill(HanziDrillType.Replace, sign, clue = "${peer.sign}   ${peer.parts[i].ids} → ${parts[i]}", part = i)
        }
        // Adding only makes sense to a sign that exists on its own: 青 + 氵 → 清.
        val base = if (parts.size == 2) parts.indices.filter { data[parts[it]] != null }
            .sortedByDescending { parts[it] in familiar || entry.roles?.phonetic == parts[it] }.firstOrNull() else null
        val add = base?.let { HanziDrill(HanziDrillType.Add, sign, clue = "${parts[it]} + ${parts[1 - it]} → ?") }
        return missing + replacements + listOfNotNull(add)
    }

    /** Writing one component into the rest of the sign; [component] picks it by name if given. */
    fun layout(sign: String, component: String? = null): HanziDrill? {
        val entry = data[sign] ?: return null
        val index = entry.parts.indices.filter { entry.parts[it].isKnown && entry.strokesFor(it).isNotEmpty() }
            .sortedByDescending { entry.parts[it].ids == component }.firstOrNull() ?: return null
        return HanziDrill(HanziDrillType.Layout, sign, clue = "Впиши ${entry.parts[index].ids} на его место", part = index)
    }

    fun assemble(sign: String): HanziDrill? = data[sign]?.takeIf { it.parts.isNotEmpty() && it.parts.all(HanziPart::isKnown) }
        ?.let { HanziDrill(HanziDrillType.Assemble, sign, clue = it.parts.joinToString(" + ") { part -> part.ids } +
            " · " + it.structure?.label.orEmpty()) }

    fun positions(sign: String): List<HanziDrill> {
        val entry = data[sign] ?: return emptyList()
        for ((i, part) in entry.parts.withIndex()) {
            if (!part.isKnown || entry.strokesFor(i).isEmpty()) continue
            val group = positionalForms.entries.firstOrNull { (base, forms) -> part.ids == base || part.ids in forms }
            val forms = if (group == null) listOf(part.ids) else listOf(group.key) + group.value.keys
            val different = forms.flatMap { form ->
                data.graphicFamily(form, familiar).mapNotNull { other ->
                    val index = other.parts.indexOfFirst { it.ids == form }
                    val moves = other.structure != entry.structure || index != i || form != part.ids
                    if (other.sign == sign || !moves || index < 0 || other.strokesFor(index).isEmpty()) null
                    else HanziDrill(HanziDrillType.Layout, other.sign, clue = "Впиши $form на его место", part = index)
                }
            }.distinctBy { it.subject }.firstOrNull()
            if (different != null) return listOf(
                HanziDrill(HanziDrillType.Layout, sign, clue = "Впиши ${part.ids} на его место", part = i), different,
            )
        }
        return emptyList()
    }

    fun contrast(sign: String): List<HanziDrill> = hanziContrasts.firstOrNull { sign in it.signs }?.let { group ->
        (listOf(sign) + group.signs.filter { it != sign }.sortedByDescending { it in familiar }).map {
            HanziDrill(HanziDrillType.Contrast, it, contrast = group)
        }
    }.orEmpty()

    fun wordUse(sign: String, cards: List<WordCard>): List<HanziDrill> = cards.asSequence().filter {
        it.word != sign && sign in it.word && it.translation.isNotBlank()
    }.distinctBy { it.word }.take(8).map {
        HanziDrill(HanziDrillType.WordUse, sign, clue = "${it.word.replaceFirst(sign, "□")} · ${it.translation}")
    }.toList()

    fun dictation(cards: List<WordCard>): List<HanziDrill> = cards.distinctBy { it.word }.flatMap { card ->
        val signs = card.word.studySigns()
        if (signs.size !in 1..8 || signs.any { data[it] == null }) return@flatMap emptyList()
        val sentence = card.example.trim().split(Regex("(?<=[。！？!?])")).firstOrNull { card.word in it }.orEmpty()
        val words = HanziDrill(HanziDrillType.WordAudio, signs.first(), signs, clue = card.translation, audio = card.word,
            contextAudio = sentence.ifBlank { null })
        val context = HanziDrill(HanziDrillType.ContextAudio, signs.first(), signs,
            clue = sentence.replace(card.word, "＿＿"), audio = sentence)
        val full = sentence.studySigns()
        listOf(words) + listOfNotNull(context.takeIf { sentence.isNotBlank() },
            HanziDrill(HanziDrillType.SentenceAudio, signs.first(), full, audio = sentence).takeIf {
                full.size in 3..16 && sentence.none { char -> char in '0'..'9' || char in 'a'..'z' || char in 'A'..'Z' } &&
                    full.all { data[it] != null }
            })
    }

    fun corrections(sign: String, mistake: HanziMistake, cards: List<WordCard>, allowed: Set<String>): List<HanziDrill> {
        if (mistake.skill == HanziSkill.Dictation) return dictation(cards)
            .filter { sign in it.answer && it.answer.all(allowed::contains) }.take(1)
        val parts = if (mistake.issue == HandwritingIssue.Missing) components(sign) else emptyList()
        return when (mistake.issue) {
            HandwritingIssue.Missing -> listOfNotNull(parts.firstOrNull {
                it.type == HanziDrillType.MissingPart && data[sign]?.parts?.getOrNull(it.part ?: -1)?.ids == mistake.component
            } ?: parts.firstOrNull { it.type == HanziDrillType.MissingPart } ?: HanziDrill(HanziDrillType.Copy, sign))
            HandwritingIssue.Layout -> listOfNotNull(positions(sign).firstOrNull() ?: layout(sign, mistake.component) ?: assemble(sign))
            HandwritingIssue.Confusion -> {
                val group = contrast(sign)
                val other = mistake.confusedWith?.takeIf { it in allowed }
                val replacement = mistake.confusedWith?.let { confused -> replacementFrom(confused, sign) }
                (group.ifEmpty { listOf(replacement ?: HanziDrill(HanziDrillType.Contrast, sign)) } +
                    listOfNotNull(other?.let { HanziDrill(HanziDrillType.Contrast, it) }))
                    .filter { it.subject in allowed }.distinctBy { it.subject }
            }
            HandwritingIssue.Order -> listOf(HanziDrill(HanziDrillType.Order, sign))
            else -> listOf(HanziDrill(HanziDrillType.Copy, sign))
        }
    }

    private fun replacementFrom(before: String, after: String): HanziDrill? {
        val source = data[before] ?: return null
        val target = data[after] ?: return null
        if (source.structure != target.structure || source.parts.size != target.parts.size) return null
        if ((source.parts + target.parts).any { !it.isKnown }) return null
        val part = source.parts.indices.singleOrNull { source.parts[it] != target.parts[it] } ?: return null
        return HanziDrill(HanziDrillType.Replace, after, clue = "$before   ${source.parts[part].ids} → ${target.parts[part].ids}", part = part)
    }

    fun daily(profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long): List<HanziDrill> {
        val writing = writingTargets(profiles, cards)
        val targets = profiles.filterKeys { it in writing && data[it] != null }
        val priority = savedSignOrder(cards, profiles).withIndex().associate { it.value to it.index }
        val byDue = targets.entries.sortedWith(compareBy<Map.Entry<String, HanziProfile>> { it.value.skill(HanziSkill.Memory).due }
            .thenBy { priority[it.key] })
        val overdue = byDue.filter { it.value.skill(HanziSkill.Memory).let { p -> p.attempts > 0 && p.due <= now } }
        val fresh = byDue.filter { it.value.skill(HanziSkill.Memory).attempts == 0 }.take(3)
        val result = mutableListOf<HanziDrill>()
        for ((sign, profile) in (overdue.take(10) + fresh)) {
            profile.correction?.takeUnless { it.skill == HanziSkill.Dictation }?.let {
                result += corrections(sign, it, cards, targets.keys)
            }
            val type = if (profile.skill(HanziSkill.Memory).attempts == 0) HanziDrillType.Copy else HanziDrillType.Memory
            result += HanziDrill(type, sign)
        }
        result += targets.entries.filter { it.value.skill(HanziSkill.Structure).due <= now }.take(4)
            .mapNotNull { (sign, _) -> assemble(sign) }
        result += overdue.take(2).flatMap { wordUse(it.key, cards).take(1) }
        val audio = dictation(cards.filter { card -> card.word.studySigns().any { it in targets } })
        result += audio.filter { task ->
            task.answer.all { it in targets } && task.answer.any { targets.getValue(it).skill(HanziSkill.Dictation).due <= now }
        }.sortedByDescending { task -> task.answer.any { targets[it]?.correction?.skill == HanziSkill.Dictation } }
            .groupBy { it.type }.values.flatMap { it.take(2) }.take(5)
        return result.distinct().take(24)
    }

    private companion object { const val MAX_EXTRAS = 12 }
}
