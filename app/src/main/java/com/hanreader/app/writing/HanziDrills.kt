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
    Study("Разбор знака", HanziSkill.Structure),
    PartAlone("Компонент отдельно", HanziSkill.Structure),
    Radical("Ключ по названию", HanziSkill.Structure),
    MeaningPart("Смысловой компонент", HanziSkill.Structure),
    KeyFamily("Знаки с одним ключом", HanziSkill.Memory);

    /** The answer is a component; the result goes to the component, not to a sign. */
    val component: Boolean get() = this == PartAlone || this == Radical || this == MeaningPart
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

/** A component that can be written on its own: one sign with its own stroke data, not a description. */
internal fun HanziComponents.drawable(part: String) = part.codePointCount(0, part.length) == 1 &&
    HanziStructure.forOperator(part[0]) == null && this[part] != null

internal class HanziDrills(
    private val data: HanziComponents,
    private val familiar: Set<String>,
    private val radicals: HanziRadicals = HanziRadicals.EMPTY,
    private val script: WritingScript = WritingScript.CHINESE,
    /** Reading and meaning of a sign for a clue: "hú · озеро". */
    private val gloss: (String) -> String = { "" },
) {
    /**
     * Due word cards first, with a few sign exercises between them. The exercises are capped so a
     * review of many cards stays a review: at most [MAX_EXTRAS], half as many with a long queue.
     */
    fun writingSession(dueWords: List<WordCard>, profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long,
        parts: Map<String, HanziPartProgress> = emptyMap()): List<HanziDrill> {
        val long = dueWords.size >= 20
        val extras = daily(profiles, cards, now, parts, focus = if (long) 1 else 2)
            .take(if (long) MAX_EXTRAS / 2 else MAX_EXTRAS).iterator()
        return buildList {
            for ((i, card) in dueWords.withIndex()) {
                val written = script.wordAnswer(card.word)
                val signs = written?.first ?: card.word.studySigns()
                val handwriting = written != null
                val given = written?.second.orEmpty() + signs.indices.filter { profiles[signs[it]]?.goal == HanziGoal.Recognize }
                val drawable = handwriting && given.size < signs.size &&
                    signs.indices.all { it in given || hasStrokes(signs[it]) }
                add(HanziDrill(HanziDrillType.SavedWord, signs.firstOrNull { it.studySigns().isNotEmpty() } ?: signs.firstOrNull().orEmpty(),
                    answer = if (drawable) signs else emptyList(), card = card, given = if (drawable) given else emptySet()))
                if (i % 2 == 1 && extras.hasNext()) add(extras.next())
            }
            while (extras.hasNext()) add(extras.next())
        }
    }

    /** Kana have no component entry; their strokes are in the same archive. */
    private fun hasStrokes(sign: String) = data[sign] != null || script == WritingScript.JAPANESE && Kana.clue(sign) != null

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
            val group = script.positionalForms.entries.firstOrNull { (base, forms) -> part.ids == base || part.ids in forms }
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

    fun contrast(sign: String): List<HanziDrill> = script.contrasts.firstOrNull { sign in it.signs }?.let { group ->
        (listOf(sign) + group.signs.filter { it != sign }.sortedByDescending { it in familiar }).map {
            HanziDrill(HanziDrillType.Contrast, it, contrast = group)
        }
    }.orEmpty()

    fun wordUse(sign: String, cards: List<WordCard>): List<HanziDrill> = cards.asSequence().filter {
        it.word != sign && sign in it.word && it.translation.isNotBlank()
    }.distinctBy { it.word }.take(8).map {
        HanziDrill(HanziDrillType.WordUse, sign, clue = "${it.word.replaceFirst(sign, "□")} · ${it.translation}")
    }.toList()

    fun dictation(cards: List<WordCard>): List<HanziDrill> = if (script == WritingScript.JAPANESE) japaneseDictation(cards)
    else cards.distinctBy { it.word }.flatMap { card ->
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

    /**
     * Japanese dictation: the kana of a word with kanji are given and only its kanji are written;
     * a word in kana is written in kana. A sentence is short enough when it has 2–12 kanji.
     */
    private fun japaneseDictation(cards: List<WordCard>): List<HanziDrill> = cards.distinctBy { it.word }.flatMap { card ->
        val (signs, given) = script.wordAnswer(card.word) ?: return@flatMap emptyList()
        if (signs.size !in 1..10 || given.size == signs.size || signs.indices.any { it !in given && !hasStrokes(signs[it]) }) {
            return@flatMap emptyList()
        }
        val subject = signs.firstOrNull { it.studySigns().isNotEmpty() } ?: signs.first()
        val sentence = card.example.trim().split(Regex("(?<=[。！？!?])")).firstOrNull { card.word in it }.orEmpty()
        val words = HanziDrill(HanziDrillType.WordAudio, subject, signs, clue = card.translation, audio = card.word,
            contextAudio = sentence.ifBlank { null }, given = given)
        val context = HanziDrill(HanziDrillType.ContextAudio, subject, signs,
            clue = sentence.replace(card.word, "＿＿"), audio = sentence, given = given)
        val full = script.signsOf(sentence)
        val fullGiven = if (full.any { it.studySigns().isNotEmpty() }) full.indices.filter { full[it].studySigns().isEmpty() }.toSet()
            else emptySet()
        listOf(words) + listOfNotNull(context.takeIf { sentence.isNotBlank() },
            HanziDrill(HanziDrillType.SentenceAudio, subject, full, audio = sentence, given = fullGiven).takeIf {
                full.size - fullGiven.size in 2..12 && full.size <= 30 &&
                    sentence.none { char -> char in '0'..'9' || char in 'a'..'z' || char in 'A'..'Z' } &&
                    full.indices.all { i -> i in fullGiven || hasStrokes(full[i]) }
            })
    }

    fun corrections(sign: String, mistake: HanziMistake, cards: List<WordCard>, allowed: Set<String>): List<HanziDrill> {
        if (mistake.skill == HanziSkill.Dictation) return dictation(cards)
            .filter { sign in it.answer && it.required.all { i -> it.answer[i] in allowed } }.take(1)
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

    /** The meaning of a component: the radical name, or the dictionary meaning of a sign used as a part. */
    fun meaning(part: String): String? = radicals[part]?.name ?: gloss(part).ifBlank { null }

    /** The component written alone after a short look at it: for a part that was forgotten. */
    fun partAlone(sign: String, part: Int): HanziDrill? {
        val ids = data[sign]?.parts?.getOrNull(part)?.ids?.takeIf(data::drawable) ?: return null
        return HanziDrill(HanziDrillType.PartAlone, sign, answer = listOf(ids), part = part,
            clue = listOfNotNull("Компонент $ids из $sign", meaning(ids)).joinToString(" · "))
    }

    /** The same component in place inside another familiar sign: the part has to work outside one sign. */
    fun transfer(part: String, except: String): HanziDrill? = data.graphicFamily(part, familiar).asSequence()
        .filter { it.sign != except && it.sign in familiar }
        .flatMap { components(it.sign).asSequence() }
        .firstOrNull { it.type == HanziDrillType.MissingPart && data[it.subject]?.parts?.getOrNull(it.part ?: -1)?.ids == part }

    /** Practice of one component of [sign] after a miss: alone, then in its place. */
    fun partPractice(sign: String, part: Int): List<HanziDrill> = listOfNotNull(partAlone(sign, part),
        components(sign).firstOrNull { it.type == HanziDrillType.MissingPart && it.part == part })

    /**
     * A hard sign step by step: its meaning and parts, the weak component alone, in its place,
     * then the whole sign after a short look; it comes back from memory later in the session.
     */
    fun ladder(sign: String, profile: HanziProfile, parts: Map<String, HanziPartProgress>, now: Long): List<HanziDrill> {
        val entry = data[sign] ?: return listOf(HanziDrill(HanziDrillType.Copy, sign))
        val steps = mutableListOf(HanziDrill(HanziDrillType.Study, sign))
        val weak = profile.weakPart()?.takeIf { part -> entry.parts.any { it.ids == part } }
            ?: entry.parts.firstOrNull { parts[it.ids]?.weak(now) == true }?.ids
        val index = entry.parts.indexOfFirst { it.ids == weak }
        if (weak != null && index >= 0 && entry.strokesFor(index).isNotEmpty()) {
            val known = parts[weak]?.progress?.status(now) == HanziStatus.Confident
            if (!known) partAlone(sign, index)?.let(steps::add)
            components(sign).firstOrNull { it.type == HanziDrillType.MissingPart && it.part == index }?.let(steps::add)
            if (known) transfer(weak, sign)?.let(steps::add)
        } else assemble(sign)?.let(steps::add)
        return steps.take(3) + HanziDrill(HanziDrillType.Copy, sign)
    }

    /** Radicals of the signs, most used first: the radical and the signs with it. */
    fun radicalsOf(signs: Collection<String>): List<Pair<HanziRadical, List<String>>> = signs.asSequence().mapNotNull { sign ->
        data[sign]?.radical?.let(radicals::get)?.takeIf { data.drawable(it.form) }?.let { it to sign }
    }.groupBy({ it.first }, { it.second }).toList()
        .sortedWith(compareByDescending<Pair<HanziRadical, List<String>>> { it.second.size }.thenBy { it.first.number })

    /**
     * Exercises on one radical: its form by name; once it is known, signs with it by their meaning.
     * The meaning component is asked only where the source names it.
     */
    fun radical(radical: HanziRadical, signs: List<String>, progress: HanziPartProgress?): List<HanziDrill> {
        val members = signs.filter { it != radical.form }.sortedByDescending { it in familiar }.distinct()
        val name = HanziDrill(HanziDrillType.Radical, radical.form, clue = "Ключ «${radical.name}»")
        val family = members.take(3).takeIf { it.size >= 2 }?.let { group ->
            HanziDrill(HanziDrillType.KeyFamily, radical.form, answer = group, clue = "Ключ ${radical.form} · ${radical.name}\n" +
                group.mapIndexed { i, sign -> "${i + 1}. ${gloss(sign).ifBlank { "?" }}" }.joinToString("\n"))
        }
        val meaning = members.firstNotNullOfOrNull { sign -> meaningPart(sign)?.takeIf { it.answer.single() == radical.form } }
        val known = progress != null && progress.progress.successes > 0 && family != null
        return if (known) listOfNotNull(family, meaning, name) else listOfNotNull(name, meaning, family)
    }

    /** "Which part of 湖 carries the meaning?", written by hand. Only for roles from the source. */
    fun meaningPart(sign: String): HanziDrill? {
        val semantic = data[sign]?.roles?.semantic?.takeIf(data::drawable) ?: return null
        return HanziDrill(HanziDrillType.MeaningPart, sign, answer = listOf(semantic),
            clue = listOf("$sign · ${gloss(sign)}".trimEnd(' ', '·'), "Напиши компонент, который передаёт смысл").joinToString("\n"))
    }

    private fun radicalPractice(targets: Set<String>, hard: Set<String>, parts: Map<String, HanziPartProgress>, now: Long,
        limit: Int): List<HanziDrill> = radicalsOf(targets)
        .filter { (radical, _) -> parts[radical.form]?.progress?.let { it.due <= now } ?: true }
        .sortedByDescending { (_, signs) -> signs.any(hard::contains) }
        .take(limit).mapNotNull { (radical, signs) -> radical(radical, signs, parts[radical.form]).firstOrNull() }

    fun daily(profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long,
        parts: Map<String, HanziPartProgress> = emptyMap(), focus: Int = 2): List<HanziDrill> {
        val writing = writingTargets(profiles, cards)
        val targets = profiles.filterKeys { it in writing && hasStrokes(it) }
        val priority = savedSignOrder(cards, profiles).withIndex().associate { it.value to it.index }
        val byDue = targets.entries.sortedWith(compareBy<Map.Entry<String, HanziProfile>> { it.value.skill(HanziSkill.Memory).due }
            .thenBy { priority[it.key] })
        val overdue = byDue.filter { it.value.skill(HanziSkill.Memory).let { p -> p.attempts > 0 && p.due <= now } }
        val fresh = byDue.filter { it.value.skill(HanziSkill.Memory).attempts == 0 }.take(3)
        val hard = overdue.filter { it.value.difficult }.take(focus)
        val hardSigns = hard.map { it.key }.toSet()
        val result = hard.flatMap { (sign, profile) -> ladder(sign, profile, parts, now) }.toMutableList()
        for ((sign, profile) in (overdue.filter { it.key !in hardSigns }.take(10) + fresh)) {
            profile.correction?.takeUnless { it.skill == HanziSkill.Dictation }?.let {
                result += corrections(sign, it, cards, targets.keys)
            }
            val type = if (profile.skill(HanziSkill.Memory).attempts == 0) HanziDrillType.Copy else HanziDrillType.Memory
            result += HanziDrill(type, sign)
        }
        result += radicalPractice(targets.keys, hardSigns, parts, now, limit = 2)
        // A component forgotten in several signs, practised in one more: the part, not each sign again.
        parts.entries.filter { (part, progress) -> progress.weak(now) && progress.misses.size >= 2 && progress.progress.due <= now &&
            hardSigns.none { sign -> data[sign]?.parts?.any { it.ids == part } == true }
        }.sortedByDescending { it.value.misses.size }.take(1).forEach { (part, progress) ->
            val sign = progress.misses.first()
            val index = data[sign]?.parts?.indexOfFirst { it.ids == part } ?: -1
            if (index >= 0) result += listOfNotNull(partAlone(sign, index), transfer(part, sign))
        }
        result += targets.entries.filter { it.value.skill(HanziSkill.Structure).due <= now }.take(4)
            .mapNotNull { (sign, _) -> assemble(sign) }
        result += overdue.take(2).flatMap { wordUse(it.key, cards).take(1) }
        val audio = dictation(cards.filter { card -> card.word.studySigns().any { it in targets } })
        result += audio.filter { task ->
            val written = task.required.map { task.answer[it] }
            written.all { it in targets } && written.any { targets.getValue(it).skill(HanziSkill.Dictation).due <= now }
        }.sortedByDescending { task -> task.answer.any { targets[it]?.correction?.skill == HanziSkill.Dictation } }
            .groupBy { it.type }.values.flatMap { it.take(2) }.take(5)
        return result.distinct().take(24)
    }

    private companion object { const val MAX_EXTRAS = 12 }
}
