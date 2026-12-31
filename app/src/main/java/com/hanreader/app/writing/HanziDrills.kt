package com.hanreader.app.writing

import com.hanreader.app.WordCard
import com.hanreader.app.WritingExercise
import kotlin.random.Random

internal enum class WordLevel(val label: String) {
    Sign("1 · Знак в слове"), Reading("2 · Слово с чтением"),
    Context("3 · Слово в предложении"), Meaning("4 · Слово по значению")
}

internal enum class HanziDrillType(val title: String, val skill: HanziSkill) {
    Memory("Письмо по памяти", HanziSkill.Memory),
    MissingPart("Восстановление компонента", HanziSkill.Structure),
    MissingStroke("Восстановление черты", HanziSkill.Structure),
    Replace("Замена компонента", HanziSkill.Structure),
    Add("Добавление компонента", HanziSkill.Structure),
    Assemble("Письмо по компонентам", HanziSkill.Structure),
    Construct("Собери знак", HanziSkill.Structure),
    Layout("Расположение компонентов", HanziSkill.Structure),
    Contrast("Похожие знаки", HanziSkill.Memory),
    Compare("Сравни похожие знаки", HanziSkill.Structure),
    Copy("Отложенное копирование", HanziSkill.Memory),
    Order("Порядок черт", HanziSkill.Memory),
    WordAudio("Диктант слов", HanziSkill.Dictation),
    ContextAudio("Контекстный диктант", HanziSkill.Dictation),
    SentenceAudio("Диктант предложений", HanziSkill.Dictation),
    WordUse("Иероглиф в слове", HanziSkill.Memory),
    SentenceUse("Впиши знак в предложение", HanziSkill.Memory),
    SavedWord("Слово из твоих карточек", HanziSkill.Memory),
    Study("Разбор знака", HanziSkill.Structure),
    PartAlone("Компонент отдельно", HanziSkill.Structure),
    Radical("Словарный ключ", HanziSkill.Structure),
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
    val retry: HanziRetry? = null,
    /** Positions of [answer] shown as text: the user only needs to recognise these signs (认写分流). */
    val given: Set<Int> = emptySet(),
    val construction: HanziConstruction? = null,
    val modelWasShown: Boolean = false,
    val sentence: HanziSentenceExercise? = null,
    val stroke: Int? = null,
    val wordLevel: WordLevel? = null,
    val intensive: Boolean = false,
    val prerequisites: Set<String> = emptySet(),
    val parentSign: String? = null,
    val region: StrokeRegion? = null,
    val vocabulary: WordCard? = null,
    // A repeated word may contain signs that were already correct on the first attempt.
    val recoveryTargets: Set<String> = emptySet(),
    private val transferWindow: Int? = null,
) {
    val recheck: Boolean get() = retry != null
    val transferDay: Int? get() = transferWindow?.takeUnless { recheck || modelWasShown }
    val required: List<Int> get() = answer.indices.filterNot { it in given }
    /** The task draws [part] inside the sign, with the other components shown on the pad. */
    val inPlace: Boolean get() = part != null && (type == HanziDrillType.Layout || type == HanziDrillType.MissingPart)
    val canUseHints: Boolean get() = type in setOf(HanziDrillType.Memory, HanziDrillType.SavedWord,
        HanziDrillType.WordUse, HanziDrillType.SentenceUse, HanziDrillType.Contrast, HanziDrillType.KeyFamily) ||
        type.skill == HanziSkill.Dictation
}

internal fun String.studySigns(): List<String> = codePoints().toArray().asSequence()
    .filter { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }
    .map { String(Character.toChars(it)) }.toList()

