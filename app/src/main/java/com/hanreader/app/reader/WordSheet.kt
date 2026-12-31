package com.hanreader.app.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.LexiconIcons
import com.hanreader.app.Appearance
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.Panel
import com.hanreader.app.Speaker
import com.hanreader.app.WordFont
import com.hanreader.app.ai.*
import com.hanreader.app.cjk.CjkBridgeNote
import com.hanreader.app.cjk.UsualChineseNote
import com.hanreader.app.cjk.pairOf
import com.hanreader.app.cjk.usualOf
import com.hanreader.app.cjk.rememberCjkBridge
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.isHan
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Mark a problematic translation locally and open the existing scoped correction editor. */
@Composable
private fun DoubtRow(word: String, key: String, shown: String, sentence: String, source: String, onCorrect: () -> Unit) {
    val context = LocalContext.current
    var doubted by remember(word, sentence) { mutableStateOf(Doubts.has(context, word, sentence)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = {
            if (!doubted) {
                Doubts.add(context, Doubts.Doubt(word, key, shown, sentence, source))
                ReadingChecks.record(context, ReadingChecks.Event.FLAG)
                doubted = true
            }
            onCorrect()
        }, contentPadding = PaddingValues(0.dp)) {
            Text(if (doubted) "Отмечено · исправить" else "Не подходит", style = MaterialTheme.typography.bodyMedium)
        }
        if (doubted) TextButton(onClick = {
            Doubts.remove(context, word, sentence); doubted = false
        }) { Text("Убрать отметку", style = MaterialTheme.typography.bodySmall) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun WordSheet(
    selection: Selection,
    block: ReaderBlock.Text,
    engine: com.hanreader.app.lang.LanguageModule,
    saved: Set<String>,
    known: Set<String>,
    /** Whether a word counts as known (marks, level, cards or known parts). */
    isKnown: (String) -> Boolean,
    /** The reader's / the level's mark of a word. */
    markOf: (String) -> kotlinx.coroutines.flow.Flow<com.hanreader.app.KnownWord?>,
    speaker: Speaker,
    onKnown: (String, Boolean) -> Unit,
    onClearKnown: (String) -> Unit,
    highlight: com.hanreader.app.Highlight?,
    /** (colour, the highlight there is, for the whole book) */
    onHighlight: (Int, com.hanreader.app.Highlight?, Boolean) -> Unit,
    onHighlightWholeBook: (com.hanreader.app.Highlight?, Boolean) -> Unit = { _, _ -> },
    onNote: (com.hanreader.app.Highlight, String) -> Unit,
    onRemoveHighlight: (com.hanreader.app.Highlight) -> Unit,
    /** The reader's own meanings (see [ContextMeanings]), the key of this word for each scope, and how to change one (blank removes it). */
    aiCheck: AiCheck? = null,
    aiAvailable: Boolean = false,
    aiEnabled: Boolean = false,
    aiBusy: Boolean = false,
    aiChecking: Boolean = false,
    aiMessage: String? = null,
    aiAutomatic: Boolean = false,
    aiLimitReached: Boolean = false,
    onAiCheck: () -> Unit = {},
    onAiState: (AiCheck, String) -> Unit = { _, _ -> },
    /** «Объяснить предложение» with this word in focus. */
    aiExplain: (@Composable () -> Unit)? = null,
    userMeanings: Map<String, String> = emptyMap(),
    meaningKey: (MeaningScope, String) -> String = { _, key -> key },
    onUserMeaning: (String, String) -> Unit = { _, _ -> },
    /** Words the reader split, and how to split or join one. */
    userSplits: Set<String> = emptySet(),
    onSplit: (String, Boolean) -> Unit = { _, _ -> },
    onChange: (Selection) -> Unit,
    onDismiss: () -> Unit,
    /** Starts reading aloud from the sentence of the word. */
    onReadFromHere: (() -> Unit)? = null,
    onSave: (String, String, String, String, (Result<Boolean>) -> Unit) -> Unit,
    recommendation: Recommendation? = null,
    userNames: Set<String> = emptySet(),
    /** Names the book analysis found (and the reader marked): their card gives the name in Russian. */
    bookNames: Set<String> = emptySet(),
    onUserName: (String, Boolean) -> Unit = { _, _ -> },
    /** Where the word stands, for a doubted translation: «El narco · 5. Magnates». */
    doubtSource: String = "",
    onWikipedia: (() -> Unit)? = null,
    entityPanel: (@Composable () -> Unit)? = null,
    wordFamiliarity: WordFamiliarity? = null,
    markedContextSense: Boolean = false,
    /** The word's cards: stage, review, «Помню / Забыл», picture. Gets the card word, the meaning chosen here ("" for none) and the sentence. */
    studyPanel: (@Composable (String, String, String) -> Unit)? = null,
    writingCards: Map<String, List<com.hanreader.app.WordCard>> = emptyMap(),
    /** The quick view is for ordinary taps. Explicit selection and annotation open the full entry. */
    compact: Boolean = false,
    adaptive: Boolean = false,
    /** A phrase can start before the word the reader tapped. */
    hereKeyAt: ((Int) -> String)? = null,
    recordLookup: (@Composable (LookupCard) -> Unit)? = null,
    appearance: Appearance? = null,
    temporaryHelp: Boolean = false,
    bookVoiceLabel: String? = null,
    onMeaningOnly: ((String) -> Unit)? = null,
    onSelectiveReading: (() -> Unit)? = null,
    /** A Japanese word whose meaning the reader knows from Chinese. */
    clearThroughChinese: Boolean = false,
    /** Where the reader has met a construction; null when the reading history is off. */
    grammarHistory: ((String) -> kotlinx.coroutines.flow.Flow<List<WordHistoryContext>>)? = null,
) {
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { speaker.stop() }
    androidx.compose.runtime.DisposableEffect(speaker, selection.block, selection.first, selection.last) {
        onDispose { speaker.stop() }
    }
    var expanded by remember(selection.block, block.text) { mutableStateOf(false) }
    val preview = compact && !expanded
    val tokens = block.tokens
    val first = tokens[selection.first]
    val last = tokens[selection.last]
    val word = block.text.substring(first.start, last.end)
    // The Chinese card: dictionary entry, characters, readings. Other languages: their own part below.
    val zh = engine as? ZhEngine
    // A language with an alphabet (Spanish, English): its readings of the word, the one the context chose first.
    val alpha = engine as? com.hanreader.app.lang.AlphabeticModule
    val phrase = remember(engine, block.text, tokens, selection) {
        if (selection.first == selection.last) alpha?.dictionaryExpression(block, selection.first) else null
    }
    var wordOnly by remember(selection, block.text) { mutableStateOf(false) }
    val grouped = compact && phrase?.grouped == true
    val analyses = remember(engine, tokens, selection, grouped) {
        if (grouped) alpha?.wordAlone(block, selection.first).orEmpty()
        else alpha?.cardAnalyses(tokens, block.text, selection.first, selection.last).orEmpty()
    }
    val aiTranslation = aiCheck?.takeIf { !wordOnly && it.state == "accepted" }?.translation?.takeIf { it.isNotBlank() }
    val entryKey = if (zh != null) word else analyses.firstOrNull()?.entry?.key ?: word.lowercase()
    val target = dictionaryTarget(block, selection.first..selection.last, entryKey,
        phrase?.takeIf { preview && !wordOnly }, aiTranslation?.let { aiCheck.start until aiCheck.end },
        userMeanings, meaningKey, hereKeyAt)
    val expression = target.expression
    val es = expression?.analyses ?: analyses
    val meaningKeys = target.keys
    val own = target.own
    val userMeaning = own?.second
    // The word «Знаю» and the conjugation are about (limitarse: limitar).
    val esLemma = remember(engine, es) { alpha?.cardLemma(es) }
    val entry = remember(word) { zh?.lookup(word)?.takeIf { it.hasDefinition } }
    // A combination the dictionary lacks: its dictionary words (革命 + 党), else its characters.
    val composed = remember(word) { if (entry == null) zh?.compose(word) else null }
    val chars = remember(word) { if (entry == null) composed ?: zh?.characters(word).orEmpty() else emptyList() }
    // The word cards and «Знаю» are about: Spanish hablo → hablar; Chinese: the word itself.
    val cardWord = remember(word, esLemma, engine) { if (zh != null) word else esLemma ?: engine.lemma(word) }
    // One token: its reading in context (慢慢地 de, not the dictionary's dì).
    val contextualToken = remember(first, aiCheck) { AiPinyin.apply(first, aiCheck) }
    val contextualPinyin = contextualToken.pinyin
    val japaneseReading = contextualToken.jaReading.takeIf { selection.first == selection.last }
    // A construction DeepSeek read anew (借钱不还: bù huán) keeps that reading over the dictionary's.
    val aiReading = remember(tokens, selection, aiCheck) {
        if (aiCheck?.pinyin == null || aiCheck.state != "accepted") null
        else tokens.subList(selection.first, selection.last + 1).filter { it.kind == TokenKind.HAN }
            .map { AiPinyin.apply(it, aiCheck) }.takeIf { t -> t.any { it.pinyin.isNotEmpty() } }?.joinToString(" ") { it.pinyin }
    }
    val reading = if (zh == null) "" else if (selection.first == selection.last && contextualPinyin.isNotEmpty())
        contextualPinyin
        else aiReading ?: entry?.pinyin ?: tokens.subList(selection.first, selection.last + 1).joinToString(" ") { it.pinyin }
    // A single token keeps the meanings of its reading on the page (得 de, 重重 zhòng zhòng).
    val pageReading = if (zh != null && selection.first == selection.last) first.pinyin.takeIf { it.isNotEmpty() } else null
    val selectedMeaning = first.contextMeaning.takeIf { selection.first == selection.last && !grouped }
    val russian = zh?.russianSenses(word, pageReading, selectedMeaning) ?: es.firstOrNull()?.entry?.let { alpha?.senses(it) }.orEmpty()
    val otherReadings = remember(word, pageReading, preview) {
        if (preview) emptyList() else zh?.otherReadings(word, pageReading).orEmpty()
    }
    // The construction the word is or belongs to (ほうがいい, 把, 虽然 … 但是), and what a particle or the endings do here.
    val one = selection.first == selection.last
    val grammar = remember(block, selection, engine) { if (one) grammarHelp(engine, block, selection.first) else emptyList() }
    val grammarLine = remember(block, selection, engine, es) {
        if (one) grammarNote(engine, block, selection.first, es.firstOrNull()?.grammar?.takeIf { preview }) else null
    }
    // A name without a Russian meaning: the name in Russian letters (罗飞 «Ло Фэй (имя)»), not its characters' meanings.
    val nameInRussian = remember(word, block, selection, bookNames, userNames, russian) {
        if (zh == null || russian.isNotEmpty() || (word !in bookNames && word !in userNames && zh.nameKind(word) == null)) null
        else {
            val syllables = tokens.subList(selection.first, selection.last + 1).flatMap { t -> t.syllables.ifEmpty { t.pinyin.split(' ') } }
            com.hanreader.app.zh.Palladius.name(syllables, ChineseNames.isSurname(word[0]) && word.length in 2..4)?.let { "$it (имя)" }
        }
    }
    // A language with an alphabet: the reading the sentence chose (with its meaning, «durmiente#шпала»), else the card's first.
    val alphaReading = japaneseReading ?: first.pinyin.takeIf { !grouped && '#' in it && (selection.first == selection.last || com.hanreader.app.lang.ContextRules.key(it) == es.firstOrNull()?.entry?.key) } ?: es.firstOrNull()?.entry?.key
    val aiExpression = aiCheck?.takeIf { row -> userMeaning == null && aiTranslation != null &&
        (row.original.any(Char::isWhitespace) || tokens.count {
            it.kind == TokenKind.HAN && it.start >= row.start && it.end <= row.end
        } > 1) }?.let { row -> if (zh != null) engine.searchForm(row.original) else row.original }
    val aiExpressionReading = if (zh != null && aiExpression != null)
        tokens.filter { it.kind == TokenKind.HAN && it.start >= aiCheck.start && it.end <= aiCheck.end }
            .map { AiPinyin.apply(it, aiCheck).pinyin }.filter { it.isNotBlank() }.joinToString(" ") else ""
    val saveWord = aiExpression ?: cardWord
    val chosen = if (zh != null) !selectedMeaning.isNullOrBlank()
        else !es.firstOrNull()?.entry?.contextMeaning.isNullOrBlank()
    // A second analysis can disambiguate the same spelling differently. Do not offer
    // credit for the first one just because its part of speech has only one gloss.
    val candidates = if (chosen || es.size < 2 || russian.isEmpty()) russian
        else russian + es.drop(1).flatMap { it.entry.ru }
    val hint = dictionaryHint(userMeaning, aiTranslation, nameInRussian, candidates, chosen, oneSense = es.singleOrNull()?.entry?.oneSense == true) {
        (if (zh == null) engine.cardTranslation(expression?.key ?: cardWord.takeIf(com.hanreader.app.ja.JaGrammar::isKey) ?: word, alphaReading) else zh.cardTranslation(word, pageReading, selectedMeaning))
            ?: chars.joinToString(" + ") { engine.cardTranslation(it.word) ?: it.shortGloss(1) }
    }
    val primaryMeaning = hint.text ?: "нет в словаре"
    val sentence = remember(word, selection, block.text, engine) { ChapterBuilder.sentence(block.text, first.start, last.end, engine.info.sentenceEnd) }
    var status by remember(sentence, saveWord, primaryMeaning) { mutableStateOf<String?>(null) }
    var saving by remember(sentence, saveWord, primaryMeaning) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isSaved = saveWord in saved
    // The card holds the dictionary form, the meaning here may be that of the form on the page: 動きません «не двигаются».
    val cardMeaning = remember(engine, saveWord, first, selection, hint, aiExpression, japaneseReading) {
        val ja = engine as? com.hanreader.app.ja.JaEngine
        if (ja == null || !hint.contextual || aiExpression != null || selection.first != selection.last) primaryMeaning
        else com.hanreader.app.ja.JaCardMeaning.of(ja, saveWord, ja.lemmaReading(first), first.text, primaryMeaning)
    }
    val cardHint = if (hint.text == null || cardMeaning == primaryMeaning) hint else hint.copy(text = cardMeaning)
    val sameSense = writingCards[saveWord].orEmpty().any { it.translation == cardMeaning }
    // Pronunciation and grammatical information belong to the card headword.
    val cardReading = if (aiExpression != null) aiExpressionReading else if (zh == null)
        es.firstOrNull()?.entry?.let { e ->
            val pronunciation = japaneseReading?.takeIf { word == saveWord } ?: e.pronunciation
            listOf(pronunciation, e.posLabel).filter { it.isNotEmpty() }.joinToString(" · ")
        } ?: japaneseReading?.takeIf { word == saveWord }.orEmpty()
    else reading
    recordLookup?.invoke(LookupCard(saveWord, cardReading, cardHint.text.orEmpty()))
    fun save() {
        if (saving || hint.text == null) return
        saving = true
        status = null
        onSave(saveWord, cardReading, cardMeaning, sentence) { result ->
            scope.launch {
                saving = false
                status = result.fold(
                    onSuccess = { created -> if (created) "Добавлено в карточки" else "Пример добавлен к карточке" },
                    onFailure = { "Не удалось сохранить карточку. Попробуй ещё раз." }
                )
            }
        }
    }

    val context = LocalContext.current
    LaunchedEffect(Unit) { ReadingChecks.record(context, ReadingChecks.Event.OPEN) }
    var correcting by remember(selection, word) { mutableStateOf(false) }
    var correctingHere by remember(selection, word) { mutableStateOf(false) }
    var details by remember(selection.block, block.text) { mutableStateOf(false) }
    val growLeft = SelectionBounds.neighbour(tokens, selection.first, -1)
    val growRight = SelectionBounds.neighbour(tokens, selection.last, 1)
    val shrinkLeft = SelectionBounds.shrink(tokens, selection.first..selection.last, true)
    val shrinkRight = SelectionBounds.shrink(tokens, selection.first..selection.last, false)
    fun changeBounds(range: IntRange) {
        ReadingChecks.record(context, ReadingChecks.Event.BOUNDARY)
        onChange(selection.copy(first=range.first,last=range.last))
    }
    val titleEnd = phrase?.range?.takeIf { it.first == selection.first && first.phraseLemma == cardWord }
        ?.let { tokens[it.last].end } ?: last.end
    val shownWord = block.shown.substring(first.start, titleEnd)
    val sourceWord = block.text.substring(first.start, titleEnd)
    val aiSpan = aiCheck?.takeIf { aiExpression != null && it.start >= 0 && it.end <= block.shown.length &&
        it.start <= first.start && it.end >= last.end }
    val focusSpan = when {
        aiSpan != null -> aiSpan.start until aiSpan.end
        aiExpression != null -> null
        expression != null -> tokens[expression.range.first].start until tokens[expression.range.last].end
        else -> first.start until titleEnd
    }
    val focus = remember(block, sentence, focusSpan, aiCheck, engine) {
        focusSpan?.let { focusPhrase(block, sentence, it, engine.info, aiCheck) }
    }
    val otherExample = remember(writingCards, saveWord, sentence, engine, cardHint) {
        contrastCard(writingCards[saveWord].orEmpty(), saveWord, engine.info, sentence, cardHint)
    }
    // The same signs in the other of the two languages: 手紙 is a letter, 手纸 is toilet paper.
    val bridge = rememberCjkBridge(appearance?.cjkBridge != false)
    val pair = remember(bridge, engine, cardWord, first, selection, aiExpression) {
        if (aiExpression != null) null else bridge?.pairOf(engine, cardWord, first.takeIf { selection.first == selection.last })
    }
    // 写真 -> 照片: the word the Chinese use when the signs do not lead to it.
    val usualChinese = remember(bridge, engine, cardWord, first, selection, aiExpression) {
        if (aiExpression != null) emptyList()
        else bridge?.usualOf(engine, cardWord, first.takeIf { selection.first == selection.last }).orEmpty()
    }
    // The safety net: DeepSeek read the sentence and found another meaning than the usual one of the pair.
    val pairContext = remember(pair, aiCheck, wordOnly, userMeaning, engine, cardWord) {
        val row = aiCheck?.takeIf { pair != null && !wordOnly && userMeaning == null && it.state in setOf("accepted", "proposed") }
        row?.translation?.takeIf { it.isNotBlank() && !sharesMeaning(it, listOfNotNull(
            if (zh == null) pair?.japaneseMeaning else pair?.chineseMeaning,
            engine.glossShort(first), engine.wholeMeaning(cardWord, if (zh == null) japaneseReading else pageReading))) }
    }
    val named = word in bookNames || word in userNames || cardWord in bookNames || cardWord in userNames
    var writing by remember(selection, shownWord) { mutableStateOf(false) }
    // Japanese: kanji and kana are written with KanjiVG strokes, readings from KANJIDIC2.
    val japaneseWriting = zh == null && com.hanreader.app.lang.Languages.current == com.hanreader.app.lang.Languages.JAPANESE &&
        shownWord.any(com.hanreader.app.ja.JaScript::isJapanese)
    if (writing && japaneseWriting) {
        val writingChars = com.hanreader.app.writing.rememberJapaneseWritingChars(shownWord)
        val writingExample = remember(shownWord, selection, primaryMeaning, japaneseReading) {
            com.hanreader.app.WordCard(
                language = com.hanreader.app.lang.Languages.JAPANESE.tag, word = shownWord,
                reading = japaneseReading.orEmpty(), translation = primaryMeaning,
                example = ChapterBuilder.sentence(block.shown, first.start, titleEnd, engine.info.sentenceEnd), exampleTranslation = "",
            )
        }
        val savedCards = remember(writingCards) { writingCards.values.flatten() }
        com.hanreader.app.writing.WritingSheet(shownWord, writingChars, example = writingExample, savedCards = savedCards,
            script = com.hanreader.app.writing.WritingScript.JAPANESE) { writing = false }
    }
    if (writing && zh != null) {
        val writingChars = remember(shownWord, tokens, selection, aiCheck, zh) {
            val syllables = tokens.subList(selection.first, selection.last + 1).flatMap { raw ->
                val token = AiPinyin.apply(raw, aiCheck)
                token.display.mapIndexedNotNull { index, char ->
                    if (char.isHan()) token.syllables.getOrNull(index).orEmpty() else null
                }
            }
            shownWord.filter { it.isHan() }.mapIndexed { index, char ->
                val dictionaryChar = zh.searchForm(char.toString())
                val pronunciation = syllables.getOrNull(index)?.takeIf(String::isNotBlank) ?: zh.reading(dictionaryChar)
                com.hanreader.app.writing.WritingChar(char.toString(), pronunciation, zh.charGloss(dictionaryChar, pronunciation))
            }
        }
        val writingExample = remember(shownWord, selection, primaryMeaning) {
            com.hanreader.app.WordCard(
                language = com.hanreader.app.lang.Languages.CHINESE.tag, word = shownWord,
                reading = writingChars.mapNotNull { it.pinyin }.joinToString(" "), translation = primaryMeaning,
                example = ChapterBuilder.sentence(block.shown, first.start, titleEnd, engine.info.sentenceEnd), exampleTranslation = "",
            )
        }
        val savedCards = remember(writingCards) { writingCards.values.flatten() }
        com.hanreader.app.writing.WritingSheet(shownWord, writingChars, example = writingExample, savedCards = savedCards) { writing = false }
    }

    val scroll = key(preview) { rememberScrollState() }
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = compact || expanded)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = if (preview) 18.dp else 24.dp)
                .padding(bottom = if (preview) 16.dp else 28.dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Wraps: a long combination must not squeeze the reading into a column.
            val mark by key(cardWord) { remember(cardWord) { markOf(cardWord) }.collectAsState(initial = null) }
            val knownNow = when (mark?.source) {
                ReaderViewModel.UNKNOWN -> false
                "manual", MEANING_ONLY -> true
                else -> isKnown(cardWord) || (first.phraseLemma == cardWord && first.pinyin in known)
            }
            val wordChar = engine.info.isWordChar
            val canMark = if (alpha != null) word.any(wordChar) && word.all {
                wordChar(it) || it in "'’- " || Character.getType(it) == Character.NON_SPACING_MARK.toInt()
            } else word.length <= 8 && word.all(wordChar)
            val markable = canMark && saveWord == cardWord
            val name = named
            val splitReading = markable && !name && selection.first == selection.last &&
                engine.info.readingTitle != null && first.canKeepReading(cardWord) &&
                (appearance?.pinyinMode == PinyinMode.UNKNOWN || mark?.source == MEANING_ONLY) &&
                onMeaningOnly != null
            val controls: @Composable () -> Unit = {
                if (markable && (!preview || splitReading)) {
                    DictionaryMarks(
                        source = mark?.source,
                        onKnown = { onKnown(cardWord, it) },
                        onMeaningOnly = if (splitReading) ({ onMeaningOnly?.invoke(cardWord) }) else null
                    )
                }
                if (appearance != null && saveWord == cardWord) {
                    DictionaryMode(appearance, temporaryHelp, engine.info.readingTitle,
                        knownNow, mark?.source, name, onSelectiveReading, clearThroughChinese)
                }
            }
            if (preview) {
                // Never attach an expression's meaning to an isolated word or mark that word known.
                val title = when {
                    aiSpan != null -> block.shown.substring(aiSpan.start, aiSpan.end)
                    aiExpression != null -> aiExpression
                    expression != null -> block.shown.substring(tokens[expression.range.first].start,
                        tokens[expression.range.last].end)
                    else -> shownWord
                }
                val subtitle = if (aiExpression != null) aiExpressionReading else if (zh != null) reading else
                    listOfNotNull(cardWord.takeUnless { it.equals(title, ignoreCase = true) },
                        (japaneseReading ?: es.firstOrNull()?.entry?.pronunciation)
                            ?.takeUnless { com.hanreader.app.ja.JaGrammar.isKey(cardWord) && it == title },
                        es.firstOrNull()?.entry?.posLabel)
                        .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                CompactDictionary(
                    title = title, subtitle = subtitle, hint = hint, personalScope = own?.first,
                    otherSense = knownNow && markedContextSense,
                    isPhrase = aiExpression != null || expression != null,
                    known = knownNow,
                    onKnown = if (markable && !splitReading) ({ value -> onKnown(cardWord, value) }) else null,
                    saveLabel = when {
                        sameSense -> "Добавить пример"
                        isSaved -> "Сохранить значение"
                        else -> "Изучать"
                    },
                    saving = saving, feedback = status,
                    onSave = { save() },
                    voiceLabel = Kokoro.choice(LocalContext.current, com.hanreader.app.lang.Languages.current).mode.label,
                    onSpeak = { speaker.speak(title, STUDY_LANGUAGE) },
                    onDetails = {
                        expanded = true
                        details = true
                        if (expression != null) onChange(selection.copy(first = expression.range.first, last = expression.range.last))
                    },
                    onDismiss = onDismiss,
                    extraAction = {
                        if (wordOnly || expression != null || aiExpression != null) {
                            TextButton(onClick = { wordOnly = !wordOnly }, contentPadding = PaddingValues(0.dp)) {
                                Text(if (wordOnly) "Вернуться к выражению" else "Только слово «${first.display}»")
                            }
                        } else if (phrase != null) {
                            val (range, label, meaning) = phrase
                            TextButton(onClick = { expanded = true; changeBounds(range) }, contentPadding = PaddingValues(0.dp)) {
                                Text(listOfNotNull(label, meaning).joinToString(" — "))
                            }
                        }
                    }
                )
                if (pair != null && !named) CjkBridgeNote(pair, japanese = zh == null, sounds = false, context = pairContext)
                if (!named) UsualChineseNote(usualChinese)
                if (grammarLine != null) Text(grammarLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                grammar.forEach { GrammarHelpPanel(it, grammarHistory, sentence, engine.info.sentenceEnd, full = false) }
                controls()
                if (focus != null) DictionaryFocus(focus, hint, otherExample, compact = true)
                if (aiChecking && userMeaning == null) Text("DeepSeek проверяет это слово…",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                com.hanreader.app.CardVoiceStatus(speaker)
                return@Column
            }
            val knownReason = when {
                mark?.source == ReaderViewModel.UNKNOWN -> "отмечено «Не знаю»"
                mark?.source == "manual" -> "отмечено «Знаю»"
                mark?.source == MEANING_ONLY -> "отмечено «Знаю смысл»"
                mark != null -> "знакомо по уровню " + mark!!.source.replace("hsk3:", "HSK 3.0 · ").replace("hsk2:", "HSK 2.0 · ")
                    .let { s -> engine.levels?.takeIf { zh == null && s.startsWith(com.hanreader.app.lang.Languages.current.tag + ":") }
                        ?.label(s.substringAfter(':').toIntOrNull() ?: 0) ?: s }
                word in known || cardWord in known -> "выучено в карточках"
                knownNow -> "знакомо по частям слова"
                else -> null
            }
            FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(shownWord, fontFamily = WordFont, fontSize = when { shownWord.length > 6 -> 28.sp; shownWord.length >= 3 -> 32.sp; else -> 40.sp }, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.alignByBaseline())
                if (shownWord != sourceWord) {
                    Text(sourceWord, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                }
                // A form of another word: hablo → hablar.
                if (zh == null && !cardWord.equals(sourceWord, ignoreCase = true)) {
                    Text("→ $cardWord", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.alignByBaseline())
                }
                Text(if (zh == null) japaneseReading ?: es.firstOrNull()?.entry?.pronunciation.orEmpty() else reading, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.alignByBaseline())
            }
            // A set expression: said before its meaning, since it is not read word by word.
            idiomKind(entry?.gloss)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            if (aiExpression != null && aiExpression != shownWord) {
                Text(aiExpression, style = MaterialTheme.typography.titleMedium, fontFamily = WordFont)
            }
            MeaningSummary(primaryMeaning, russian, hint.contextual, own?.first, hint.russian)
            if (pair != null && !named) CjkBridgeNote(pair, japanese = zh == null, sounds = true, context = pairContext)
            if (!named) UsualChineseNote(usualChinese)
            if (grammarLine != null) Text(grammarLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            grammar.forEach { GrammarHelpPanel(it, grammarHistory, sentence, engine.info.sentenceEnd, full = true) }
            controls()
            if (zh != null && shownWord.any { it.isHan() } || japaneseWriting) {
                TextButton(onClick = { writing = true }) {
                    Icon(LexiconIcons.Pen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Написать")
                }
            }
            if (knownNow && markedContextSense) {
                Text("Здесь у слова другое значение", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!knownNow && wordFamiliarity != null) {
                Text("${wordFamiliarity.level.label} · Встреч: ${wordFamiliarity.encounters} · " +
                    "Без подсказки и словаря: ${wordFamiliarity.unassisted} · Обращений: ${wordFamiliarity.lookups}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Even the dictionary may choose a different meaning for a new occurrence.
            studyPanel?.invoke(saveWord, cardHint.studyMeaning, sentence)
            DoubtRow(word, cardWord, primaryMeaning, sentence, doubtSource) { correctingHere = true; correcting = true }
            key(selection) { OwnMeaning(word, own, editing = correcting, startHere = correctingHere, onEditingChange = { open -> if (open) correctingHere = false; correcting = open }, suggestions = remember(word, russian, es) {
                (russian + es.drop(1).flatMap { it.entry.ru.take(2) }).distinct().take(8)
            }) { scope, text, _ ->
                val value = text.trim()
                ContextMeanings.edits(meaningKeys,scope,value).forEach { (key, meaning) -> onUserMeaning(key,meaning) }
                Doubts.correct(context,word,sentence,value,scope)
                if (value.isNotEmpty()) ReadingChecks.record(context,ReadingChecks.Event.CORRECT)
            } }
            if (focus != null) DictionaryFocus(focus, hint, otherExample, compact = false)
            else Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Text(sentence, Modifier.padding(14.dp), fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
            }
            Text("Произношение · " + speaker.source(STUDY_LANGUAGE), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { speaker.speak(word, STUDY_LANGUAGE) }) {
                    Icon(LexiconIcons.Volume, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Слово")
                }
                OutlinedButton(onClick = { speaker.speak(sentence, STUDY_LANGUAGE) }) {
                    Icon(LexiconIcons.Volume, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Фраза")
                }
                com.hanreader.app.PracticeVoiceButton(word, cardReading.takeIf { word == saveWord }.orEmpty(),
                    sentence, STUDY_LANGUAGE, speaker)
            }
            if (onReadFromHere != null) {
                if (!bookVoiceLabel.isNullOrBlank()) {
                    Text("Книга · $bookVoiceLabel", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = onReadFromHere, modifier = Modifier.fillMaxWidth()) {
                    Icon(LexiconIcons.Play, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Читать отсюда")
                }
            }
            Surface(
                onClick = { save() }, enabled = hint.text != null && !saving,
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            ) {
                Box(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text(if (saving) "Сохраняю…" else if (sameSense) "Добавить пример к карточке"
                        else if (isSaved) "Сохранить отдельное значение" else if (aiExpression != null) "Сохранить выражение в карточки" else "Сохранить в карточки", style = MaterialTheme.typography.titleMedium)
                }
            }
            status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            com.hanreader.app.CardVoiceStatus(speaker)
            phrase?.let { (range, phraseWord, meaning) ->
                Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Выражение: $phraseWord", style = MaterialTheme.typography.titleSmall)
                        meaning?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        TextButton(onClick = { changeBounds(range) }) { Text("Выделить выражение") }
                    }
                }
            }
            WordHistoryPanel(engine.info.tag, historySelectionLemma(block, selection.first, selection.last, engine, adaptive && !wordOnly))
            if (aiAvailable) {
                val status = aiWordStatus(aiCheck, aiEnabled, aiChecking, aiMessage, aiAutomatic, aiLimitReached, userMeaning != null)
                WordSheetSection("DeepSeek", subtitle = status) {
                    AiWordControls(aiCheck, aiEnabled, aiBusy || aiChecking, aiLimitReached, userMeaning != null, onAiCheck, onAiState,
                        refinable = aiRefinable(word))
                    aiExplain?.invoke()
                }
            }
            TextButton(onClick = { details = !details }, contentPadding = PaddingValues(0.dp)) {
                Text(if (details) "Скрыть разбор и словарь" else "Разбор и словарь")
            }
            if (details) {
                if (markable && knownReason != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(knownReason.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (mark?.source == ReaderViewModel.UNKNOWN || mark?.source == "manual" || mark?.source == MEANING_ONLY) {
                            TextButton(onClick = { onClearKnown(cardWord) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("Сбросить", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                // Meanings of the individual characters (目 глаз, 不 не…).
                val charRows = remember(word, selection) {
                    val inWord = tokens.subList(selection.first, selection.last + 1)
                    val syllables = inWord.flatMap { t -> if (t.syllables.size == t.text.length) t.syllables else List(t.text.length) { "" } }
                    if (zh == null || entry == null || word.length !in 2..4 || !word.all { it.isHan() }) emptyList()
                    else word.mapIndexed { k, c -> c.toString() to zh.charGloss(c.toString(), syllables.getOrNull(k)?.takeIf { it.isNotEmpty() }) }
                        .takeIf { rows -> rows.all { it.second != null } }.orEmpty()
                }
                if (charRows.isNotEmpty()) CharBreakdown(charRows)
                (if (zh != null && selectedMeaning != null) "локальное контекстное правило" else zh?.russianSource(word)?.label
                    ?: es.firstOrNull()?.let { it.entry.source ?: if (it.entry.machine) "машинный перевод Викисловаря" else "Викисловарь" })?.let {
                    Text("Русский · $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val measureWords = remember(word) { zh?.measureWords(word).orEmpty() }
                if (measureWords.isNotEmpty()) {
                    Text("Счётное слово: " + measureWords.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (otherReadings.isNotEmpty()) {
                    Text("Другие чтения", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    otherReadings.take(3).forEach { (p, ru) ->
                        Text("$p — $ru", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (entry != null) {
                    if (russian.isNotEmpty()) {
                        Text("English", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    entry.gloss.split("; ", "/").map { it.trim() }.filter { it.isNotEmpty() }
                        .take(if (russian.isEmpty()) 6 else 3).forEachIndexed { i, sense ->
                        Text(
                            "${i + 1}. $sense",
                            style = if (russian.isEmpty()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            color = if (russian.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    recommendation?.let { r ->
                        Text(
                            "Рекомендовано для твоего уровня: в книге ${r.bookCount} раз" +
                                (if (r.level in 1..7) " · HSK ${HskSystem.HSK3.levelTitle(r.level)}" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalThemeSpec.current.recommendedLine
                        )
                    }
                    if (entry.rank > 0) {
                        Text("Частотность: №${entry.rank}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (zh != null) {
                    Text(
                        if (composed != null) "Сочетание слов:" else "Слова нет в словаре. По иероглифам:",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    chars.forEach { c ->
                        Text("${c.word}  ${c.pinyin} — ${engine.cardTranslation(c.word) ?: c.shortGloss(2)}", style = MaterialTheme.typography.bodyLarge)
                    }
                } else if (es.isEmpty()) {
                    Text("Слова нет в словаре", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (zh == null && es.isNotEmpty()) {
                    // Spanish: what the form is (hablar, гл. · 3 л. ед. ч., претерит), other readings, English.
                    es.forEachIndexed { i, a ->
                        val about = listOf(a.entry.posLabel, a.grammar).filter { it.isNotEmpty() }.joinToString(" · ")
                        if (i > 0) {
                            Text("${a.entry.lemma} — ${(a.entry.ru.ifEmpty { a.entry.en }).take(2).joinToString("; ")}",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (about.isNotEmpty()) {
                            Text((if (i > 0 || a.entry.lemma != word.lowercase()) a.entry.lemma + ": " else "") + about,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    // Grammar of a verb form: tense or mood, person, compound forms with the neighbours, when it is used.
                    val note = remember(word, selection) {
                        alpha?.takeIf { selection.first == selection.last }?.formNote(tokens, selection.first, es)
                    }
                    note?.let { n ->
                        Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Разбор", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                n.construction?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontFamily = WordFont) }
                                Text(n.tense, style = MaterialTheme.typography.bodyLarge)
                                n.person?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                                n.pronouns?.let { Text("с местоимениями: $it", style = MaterialTheme.typography.bodyMedium) }
                                Text(n.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    // The whole conjugation of the verb, on demand (built from the forms table in the background).
                    if (es.first().entry.isVerb) {
                        val lemma = esLemma ?: es.first().entry.lemma
                        var showConj by remember(lemma) { mutableStateOf(false) }
                        TextButton(onClick = { showConj = !showConj }, contentPadding = PaddingValues(0.dp)) {
                            Text(if (showConj) "Скрыть спряжение" else "Спряжение $lemma")
                        }
                        if (showConj) {
                            // Null while it is being built; then the table, or nothing when the language has none.
                            val conj by produceState<Result<com.hanreader.app.lang.Conjugation?>?>(null, lemma) {
                                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                    runCatching { alpha?.conjugationTable(lemma) }
                                }
                            }
                            val c = conj
                            if (c == null) Text("Собираю формы…", style = MaterialTheme.typography.bodySmall)
                            else c.getOrNull()?.let { ConjugationTable(it) } ?: Text("Форм нет в словаре", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val en = es.first().entry.en
                    if (en.isNotEmpty()) {
                        Text("English", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        en.take(if (russian.isEmpty()) 4 else 2).forEachIndexed { i, sense ->
                            Text("${i + 1}. $sense", style = if (russian.isEmpty()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                                color = if (russian.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } // Optional dictionary and grammar details.
            WordSheetSection("Границы выделения") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { growLeft?.let { changeBounds(it..selection.last) } }, enabled = growLeft != null) { Text("← слово") }
                    OutlinedButton(onClick = { growRight?.let { changeBounds(selection.first..it) } }, enabled = growRight != null) { Text("слово →") }
                    if (shrinkLeft != null) OutlinedButton(onClick = { changeBounds(shrinkLeft) }) { Text("Убрать слева") }
                    if (shrinkRight != null) OutlinedButton(onClick = { changeBounds(shrinkRight) }) { Text("Убрать справа") }
                }
                // The dictionary glued two words together (把头 «подрядчик» where the text means 把 + 头): split it.
                val oneMultiChar = selection.first == selection.last && word.length >= 2 && word.all { it.isHan() }
                if (oneMultiChar) {
                    TextButton(onClick = { onSplit(word, true) }, contentPadding = PaddingValues(0.dp)) {
                        Text("Разделить «$word» на отдельные слова")
                    }
                } else if (word in userSplits) {
                    TextButton(onClick = { onSplit(word, false) }, contentPadding = PaddingValues(0.dp)) {
                        Text("Соединить «$word» обратно")
                    }
                }
            }
            WordSheetSection("Заметки и Википедия") {
                if (onWikipedia != null) TextButton(onClick = onWikipedia, contentPadding = PaddingValues(0.dp)) { Text("Найти в Википедии") }
                entityPanel?.invoke()
                val lexiconName = zh?.nameKind(word)
                val isUserName = word in userNames
                if (lexiconName != null || isUserName) {
                    Text(
                        "Имя собственное · " + (lexiconName?.title ?: "отмечено тобой"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (lexiconName == null) {
                    OutlinedButton(
                        onClick = { onUserName(word, !isUserName) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Text(if (isUserName) "Это не имя" else "Это имя — не учить, не подчёркивать")
                    }
                }
                val sentenceRange = remember(selection) { Highlights.sentence(block, selection.first, selection.last) }
                HighlightPanel(
                    current = highlight,
                    canWiden = sentenceRange != selection.first..selection.last,
                    onColor = { c, whole -> onHighlight(c, highlight, whole) },
                    onWholeBook = { on -> onHighlightWholeBook(highlight, on) },
                    onSentence = { onChange(selection.copy(first = sentenceRange.first, last = sentenceRange.last, phrase = true, done = true)) },
                    onNote = { n -> highlight?.let { onNote(it, n) } },
                    onRemove = { highlight?.let(onRemoveHighlight) }
                )
            }
        }
    }
}

@Composable
private fun WordSheetSection(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(if (expanded) "−" else "+")
        }
    }
    if (expanded) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

/** A verb's forms by tense and person (yo hablo, tú hablas…), the forms without a person first. */
@Composable
private fun ConjugationTable(c: com.hanreader.app.lang.Conjugation) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (c.nonFinite.isNotEmpty()) Text(c.nonFinite.joinToString("   "), style = MaterialTheme.typography.bodyMedium)
        for ((tense, rows) in c.tenses) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(tense, style = MaterialTheme.typography.labelLarge)
                for ((who, forms) in rows) {
                    Row {
                        Text(who, Modifier.width(118.dp), style = MaterialTheme.typography.bodySmall, color = muted)
                        Text(forms, style = MaterialTheme.typography.bodyMedium, fontFamily = WordFont)
                    }
                }
            }
        }
    }
}

/** The kind of set expression a dictionary meaning marks, CC-CEDICT style: chengyu, proverb, xiehouyu. */
internal fun idiomKind(gloss: String?): String? = when {
    gloss == null -> null
    gloss.contains("(xiehouyu)") -> "歇后语 · иносказание: первая часть намекает на смысл второй"
    gloss.contains("(proverb)") -> "谚语 · пословица"
    gloss.contains("(idiom)") -> "成语 · идиома: смысл не складывается из слов"
    else -> null
}

/** «Знаю» / «Не знаю» as one small two-part switch next to the word: the current state is filled. */
@Composable
internal fun KnownToggle(known: Boolean, onKnown: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.height(36.dp).border(1.dp, scheme.outline, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp))
    ) {
        for (value in listOf(true, false)) {
            val selected = known == value
            Box(
                Modifier.fillMaxHeight().background(if (selected) scheme.primary else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onKnown(value) }).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (value) "Знаю" else "Не знаю",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant
                )
            }
        }
    }
}

/** The reader's own meaning: shown first; added, edited or removed in place, for this place, this book or every book. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OwnMeaning(
    word: String,
    /** The meaning set now and where it applies; null: none. */
    own: Pair<MeaningScope, String>?,
    editing: Boolean,
    startHere: Boolean = false,
    onEditingChange: (Boolean) -> Unit,
    /** Dictionary senses to pick with one tap. */
    suggestions: List<String>,
    /** (where, meaning — blank removes it, where it applied before) */
    onChange: (MeaningScope, String, MeaningScope?) -> Unit
) {
    var text by remember(word, own) { mutableStateOf(own?.second.orEmpty()) }
    // A correction of one occurrence must not silently replace other senses in the book.
    var scope by remember(word, own, editing, startHere) { mutableStateOf(if (startHere) MeaningScope.HERE else own?.first ?: MeaningScope.HERE) }
    if (editing) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.OutlinedTextField(
                value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Моё значение") }, placeholder = { Text("например: держать в руках") },
                shape = RoundedCornerShape(14.dp), maxLines = 4
            )
            if (suggestions.isNotEmpty()) {
                Text("Из словаря", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    suggestions.forEach { s ->
                        androidx.compose.material3.SuggestionChip(onClick = { text = s }, label = { Text(s) })
                    }
                }
            }
            Text("Где показывать", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MeaningScope.entries.forEach { sc ->
                    androidx.compose.material3.FilterChip(selected = scope == sc, onClick = { scope = sc }, label = { Text(sc.title) })
                }
            }
            Row {
                TextButton(onClick = { onChange(scope, text.trim(), own?.first); onEditingChange(false) }, enabled = text.isNotBlank()) { Text("Сохранить") }
                if (own != null) TextButton(onClick = { onChange(own.first, "", null); onEditingChange(false) }) { Text("Удалить") }
                TextButton(onClick = { text = own?.second.orEmpty(); scope = own?.first ?: MeaningScope.HERE; onEditingChange(false) }) { Text("Отмена") }
            }
        }
    } else {
        TextButton(onClick = { onEditingChange(true) }, contentPadding = PaddingValues(0.dp)) {
            Text(if (own != null) "Изменить моё значение" else "+ Своё значение")
        }
    }
}

/** One line per character of a word: the character and its meaning in a few words. */
@Composable
internal fun CharBreakdown(rows: List<Pair<String, String?>>, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((c, gloss) in rows) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c, fontFamily = WordFont, fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(8.dp))
                Text(
                    gloss.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
