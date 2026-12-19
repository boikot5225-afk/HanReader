package com.hanreader.app.en

import com.hanreader.app.lang.*
import org.junit.Assert.*
import org.junit.Test

/** Own synthetic diagnostics; literary holdout references are private and frozen separately. */
class EnReadingComfortTest {
    private val engine get() = EnBookContextAuditTest.engine
    private fun prepared(text: String) = engine.chapter(listOf(text),TextOptions())(text)
    private fun entry(text: String, word: String): LexEntry {
        val p=prepared(text);val i=p.tokens.indexOfFirst { it.text==word };assertTrue(word,i>=0)
        return engine.cardAnalyses(p.tokens,text,i,i).first().entry
    }
    private fun expression(text: String, key: String, meaning: String) {
        val tokens = prepared(text).tokens
        assertEquals(text, tokens.joinToString("") { it.text })
        val head = tokens.indexOfFirst { it.pinyin == key }
        assertTrue(text, head >= 0)
        val range = requireNotNull(engine.phraseAt(tokens, text, head)) { text }
        assertEquals(text, key, engine.phraseKey(tokens, text, head, range.last))
        assertEquals(text, meaning, engine.glossShort(tokens[head]))
        for (i in range.filter { tokens[it].phraseLemma == key }) {
            assertEquals(text, range, engine.phraseAt(tokens, text, i))
            if (i != head) assertNull(text, engine.glossShort(tokens[i]))
            val card = engine.cardAnalyses(tokens, text, i, i).first().entry
            assertEquals(text, key, card.lemma)
            assertEquals(text, meaning, engine.senses(card).first())
        }
        assertEquals(text, meaning, engine.senses(engine.cardAnalyses(tokens, text, head, range.last).first().entry).first())
    }

    @Test fun learningAFactDoesNotChangeFindingAnObject() {
        for (line in listOf("I found out why the train was late.", "We need to find out who owns the bicycle.",
            "On Monday, Mia found out that the concert had been cancelled on Friday.", "She found it out yesterday."))
            expression(line, "find out", "узнать, выяснить")
        assertEquals("find", entry("He found a coin outside.", "found").lemma)
        for (line in listOf("He found a coin outside.", "The keys were found out in the garden.", "We found it out on the road."))
            assertFalse(line, prepared(line).tokens.any { it.phraseLemma == "find out" })
    }

    @Test fun supplyAndMotionHaveDifferentBoundaries() {
        for (line in listOf("We ran out of milk before breakfast.", "The printer has run out of paper.",
            "The hikers still had food, but they had run out of water.", "We are running out of time."))
            expression(line, "run out of", "остаться без, исчерпать запас")
        val motion = prepared("She ran out of the building.").tokens
        val verb = motion.first { it.text == "ran" }
        assertEquals("run out", verb.phraseLemma)
        assertTrue(engine.glossShort(verb).orEmpty().contains("выбег"))
        assertNotEquals("run out of", motion.first { it.text == "of" }.phraseLemma)
        for (line in listOf("We ran out, of course.", "We ran out of\nwater.", "They ran out of town."))
            assertFalse(line, prepared(line).tokens.any { it.phraseLemma == "run out of" })
    }

    @Test fun pickUpNeedsObjectAndSituation() {
        for (line in listOf("I picked up my sister at the airport.", "The hotel bus will pick you up at six.",
            "Jon drove to the school. His neighbours had already picked the children up."))
            expression(line, "pick up", "забрать, подвезти")
        expression("She picked up Japanese in Kyoto.", "pick up", "освоить язык на практике")
        expression("She picked up some Italian in Rome.", "pick up", "освоить язык на практике")
        expression("She picked up the child from the floor.", "pick up", "поднять")
        // Retain the longer dictionary idiom where one exists.
        expression("He picked up the phone.", "pick up the phone", "брать трубку")
        expression("She picked up her phone.", "pick up", "снять трубку")
        for (line in listOf("He picked up Japanese coins.", "She picked up a book."))
            assertNull(line, prepared(line).tokens.first { it.text == "picked" }.contextMeaning)
        for (line in listOf("She picked the children, up on the hill.", "He picked the children\nup.",
            "She picked the children up the hill.", "He picked a route up the mountain."))
            assertFalse(line, prepared(line).tokens.any { it.phraseLemma == "pick up" })
    }