internal fun writingTargets(profiles: Map<String, HanziProfile>, cards: List<WordCard>): Set<String> {
    val active = cards.asSequence().filter { it.writingIntervalDays < 30 }
        .flatMap { it.word.studySigns().asSequence() }.toSet()
    return profiles.filter { (sign, state) ->
        state.goal == HanziGoal.Write || state.goal == null && sign in active &&
            (state.skill(HanziSkill.Memory).attempts > 0 || state.practice.recallBeforeModel)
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
    /** A kanji the reader already writes in Chinese: it is checked at once, without the lesson. */
    private val transfers: (String) -> Boolean = { false },
    /** Reading and meaning of a sign for a clue: "hú · озеро". */
    private val gloss: (String) -> String = { "" },
) {
    /**
     * Due word cards first, with a few sign exercises between them. The exercises are capped so a
     * review of many cards stays a review: at most [MAX_EXTRAS], half as many with a long queue.
     */
    fun writingSession(dueWords: List<WordCard>, profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long,
        parts: Map<String, HanziPartProgress> = emptyMap(), sentences: HanziSentenceExamples = HanziSentenceExamples(),
        mode: HanziPracticeMode = HanziPracticeMode.Adaptive): List<HanziDrill> {
        val adaptive = mode == HanziPracticeMode.Adaptive
        val long = dueWords.size >= 20
        val focus = if (long) 1 else 2
        val delayed = writingTargets(profiles, cards).count { sign ->
            hasStrokes(sign) &&
                profiles[sign]?.let { it.difficult && it.skill(HanziSkill.Memory).let { p -> p.attempts > 0 && p.due <= now } } == true
        }
        val selected = dueWords.filterNot {
            it.recognitionOnly(script, profiles) || adaptive && delayed >= focus && it.introducedAt == 0L
        }
        val planned = if (adaptive) daily(profiles, cards, now, parts, focus, sentences)
            else plainDaily(profiles, cards, now, sentences, focus)
        // A card, analysis or audio prompt can show the very sign we wanted to check later.
        val transfers = planned.filter { it.transferDay != null }
        val checked = transfers.map { it.subject }.toSet()
        val contextual = selected.asSequence().filter { adaptive && it.introducedAt != 0L }.mapNotNull { card ->
            card.word.studySigns().firstNotNullOfOrNull { sign ->
                if (sign in checked || profiles[sign]?.goal == HanziGoal.Recognize ||
                    profiles[sign]?.stage !in setOf(LearningStage.Consolidating, LearningStage.Mastered)) null
                else sentenceUse(sign, card, sentences, profiles[sign])
            }
        }.distinctBy { it.subject }.take(if (long) 1 else 2).toList()
        val covered = contextual.map { it.subject }.toSet()
        val wordSigns = selected.flatMap { it.word.studySigns() }.toSet()
        val extras = (contextual + planned.filterNot {
            it.transferDay != null || it.type == HanziDrillType.SentenceUse && it.subject in covered ||
                adaptive && it.subject in wordSigns && it.type in setOf(HanziDrillType.Study, HanziDrillType.Copy,
                    HanziDrillType.Memory, HanziDrillType.Construct)
        })
            .take((if (long) MAX_EXTRAS / 2 else MAX_EXTRAS) - transfers.size).iterator()
        val introduced = mutableSetOf<String>()
        val totals = if (adaptive) profiles.values.methodTotals() else emptyMap()
        return buildList {
            addAll(transfers)
            for ((i, card) in selected.withIndex()) {
                val written = script.wordAnswer(card.word)
                val signs = written?.first ?: card.word.studySigns()
                val handwriting = written != null
                val given = written?.second.orEmpty() + signs.indices.filter { profiles[signs[it]]?.goal == HanziGoal.Recognize }
                val drawable = handwriting && given.size < signs.size &&
                    signs.indices.all { it in given || hasStrokes(signs[it]) }
                val subject = signs.indices.firstOrNull { it !in given }?.let { signs[it] }.orEmpty()
                val task = HanziDrill(HanziDrillType.SavedWord, subject,
                    answer = if (drawable) signs else emptyList(), card = card, given = if (drawable) given else emptySet())
                if (adaptive && drawable && task.required.any { signs[it].studySigns().isNotEmpty() }) {
                    addAll(wordSteps(task, profiles, introduced, parts, totals))
                } else add(task)
                if (i % 2 == 1 && extras.hasNext()) add(extras.next())
            }
            while (extras.hasNext()) add(extras.next())
        }
    }

    private fun wordSteps(task: HanziDrill, profiles: Map<String, HanziProfile>,
        introduced: MutableSet<String>, parts: Map<String, HanziPartProgress>,
        totals: Map<HanziDrillType, RecallCount>): List<HanziDrill> = buildList {
        val card = requireNotNull(task.card)
        val required = task.required.map { task.answer[it] }.distinct()
        val prerequisites = mutableSetOf<String>()
        for (sign in required) {
            val profile = profiles[sign] ?: HanziProfile()
            if (profile.practice.recallBeforeModel) continue
            // Older versions could advance a whole word before sign history was available.
            if (profile.stage == LearningStage.New && card.writingSuccessfulReviews > 0) continue
            if (profile.stage > LearningStage.Learning) continue
            if (profile.stage == LearningStage.New && transfers(sign)) continue
            if (required.size > 1) prerequisites += sign
            if (!introduced.add(sign)) continue
            if (profile.skill(HanziSkill.Memory).attempts == 0 || profile.correction?.issue == HandwritingIssue.Recall || profile.difficult) {
                add(HanziDrill(HanziDrillType.Study, sign))
            }
            val weak = profile.weakPart() ?: data[sign]?.reliableComponents()
                ?.filter { parts[it]?.misses?.isNotEmpty() == true }
                ?.maxByOrNull { parts[it]?.misses?.size ?: 0 }
            val target = targetedPart(sign, weak, profile.correction?.stroke)
            val construction = if (profile.difficult || (data[sign]?.strokeComponents?.size ?: 0) >= 10 &&
                profile.stage == LearningStage.New) construct(sign, weak, profile.correction?.stroke)
                ?.copy(intensive = profile.difficult || weak != null) else null
            val options = listOfNotNull(construction, target)
            val preferred = if (target?.region != null) target else profile.preferred(options, totals)
            (preferred ?: options.firstOrNull())?.let(::add)
            if (required.size > 1) {
                val gap = HanziDrill(HanziDrillType.WordUse, sign, audio = card.word, wordLevel = WordLevel.Sign, vocabulary = card)
                add(gap.copy(clue = gap.maskedWordClue(card, includeReading = true)))
            }
        }
        val fragile = required.any { profiles[it]?.stage in setOf(LearningStage.New, LearningStage.Learning) ||
            profiles[it]?.correction != null }
        val context = card.example.takeIf { it.length <= HanziSentenceExamples.SHORT_LIMIT && !fragile }
            ?.let { WritingExercise.cloze(it, card.word, card.language) }
            ?.takeIf { task.hideAnswers(it) == it }
            ?.takeIf { script.signsOf(it).isNotEmpty() }
        val level = when {
            card.writingSuccessfulReviews == 0 && required.size == 1 -> WordLevel.Sign
            fragile || card.writingSuccessfulReviews == 0 -> WordLevel.Reading
            card.writingSuccessfulReviews == 1 && card.example.length > HanziSentenceExamples.SHORT_LIMIT -> WordLevel.Reading
            card.writingSuccessfulReviews == 1 && context != null -> WordLevel.Context
            else -> WordLevel.Meaning
        }
        add(task.copy(wordLevel = level, clue = if (level == WordLevel.Context) context.orEmpty() else "",
            prerequisites = prerequisites))
    }

    private fun plainDaily(profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long,
        sentences: HanziSentenceExamples, focus: Int): List<HanziDrill> {
        val targets = writingTargets(profiles, cards).filter { hasStrokes(it) }.associateWith { profiles.getValue(it) }
        val transfers = transferChecks(targets, cards, now, sentences, focus)
        return transfers + targets.keys.asSequence().filter { sign -> transfers.none { it.subject == sign } }
            .filter { profiles.getValue(it).skill(HanziSkill.Memory).due <= now }
            .sortedBy { profiles.getValue(it).skill(HanziSkill.Memory).due }.take(12 - transfers.size)
            .map { HanziDrill(HanziDrillType.Memory, it) }.toList()
    }

    /** Kana have no component entry; their strokes are in the same archive. */
    private fun hasStrokes(sign: String) = data[sign] != null || script == WritingScript.JAPANESE && Kana.clue(sign) != null

    fun components(sign: String): List<HanziDrill> {
        val entry = data[sign] ?: return emptyList()
        val parts = entry.parts.map { it.ids }
        if (parts.size < 2 || entry.parts.any { !it.isKnown }) return emptyList()
        // The missing component is drawn in its place, between the others: nothing to choose from.
        val missing = parts.indices.mapNotNull { missingPart(sign, it) }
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

    fun targetedPart(sign: String, component: String?, stroke: Int? = null): HanziDrill? {
        val entry = data[sign] ?: return null
        val region = entry.regions.singleOrNull { it.ids == component && (stroke == null || stroke in it.strokes) }
        if (region != null) return HanziDrill(HanziDrillType.MissingPart, sign, part = region.parent, region = region)
        val index = entry.parts.indices.singleOrNull { entry.parts[it].ids == component &&
            (stroke == null || stroke in entry.strokesFor(it)) } ?: return null
        return missingPart(sign, index)
    }

    fun missingPart(sign: String, index: Int): HanziDrill? {
        val entry = data[sign] ?: return null
        if (entry.parts.size < 2 || entry.parts.getOrNull(index)?.isKnown != true || entry.strokesFor(index).isEmpty()) return null
        val clue = entry.parts.mapIndexed { i, part -> if (i == index || !part.isKnown) "□" else part.ids }.joinToString(" + ")
        return HanziDrill(HanziDrillType.MissingPart, sign, clue = clue, part = index)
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

    fun construct(sign: String, forgottenPart: String? = null, stroke: Int? = null): HanziDrill? {
        val entry = data[sign] ?: return null
        val structure = entry.structure ?: return null
        val parts = entry.parts.map { it.ids }
        if (parts.size != structure.arity || entry.parts.any { !it.isKnown } ||
            parts.indices.any { entry.strokesFor(it).isEmpty() }) return null
        val focus = parts.indices.singleOrNull { parts[it] == forgottenPart &&
            (stroke == null || stroke in entry.strokesFor(it)) }
        val given = parts.indices.firstOrNull { it != focus && parts[it] == entry.roles?.semantic }
            ?: parts.indices.first { it != focus }
        val answers = if (focus != null) listOf(parts[focus]) else parts.filterIndexed { index, _ -> index != given }.distinct()
        val nearby = data.graphicFamily(parts[given], familiar).asSequence()
            .filter { it.sign != sign && it.structure == structure && it.parts.getOrNull(given)?.ids == parts[given] }
            .flatMap { it.parts.asSequence().filter(HanziPart::isKnown).map(HanziPart::ids) }
        val equivalent = script.positionalForms.asSequence().map { (base, forms) -> forms.keys + base }
            .filter { group -> group.any { it in parts } }.flatten().toSet()
        val similar = answers.asSequence().flatMap { part ->
            val curated = script.contrasts.asSequence().filter { part in it.signs }.flatMap { it.signs.asSequence() }
            curated + data.similarCandidates(part, familiar).asSequence()
        }
        val distractors = (similar + nearby + sequenceOf("木", "口", "日", "心", "白", "子", "土", "青"))
            .filter { it !in parts && it !in equivalent }.distinct().take(6 - answers.size).toList()
        return HanziDrill(HanziDrillType.Construct, sign, construction =
            HanziConstruction(structure, parts, given, (answers + distractors).shuffled(Random(sign.hashCode())), focus))
    }

    /** Follow a difficult part down to a writable child, then return to its place in the parent.
     * Incomplete decompositions (黑) can still have a reliably mapped child (灬). */
    fun nestedStudy(sign: String, component: String, progress: Map<String, HanziPartProgress> = emptyMap(),
        known: (String) -> Boolean): List<HanziDrill> {
        val seen = mutableSetOf(sign)
        fun descend(part: String, depth: Int): List<HanziDrill> {
            if (depth > 6 || !seen.add(part) || known(part)) return emptyList()
            val entry = data[part] ?: return emptyList()
            if (entry.chiseFallback || entry.strokeComponents.size < 3) return emptyList()
            val target = entry.reliableComponents().filter { id ->
                id !in seen && data.drawable(id) && !known(id)
            }.mapNotNull { id -> targetedPart(part, id)?.let { id to it } }
                .maxWithOrNull(compareBy<Pair<String, HanziDrill>> { progress[it.first]?.misses?.size ?: 0 }
                    .thenBy { data[it.first]?.strokeComponents?.size ?: 0 }) ?: return emptyList()
            val (child, practice) = target
            return listOf(HanziDrill(HanziDrillType.Study, part, clue = "Компонент знака $sign", parentSign = sign)) +
                descend(child, depth + 1) + practice.copy(parentSign = sign)
        }
        return descend(component, 1)
    }

    fun recommend(sign: String, profile: HanziProfile, parts: Map<String, HanziPartProgress>,
        totals: Map<HanziDrillType, RecallCount>): List<HanziDrill> {
        val error = profile.correction
        val memory = HanziDrill(HanziDrillType.Memory, sign)
        if (profile.stage == LearningStage.New || error?.issue == HandwritingIssue.Recall)
            return listOf(HanziDrill(HanziDrillType.Study, sign), memory)
        if (error?.issue == HandwritingIssue.Confusion) compare(sign, error.confusedWith)?.let { return listOf(it) }
        if (error?.issue == HandwritingIssue.Order || profile.technique.let { it.checks >= 3 && it.correct * 2 < it.checks })
            return listOf(HanziDrill(HanziDrillType.Order, sign), memory)
        if (profile.stage == LearningStage.Mastered && error == null && !profile.hard) return listOf(memory)
        val weak = error?.component ?: data[sign]?.reliableComponents()?.filter { parts[it]?.misses?.isNotEmpty() == true }
            ?.maxByOrNull { parts[it]?.misses?.size ?: 0 }
        val target = targetedPart(sign, weak, error?.stroke)
        val construct = construct(sign, weak, error?.stroke)?.copy(intensive = true)
        if (error?.issue == HandwritingIssue.Layout && construct != null) return listOf(construct)
        if (target != null) {
            val preferred = profile.preferred(listOfNotNull(target, construct), totals)
            return listOf(if (target.region == null) preferred ?: target else target)
        }
        if (profile.difficult) return intensiveSteps(sign, profile)
        return listOf(memory)
    }

    fun intensiveSteps(sign: String, profile: HanziProfile): List<HanziDrill> {
        val study = HanziDrill(HanziDrillType.Study, sign)
        val nested = targetedPart(sign, profile.weakPart(), profile.correction?.stroke)?.takeIf { it.region != null }
        val construction = (nested ?: construct(sign, profile.weakPart(), profile.correction?.stroke))?.copy(intensive = true)
        return listOf(study, construction ?: HanziDrill(HanziDrillType.Memory, sign, intensive = true))
    }

    fun afterConstruction(task: HanziDrill): HanziDrill {
        val index = task.construction?.toFill?.firstOrNull()
        if (task.intensive && index != null) missingPart(task.subject, index)?.let { return it.copy(intensive = true) }
        return HanziDrill(HanziDrillType.Memory, task.subject)
    }

    fun mnemonic(sign: String): String? {
        val entry = data[sign] ?: return null
        return when (sign) {
            "暴" -> if (script == WritingScript.CHINESE) "Сверху 日, в центре 共, снизу пять черт, похожих на брызги воды." else null
            "墨" -> if (script == WritingScript.CHINESE) "Сверху 黑 с четырьмя точками 灬, под ним земля 土." else null
            "通" -> if (script == WritingScript.CHINESE) "Сначала 甬, затем 辶 огибает его слева и снизу." else null
            "杖" -> "Деревянная трость. Слева дерево 木, справа 丈."
            "眼" -> "Глаз 目 слева, справа 艮."
            "拆" -> "Рука 扌 разбирает предмет. Справа 斥 — как 斤 с точкой."
            "声" -> if (script == WritingScript.CHINESE) "Вверху 士, внизу открытая рамка с короткой вертикалью." else null
            else -> {
                val structure = entry.structure ?: return null
                if (entry.chiseFallback || entry.parts.size != structure.arity ||
                    entry.parts.any { !it.isKnown || !data.drawable(it.ids) } ||
                    entry.parts.indices.any { entry.strokesFor(it).isEmpty() }) return null
                entry.parts.mapIndexed { index, part ->
                    val label = structure.slotLabels()[index]
                    val meaning = meaning(part.ids)?.substringBefore('·')?.substringBefore(',')?.trim()
                        ?.takeIf { it.isNotEmpty() && it.length <= 24 }
                    listOfNotNull(label, part.ids, meaning).joinToString(" ")
                }.joinToString(", ")
            }
        }
    }

    private fun HanziProfile?.needsConstructor(): Boolean = this != null && goal != HanziGoal.Recognize && difficult &&
        (skill(HanziSkill.Memory).successes < 2 || recent.lastOrNull() == false)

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

    fun compare(sign: String, mistaken: String?): HanziDrill? {
        if (mistaken == null || mistaken == sign || !hasStrokes(sign) || !hasStrokes(mistaken)) return null
        val pair = listOf(sign, mistaken)
        val curated = script.contrasts.firstOrNull { it.signs.size == 2 && it.signs.containsAll(pair) }
        val target = data[sign]
        val other = data[mistaken]
        val part = if (target != null && other != null && target.structure == other.structure &&
            target.parts.size == other.parts.size && (target.parts + other.parts).all(HanziPart::isKnown)
        ) target.parts.indices.singleOrNull { target.parts[it].ids != other.parts[it].ids }
            ?.takeIf { target.strokesFor(it).isNotEmpty() && other.strokesFor(it).isNotEmpty() } else null
        val contrast = when {
            pair.all { it in setOf("辩", "辨", "瓣") } -> {
                val centers = mapOf("辩" to "讠 · речь, спорить", "辨" to "две черты · различать", "瓣" to "瓜 · лепесток")
                HanziContrast(pair, "Сравни середину. " + pair.joinToString(". ") { "$it — ${centers[it]}" },
                    pair.associateWith { data[it]?.strokesFor(1).orEmpty().toSet() })
            }
            script == WritingScript.CHINESE && pair.all { it in setOf("天", "夫", "夭") } -> {
                val difference = when {
                    "夭" !in pair -> "У 夫 откидная выступает над верхней горизонталью. У 天 она начинается под ней."
                    "天" !in pair -> "У 夭 сверху откидная. У 夫 откидная пересекает обе горизонтали."
                    else -> "У 天 сверху горизонталь, у 夭 откидная."
                }
                HanziContrast(pair, difference, pair.associateWith {
                    if ("夫" in pair && it != "夭") setOf(0, 2) else setOf(0)
                })
            }
            pair.containsAll(listOf("拆", "折")) -> HanziContrast(
                pair, "Справа у 拆 есть точка в 斥. У 折 справа 斤 без точки.",
                mapOf("拆" to setOf(7), "折" to (3..6).toSet()),
            )
            pair.containsAll(listOf("未", "末")) -> HanziContrast(
                pair, "У 未 длиннее нижняя горизонталь, у 末 — верхняя.", pair.associateWith { setOf(0, 1) },
            )
            curated?.difference != null -> curated.copy(signs = pair)
            part != null -> {
                val original = checkNotNull(target)
                val similar = checkNotNull(other)
                HanziContrast(pair, "Сравни ${original.parts[part].ids} в $sign и ${similar.parts[part].ids} в $mistaken.",
                    mapOf(sign to original.strokesFor(part).toSet(), mistaken to similar.strokesFor(part).toSet()))
            }
            else -> curated?.copy(signs = pair) ?: HanziContrast(pair)
        }
        return HanziDrill(HanziDrillType.Compare, sign, part = part, contrast = contrast)
    }

    fun afterComparison(task: HanziDrill): HanziDrill {
        val inPlace = task.part?.let { missingPart(task.subject, it) }
        return inPlace ?: HanziDrill(HanziDrillType.Memory, task.subject, modelWasShown = true)
    }

    fun wordUse(sign: String, cards: List<WordCard>): List<HanziDrill> = cards.asSequence().filter {
        sign.isNotBlank() && it.word != sign && sign in it.word && it.translation.isNotBlank()
    }.distinctBy { it.word }.take(8).map { card ->
        val gap = HanziDrill(HanziDrillType.WordUse, sign, vocabulary = card)
        gap.copy(clue = gap.maskedWordClue(card, includeReading = false))
    }.toList()

    private fun shortOnly(profile: HanziProfile?): Boolean = profile != null &&
        (profile.skill(HanziSkill.Memory).successes < 2 || profile.correction != null || profile.difficult)

    fun sentenceUse(sign: String, card: WordCard, examples: HanziSentenceExamples,
        profile: HanziProfile? = null): HanziDrill? {
        if (profile?.goal == HanziGoal.Recognize || !hasStrokes(sign) || WritingScript.forLanguage(card.language) != script) return null
        return examples.exercise(sign, card, shortOnly(profile))?.let {
            HanziDrill(HanziDrillType.SentenceUse, sign, sentence = it, vocabulary = card)
        }
    }

    private fun contexts(sign: String, cards: List<WordCard>, examples: HanziSentenceExamples,
        profile: HanziProfile?): Sequence<HanziDrill> {
        if (script != WritingScript.CHINESE || !hasStrokes(sign) || profile?.goal == HanziGoal.Recognize) return emptySequence()
        return cards.asSequence().filter { sign in it.word && WritingScript.forLanguage(it.language) == script }
            .flatMap { card -> examples.candidates(sign, card, shortOnly(profile)).asSequence().map { example ->
                HanziDrill(HanziDrillType.SentenceUse, sign, sentence = example, vocabulary = card)
            } }
    }

    /** The sound is the whole phrase. One gap, one handwritten character, no visible candidates. */
    fun meaningDictation(sign: String, cards: List<WordCard>, examples: HanziSentenceExamples,
        profile: HanziProfile? = null): List<HanziDrill> {
        if (script != WritingScript.CHINESE || !hasStrokes(sign) || profile?.goal == HanziGoal.Recognize) return emptyList()
        val prompts = contexts(sign, cards, examples, profile).ifEmpty {
            defaultMeaningExercises(sign).asSequence().map { HanziDrill(HanziDrillType.SentenceUse, sign, sentence = it) }
        }
        return prompts.distinctBy { it.sentence!!.sentence.writingContextId() }.take(8)
            .sortedBy { it.sentence!!.sentence.writingContextId() in profile?.practice?.recentContexts.orEmpty() }
            .take(5).map { it.asMeaningDictation() }.toList()
    }

    private fun HanziDrill.asMeaningDictation(): HanziDrill {
        val exercise = requireNotNull(sentence)
        return copy(type = HanziDrillType.ContextAudio, audio = exercise.sentence, clue = exercise.masked)
    }

    /** A profile alone would give away every answer. Mix its phrases with homophones. */
    fun contrastDictation(sign: String, cards: List<WordCard>, examples: HanziSentenceExamples,
        profiles: Map<String, HanziProfile>): List<HanziDrill> {
        val base = meaningDictation(sign, cards, examples, profiles[sign])
        if (base.isEmpty()) return base
        val others = meaningContrasts.firstOrNull { sign in it }?.studySigns().orEmpty().filter { it != sign }
        return (base.take(3) + others.flatMap { other ->
            meaningDictation(other, cards, examples, profiles[other]).take(2)
        }).distinctBy { it.sentence!!.sentence.writingContextId() }.shuffled()
    }

    /** Vary the starting card, prefer fresh prompts and use each sentence once. Index only the
     * examples of this card: a book lesson cannot pull in a similarly named word from elsewhere. */
    fun meaningRound(cards: List<WordCard>, examples: HanziSentenceExamples, profiles: Map<String, HanziProfile>,
        fromBook: Boolean, random: Random = Random.Default): List<HanziDrill> {
        if (script != WritingScript.CHINESE) return emptyList()
        val selected = mutableListOf<HanziDrill>()
        val spare = mutableListOf<HanziDrill>()
        val used = mutableSetOf<String>()
        val tested = mutableSetOf<String>()
        val offset = if (cards.isEmpty()) 0 else random.nextInt(cards.size)
        for (index in cards.indices) {
            val card = cards[(index + offset) % cards.size]
            if (!examples.hasText(card)) continue
            for (sign in card.word.studySigns().distinct().shuffled(random)) {
                val profile = profiles[sign]
                val prompts = contexts(sign, listOf(card), examples, profile).take(10).toList()
                for (task in prompts.shuffled(random)) {
                    val id = task.sentence!!.sentence.writingContextId()
                    if (id in used) continue
                    if (sign in tested || id in profile?.practice?.recentContexts.orEmpty()) {
                        if (spare.size < 40) spare.add(task)
                        continue
                    }
                    used.add(id)
                    tested.add(sign)
                    selected.add(task.asMeaningDictation())
                    if (selected.size == 10) return selected
                }
            }
        }
        for (task in spare.sortedBy { it.subject in tested }) {
            if (used.add(task.sentence!!.sentence.writingContextId())) selected.add(task.asMeaningDictation())
            if (selected.size == 10) return selected
        }
        if (!fromBook) for (sign in listOf("晴", "情", "请", "清", "睛", "猜", "在", "再", "带", "戴")) {
            if (sign in tested || profiles[sign]?.goal == HanziGoal.Recognize || !hasStrokes(sign)) continue
            val prompt = defaultMeaningExercises(sign).shuffled(random).firstOrNull { used.add(it.sentence.writingContextId()) }
                ?: continue
            selected.add(HanziDrill(HanziDrillType.SentenceUse, sign, sentence = prompt).asMeaningDictation())
            if (selected.size == 10) break
        }
        return selected
    }

    /** Reserve the first independent attempt in the existing retention windows. Never call a
     * repeated sentence a transfer check or bring the ordinary interval forward. */
    private fun transferChecks(targets: Map<String, HanziProfile>, cards: List<WordCard>, now: Long,
        examples: HanziSentenceExamples, limit: Int): List<HanziDrill> {
        if (script != WritingScript.CHINESE || cards.isEmpty() || limit <= 0) return emptyList()
        val eligible = targets.filterValues { state ->
            state.practice.independent && !state.practice.recallBeforeModel && state.skill(HanziSkill.Memory).due <= now &&
                state.stage >= LearningStage.Consolidating && writingCheckpoint(state.practice.lastExposure, now) in setOf(1, 7)
        }
        if (eligible.isEmpty()) return emptyList()
        val bySign = mutableMapOf<String, MutableList<WordCard>>()
        for (card in cards) for (sign in card.word.studySigns().distinct()) {
            if (sign in eligible) bySign.getOrPut(sign) { mutableListOf() }.add(card)
        }
        val previouslyShown = mutableSetOf<String>()
        return buildList {
            for ((sign, state) in eligible.entries.sortedBy { it.value.practice.lastExposure }) {
                if (sign in previouslyShown) continue
                val day = writingCheckpoint(state.practice.lastExposure, now)
                val next = contexts(sign, bySign[sign].orEmpty(), examples, state).firstOrNull {
                    it.sentence!!.sentence.writingContextId() !in state.practice.recentContexts
                } ?: continue
                add(next.copy(transferWindow = day))
                // Do not expose the next answer in a preceding prompt or its feedback.
                val sentence = requireNotNull(next.sentence)
                previouslyShown += (sentence.sentence + sentence.meaning + sentence.bookTitle.orEmpty()).studySigns()
                if (size >= limit) break
            }
        }
    }

    fun dictation(cards: List<WordCard>, profiles: Map<String, HanziProfile> = emptyMap()): List<HanziDrill> {
        val tasks = if (script == WritingScript.JAPANESE) japaneseDictation(cards) else chineseDictation(cards)
        return tasks.mapNotNull { task ->
            val given = task.given + task.answer.indices.filter { profiles[task.answer[it]]?.goal == HanziGoal.Recognize }
            val first = task.answer.indices.firstOrNull { it !in given } ?: return@mapNotNull null
            val adjusted = task.copy(subject = task.answer[first], given = given)
            adjusted.copy(clue = adjusted.hideAnswers(task.clue))
        }
    }

    private fun chineseDictation(cards: List<WordCard>): List<HanziDrill> = cards.distinctBy { it.word }.flatMap { card ->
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

    fun corrections(sign: String, mistake: HanziMistake, cards: List<WordCard>, allowed: Set<String>,
        profile: HanziProfile? = null, totals: Map<HanziDrillType, RecallCount> = emptyMap()): List<HanziDrill> {
        if (mistake.skill == HanziSkill.Dictation && mistake.issue in setOf(HandwritingIssue.Shape, HandwritingIssue.Extra)) return dictation(cards)
            .filter { sign in it.answer && it.required.all { i -> it.answer[i] in allowed } }.take(1)
        return when (mistake.issue) {
            HandwritingIssue.Missing -> {
                val repeated = mistake.component != null && profile?.mistakes?.asSequence()
                    ?.filter { !it.soft && it.skill == mistake.skill }?.take(5)
                    ?.count { it.issue == mistake.issue && it.component == mistake.component }?.let { it >= 2 } == true
                val construction = if (repeated && profile.needsConstructor()) construct(sign, mistake.component, mistake.stroke) else null
                val inPlace = targetedPart(sign, mistake.component, mistake.stroke)
                val candidates = listOfNotNull(inPlace, mistake.component?.let { construct(sign, it, mistake.stroke) }?.copy(intensive = true))
                val preferred = if (inPlace?.region == null) profile?.preferred(candidates, totals) else inPlace
                val oneStroke = mistake.stroke?.let { HanziDrill(HanziDrillType.MissingStroke, sign,
                    clue = "Допиши пропущенную черту", stroke = it) }
                listOf(preferred ?: construction?.copy(intensive = true) ?: inPlace ?: oneStroke ?: HanziDrill(HanziDrillType.Copy, sign))
            }
            HandwritingIssue.Layout -> listOfNotNull(layout(sign, mistake.component) ?: positions(sign).firstOrNull() ?: assemble(sign))
            HandwritingIssue.Confusion -> {
                if (sign !in allowed) return emptyList()
                val actual = compare(sign, mistake.confusedWith)
                if (actual != null) listOf(actual)
                else listOf(HanziDrill(HanziDrillType.Memory, sign))
            }
            HandwritingIssue.Order -> listOf(HanziDrill(HanziDrillType.Order, sign))
            HandwritingIssue.Recall -> if (data[sign] != null) listOfNotNull(HanziDrill(HanziDrillType.Study, sign),
                if (profile.needsConstructor()) construct(sign, profile?.weakPart())?.copy(intensive = true) else null)
                else listOf(HanziDrill(HanziDrillType.Copy, sign))
            HandwritingIssue.Shape, HandwritingIssue.Extra -> {
                listOfNotNull(targetedPart(sign, mistake.component, mistake.stroke))
            }
        }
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

    /** Revisit both error sites and then one other already studied sign. */
    fun transferCycle(part: String, progress: HanziPartProgress, profiles: Map<String, HanziProfile>): List<HanziDrill> {
        val missed = progress.misses.filter { it in familiar && profiles[it]?.goal != HanziGoal.Recognize }
            .mapNotNull { targetedPart(it, part) }.take(2)
        if (missed.size < 2) return emptyList()
        val first = missed.first()
        val alone = first.part?.takeIf { first.region == null }?.let { partAlone(first.subject, it) }
        val extra = data.graphicFamily(part, familiar).asSequence().filter { entry ->
            entry.sign in familiar && entry.sign !in progress.misses && profiles[entry.sign]?.let {
                it.goal != HanziGoal.Recognize && it.skill(HanziSkill.Memory).successes > 0
            } == true
        }.firstNotNullOfOrNull { targetedPart(it.sign, part) }
        return listOfNotNull(alone) + missed + listOfNotNull(extra)
    }

    fun spaceTransfer(queue: List<HanziDrill>, cycle: List<HanziDrill>): List<HanziDrill> {
        if (cycle.isEmpty()) return queue
        val result = queue.filterNot { task -> cycle.any { it.type == task.type && it.subject == task.subject &&
            it.part == task.part && it.region == task.region } }.toMutableList()
        var index = 0
        for (task in cycle) {
            result.add(minOf(index, result.size), task)
            index += if (task.type == HanziDrillType.PartAlone) 1 else 3
        }
        return result
    }

    /** Practice of one component of [sign] after a miss: alone, then in its place. */
    fun partPractice(sign: String, part: Int): List<HanziDrill> = listOfNotNull(partAlone(sign, part),
        missingPart(sign, part))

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
            missingPart(sign, index)?.let(steps::add)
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
        val examples = (members + data.graphicFamily(radical.form, familiar).map { it.sign })
            .distinct().filter { it != radical.form && data[it]?.parts?.any { p -> p.ids == radical.form } == true }
            .sortedByDescending { it in familiar }.take(4)
        val name = HanziDrill(HanziDrillType.Radical, radical.form, clue = buildString {
            append("Ключ «${radical.name}»")
            if (examples.isNotEmpty()) {
                append("\n").append(examples.joinToString("   "))
                append("\nНапиши общий компонент")
            }
        })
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
        .sortedWith(compareByDescending<Pair<HanziRadical, List<String>>> { (_, signs) -> signs.count { it in familiar } }
            .thenByDescending { (_, signs) -> signs.any(hard::contains) })
        .mapNotNull { (radical, signs) -> radical(radical, signs, parts[radical.form]).firstOrNull()
            ?.takeIf { it.type != HanziDrillType.Radical || '\n' in it.clue } }.take(limit)

    fun daily(profiles: Map<String, HanziProfile>, cards: List<WordCard>, now: Long,
        parts: Map<String, HanziPartProgress> = emptyMap(), focus: Int = 2,
        sentences: HanziSentenceExamples = HanziSentenceExamples()): List<HanziDrill> {
        val writing = writingTargets(profiles, cards)
        val targets = profiles.filterKeys { it in writing && hasStrokes(it) }
        val priority = savedSignOrder(cards, profiles).withIndex().associate { it.value to it.index }
        val transfers = transferChecks(targets, cards, now, sentences, focus)
        val checked = transfers.map { it.subject }.toSet()
        // Keep a recovered sign out of drills that reveal its form before its next check.
        val probes = targets.filterValues { it.practice.recallBeforeModel }
        val regular = targets.filterNot { it.key in probes || it.key in checked }
        val byDue = regular.entries.sortedWith(compareBy<Map.Entry<String, HanziProfile>> { it.value.skill(HanziSkill.Memory).due }
            .thenBy { priority[it.key] })
        val overdue = byDue.filter { it.value.skill(HanziSkill.Memory).let { p -> p.attempts > 0 && p.due <= now } }
        val hard = overdue.filter { it.value.difficult }.take(focus)
        val fresh = if (hard.size >= focus) emptyList() else byDue.filter { it.value.skill(HanziSkill.Memory).attempts == 0 }.take(3)
        val practiceTargets = if (hard.size >= focus) regular.filterValues { it.skill(HanziSkill.Memory).attempts > 0 } else regular
        val hardSigns = hard.map { it.key }.toSet()
        val totals = profiles.values.methodTotals()
        val result = (hard + overdue.filter { it.key !in hardSigns }.take(10))
            .flatMap { (sign, profile) ->
                if (profile.stage == LearningStage.Learning && (profile.correction?.issue == HandwritingIssue.Recall ||
                        sign in hardSigns)) intensiveSteps(sign, profile)
                else if (profile.learning.memory.checks > 0 && (profile.correction != null || profile.needsEarlierHelp()))
                    recommend(sign, profile, parts, totals)
                else listOf(HanziDrill(HanziDrillType.Memory, sign))
            }.toMutableList()
        result += fresh.flatMap { (sign, profile) ->
            val construction = if (profile.needsConstructor()) construct(sign, profile.weakPart()) else null
            if (transfers(sign) && profile.stage == LearningStage.New) listOf(HanziDrill(HanziDrillType.Memory, sign))
            else if (construction == null) listOf(HanziDrill(HanziDrillType.Study, sign), HanziDrill(HanziDrillType.Memory, sign))
            else listOf(HanziDrill(HanziDrillType.Study, sign), construction)
        }
        result += radicalPractice(practiceTargets.keys, hardSigns, parts, now, limit = 2)
        val shared = parts.entries.filter { (_, progress) ->
            progress.misses.size >= 2 && progress.progress.due <= now
        }.sortedByDescending { it.value.misses.size }.firstNotNullOfOrNull { (part, progress) ->
            transferCycle(part, progress, profiles).takeIf { it.isNotEmpty() }
        }.orEmpty()
        if (shared.isEmpty()) {
            parts.entries.asSequence().filter { it.value.transferSites.isNotEmpty() && it.value.progress.due <= now }
                .sortedBy { it.value.progress.due }.firstNotNullOfOrNull { (part, progress) ->
                    (progress.misses + progress.transferSites).firstNotNullOfOrNull { sign ->
                        if (sign in familiar && profiles[sign]?.goal != HanziGoal.Recognize) targetedPart(sign, part) else null
                    }
                }?.let { result.add(0, it) }
        }
        result += practiceTargets.entries.filter { it.value.skill(HanziSkill.Structure).due <= now }.take(4)
            .mapNotNull { (sign, _) -> assemble(sign) }
        result += overdue.filter { it.value.stage >= LearningStage.Consolidating }.take(2).flatMap { (sign, _) ->
            val contextual = cards.firstNotNullOfOrNull { sentenceUse(sign, it, sentences, profiles[sign]) }
            if (contextual != null) listOf(contextual) else wordUse(sign, cards).take(1)
        }
        val audioCards = cards.filter { card -> card.word.studySigns().any { it in practiceTargets } }
        val audio = dictation(audioCards, profiles)
        val meaning = if (script == WritingScript.CHINESE) {
            val used = result.mapNotNull { it.sentence?.sentence?.writingContextId() }.toSet()
            audioCards.asSequence().mapNotNull { card ->
                card.word.studySigns().firstNotNullOfOrNull { sign ->
                    val profile = practiceTargets[sign] ?: return@firstNotNullOfOrNull null
                    if (profile.stage < LearningStage.Consolidating || profile.skill(HanziSkill.Dictation).due > now)
                        return@firstNotNullOfOrNull null
                    contexts(sign, listOf(card), sentences, profile).firstOrNull {
                        it.sentence!!.sentence.writingContextId() !in used
                    }?.asMeaningDictation()
                }
            }.distinctBy { it.subject }.take(2).toList()
        } else emptyList()
        result += (meaning + audio.filter { task ->
            val written = task.required.map { task.answer[it] }
            written.all { it in practiceTargets && practiceTargets.getValue(it).stage >= LearningStage.Consolidating } &&
                written.any { practiceTargets.getValue(it).skill(HanziSkill.Dictation).due <= now } &&
                meaning.none { it.subject in written }
        }).sortedByDescending { task -> task.answer.any { targets[it]?.correction?.skill == HanziSkill.Dictation } }
            .groupBy { it.type }.values.flatMap { it.take(2) }.take(5)
        val recall = probes.entries.filter { it.value.skill(HanziSkill.Memory).due <= now }
            .sortedBy { it.value.skill(HanziSkill.Memory).due }.take(3)
            .map { HanziDrill(HanziDrillType.Memory, it.key) }
        val remaining = spaceTransfer(result.distinct(), shared).filterNot { drill ->
            drill.subject in probes || drill.parentSign in probes || drill.answer.any { it in probes || it in checked }
        }
        return (transfers + recall + remaining).take(24)
    }

    private companion object { const val MAX_EXTRAS = 12 }
}
