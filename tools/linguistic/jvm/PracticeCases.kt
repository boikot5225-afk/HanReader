package com.hanreader.app.reader

/** No database, account, network client or reader settings are involved in a recall round. */
internal fun practiceCases(expect: (String, Boolean) -> Unit) {
    val text = "I saw a saw."
    val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(text, false, emptyList())), 0, text.length)
    val noun = MeaningGroup("пила", "", MeaningSource.USER, 1, 0, 8, 11, text)
    val cue = requireNotNull(recallPrompt(chapter, noun))
    expect("recall anchors the second occurrence", cue.focus == 8..10 && cue.shown == "saw")
    expect("recall omits tentative answers", recallPrompt(chapter, noun.copy(source = MeaningSource.PROPOSED)) == null)
    expect("recall omits missing answers", recallPrompt(chapter, noun.copy(meaning = "")) == null)

    val item = SummaryItem("saw", "saw", false, 1, false, true, 0, 0)
    val first = ReviewWord(item, listOf(noun), cue)
    val next = ReviewWord(item.copy(key = "see", tapped = false), emptyList(),
        recallPrompt(chapter, noun.copy(meaning = "видел", start = 2, end = 5)))
    val words = listOf(next, first)
    val start = requireNotNull(ChapterRecall.start(words, emptyMap()))
    expect("recall starts with a tapped word, answer hidden", !start.revealed && start.current.answer == "пила")
    val skipped = requireNotNull(start.next())
    expect("skipping gives no extra work", skipped.last && !skipped.revealed && skipped.next() == null)
    val middle = requireNotNull(start.reveal().next(repeat = true))
    expect("requested repeat is delayed", !middle.revealed && middle.current.answer == "видел")
    val retry = requireNotNull(middle.next())
    expect("no repeated retry loop", retry.retry && retry.current == cue && !retry.revealed &&
        !retry.reveal().canRepeat && retry.reveal().next(repeat = true) == null)
    val decisions = mapOf("saw" to SummaryDecision.KNOWN, "see" to SummaryDecision.SAVED)
    expect("decided words leave the round", ChapterRecall.start(words, decisions) == null)
}