    @Test fun nounAndDeterminerKeepIndependentCards() {
        val line = "He picked the children up."
        val tokens = prepared(line).tokens
        for (word in listOf("the", "children")) {
            val i = tokens.indexOfFirst { it.text == word }
            assertNull(tokens[i].phraseLemma)
            assertNull(engine.phraseAt(tokens, line, i))
            assertNotEquals("pick up", engine.cardAnalyses(tokens, line, i, i).first().entry.lemma)
        }
    }

    @Test fun putOffAndOtherFramesRetainDistinctSenses() {
        for (line in listOf("They put off the picnic until Sunday.", "They have put it off by two hours.",
            "The council decided to put off the May vote for a month.",
            "She put the meeting off for a week."))
            expression(line, "put off", "отложить, перенести на более поздний срок")
        expression("The smell put me off.", "put off", "оттолкнуть, отбить желание")
        expression("They called the meeting off.", "call off", "отменить")
        expression("He turned down the offer.", "turn down", "отклонить")
        expression("Ella turned down a job in London.", "turn down", "отказаться от работы")
        expression("He turned the volume down.", "turn down", "убавить громкость")
        expression("The plane took off.", "take off", "взлететь")
        assertNotEquals("взлететь", prepared("She took off her hat.").tokens.first { it.text == "took" }.contextMeaning)
    }

    @Test fun ordinaryComeWinsEvenInThePerfect() {
        for (line in listOf("I have come from Prague.", "Please come tomorrow.", "They will come soon.")) {
            val verb = prepared(line).tokens.first { it.text == "come" }
            assertEquals(line, "come/verb", verb.pinyin)
            assertEquals(line, "come", entry(line, "come").lemma)
            assertTrue(line, engine.glossShort(verb).orEmpty().contains("приход"))
        }
        assertEquals("come", engine.lemma("come"))
        assertTrue(engine.dictionary.analyses("cum").any { it.entry.word == "cum" })
    }

    @Test fun separatedExpressionsUseAttestedLemmasAtBothEnds() {
        for ((text,key) in listOf("She turned it off." to "turn off", "He picked it up." to "pick up",
            "We called it off." to "call off", "They took it away." to "take away", "Do not give me up." to "give up")) {
            val p=prepared(text)
            val head=p.tokens.indexOfFirst { it.pinyin==key };assertTrue(text,head>=0)
            val range=engine.phraseAt(p.tokens,text,head)!!
            assertEquals(key,engine.phraseKey(p.tokens,text,range.first,range.last))
            for (index in listOf(head,range.last)) assertEquals(text,key,engine.cardAnalyses(p.tokens,text,index,index).first().entry.lemma)
            assertEquals(key,engine.cardAnalyses(p.tokens,text,range.first,range.last).first().entry.lemma)
        }
    }
    @Test fun objectRetainsItsOwnCardAndHint() {
        val text="She turned it off.";val p=prepared(text);val i=p.tokens.indexOfFirst { it.text=="it" }
        assertNotEquals(IN_PHRASE,p.tokens[i].pinyin)
        assertNull(engine.phraseAt(p.tokens,text,i))
        assertEquals("it",engine.cardAnalyses(p.tokens,text,i,i).first().entry.lemma)
        assertNotNull(engine.glossShort(p.tokens[i]))
    }
    @Test fun particleHasNoDuplicateHintAndRetainsExpressionCard() {
        val text="She turned it off.";val p=prepared(text);val i=p.tokens.indexOfFirst { it.text=="off" }
        assertNull(engine.glossShort(p.tokens[i]))
        val entry = engine.cardAnalyses(p.tokens,text,i,i).first().entry
        assertEquals("turn off",engine.cardLemma(engine.cardAnalyses(p.tokens,text,i,i)))
        assertTrue(engine.cardTranslation("off",entry.key)!!.startsWith(engine.senses(entry).first()))
    }
    @Test fun prepositionalComplementsAndBodyTurnsAreNotSeparableFrames() {
        for (text in listOf("Look after him.","Look him in the eye.","She turned her back.","He put it on the table.","He turned it in his hands.")) {
            val p=prepared(text)
            assertTrue(text,p.tokens.none { it.pinyin in setOf("look in","turn back","put on","turn in") })
        }
    }
    @Test fun longerConstructionsAreNotTruncatedToAnUnrelatedTwoWordMeaning() {
        for ((text, key) in listOf("He gave them up to the guards." to "give up",
            "She put it down to luck." to "put down", "He took it out on me." to "take out")) {
            assertTrue(text,prepared(text).tokens.none { it.pinyin == key })
        }
    }
    @Test fun gapsNeverCrossPunctuationOrNewlines() {
        for (text in listOf("Turn it, off we go.","Turn it\noff.","Pick him — up there.")) {
            val p=prepared(text)
            assertTrue(text,p.tokens.none { it.pinyin in setOf("turn off","pick up") })
        }
    }
    @Test fun neighbouringExpressionsAndAdjacentExpressionsBothSurvive() {
        val text="Turn it off and pick it up, then look up the word.";val p=prepared(text)
        for (key in listOf("turn off","pick up","look up")) assertTrue(key,p.tokens.any { it.pinyin==key })
    }
    @Test fun dictionarySenseLabelsSelectMilitaryUnitsWithEvidence() {
        val e=entry("The captain ordered his company forward.","company")
        assertTrue(e.contextMeaning.orEmpty().contains("рота"))
        assertTrue(engine.senses(e).first().contains("рота"))
        assertTrue(e.source.orEmpty().contains("Викисловарь"))
    }
    @Test fun militaryWordsDoNotOverrideBusinessOrOrdinaryGroups() {
        assertNull(entry("The captain owned a company.","company").contextMeaning)
        assertNull(entry("The company sold rifles to the army.","company").contextMeaning)
        assertNull(entry("We enjoyed the company of our guests.","company").contextMeaning)
        assertNull(entry("A company waited near the soldier.","company").contextMeaning)
    }
    @Test fun numericalMeasurementsDifferFromBodyParts() {
        assertTrue(engine.senses(entry("The wall was twenty feet high.","feet")).first().contains("фут"))
        assertTrue(engine.senses(entry("The roof was 20 feet above us.","feet")).first().contains("фут"))
        assertNull(entry("His two feet were cold.","feet").contextMeaning)
        assertNull(entry("He had two feet below the blanket.","feet").contextMeaning)
    }
    @Test fun weaponsDifferFromEmbraces() {
        assertTrue(engine.senses(entry("The soldiers laid down their arms.","arms")).first().contains("оруж"))
        assertNull(entry("He held the child in his arms.","arms").contextMeaning)
    }
    @Test fun riverEdgesUseTheirLabelWithoutChangingFinancialBanks() {
        assertTrue(engine.senses(entry("They reached the bank of the river.","bank")).first().contains("берег"))
        assertNull(entry("The bank lent money near the river.","bank").contextMeaning)
    }
    @Test fun opposedContextsDoNotContaminateDictionaryCaches() {
        repeat(3) {
            assertTrue(engine.senses(entry("The wall was ten feet high.","feet")).first().contains("фут"))
            assertNull(entry("Her feet were cold.","feet").contextMeaning)
            assertEquals("анат. ступня, стопа, нога в значении «ступня»",engine.dictionary.analyses("foot").first { it.entry.pos=="noun" }.entry.russian.first())
        }
    }
    @Test fun evidenceCannotInventRussianOrChooseCompetingLabels() {
        assertNull(EnSenseEvidence.select(listOf(EnTranslation("unit of measure",emptyList())),"feet",listOf("ten","feet","high"),listOf("ten","foot","high"),1,true))
        assertNull(EnSenseEvidence.select(listOf(EnTranslation("unit of measure",listOf("a")),EnTranslation("unit of length",listOf("b"))),"feet",listOf("ten","feet","high"),listOf("ten","foot","high"),1,true))
    }
}
