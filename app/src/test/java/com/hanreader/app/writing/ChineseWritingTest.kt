package com.hanreader.app.writing

import com.hanreader.app.WordCard
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** What the reader writes in Chinese counts in Japanese, and the Chinese form is named, not only refused. */
class ChineseWritingTest {
    private val signs = File("src/main/assets/cjk/writing.tsv").useLines { ChineseWriting.read(it) }
    private val graph = File("src/main/assets/ja/kanji-components.tsv").useLines { HanziComponents.read(it) }
    private val lexicon = JaSignLexicon(File("src/main/assets/ja/kanji.tsv").useLines { KanjiTable.read(it) })

    private fun medians(sign: String, script: WritingScript): List<List<StrokePoint>> =
        ZipFile(File("src/main/assets/" + script.strokeAsset)).use { zip ->
            val entry = zip.getEntry("characters/${sign.codePointAt(0).toString(16).uppercase()}.json")
            val strokes = zip.getInputStream(entry).bufferedReader().use { JSONObject(it.readText()).getJSONArray("medians") }
            (0 until strokes.length()).map { s ->
                val stroke = strokes.getJSONArray(s)
                (0 until stroke.length()).map { p ->
                    val point = stroke.getJSONArray(p)
                    StrokePoint(point.getDouble(0).toFloat() / 1024f, (900f - point.getDouble(1).toFloat()) / 1024f)
                }
            }
        }

    /** [drawn] by a Chinese hand where the Japanese trainer asks for [sign]. */
    private fun hand(sign: String, drawn: String = signs.getValue(sign).chinese): Pair<HandwritingCheck, ChineseHand?> {
        val ink = medians(drawn, WritingScript.CHINESE)
        val entry = graph[sign]
        val check = WholeHanziMatcher.check(ink, medians(sign, WritingScript.JAPANESE), components = entry?.strokeComponents.orEmpty(),
            walkBendIndex = entry?.walkBendIndex)
        return check to chineseHand(ink, check, signs[sign], medians(signs.getValue(sign).chinese, WritingScript.CHINESE))
    }

    private fun written(vararg known: String, successes: Int = 2) = ChineseWriting(signs, known.associateWith {
        HanziProfile(skills = mapOf(HanziSkill.Memory to HanziSkillProgress(successes, successes, 1L)))
    })

    @Test fun theSameSignIsAcceptedFromAChineseHand() {
        // The dot on top is drawn otherwise, and the Japanese model alone refuses it.
        for (sign in listOf("文", "安", "立", "方", "夜", "店")) {
            val (check, hand) = hand(sign)
            assertFalse(sign, check.passed)
            assertTrue(sign, hand!!.accepted)
        }
        for (sign in listOf("山", "学", "行")) hand(sign).let { (check, hand) -> assertTrue(sign, check.passed); assertNull(hand) }
    }

    @Test fun theChineseFormIsNamed() {
        for (sign in listOf("時", "見", "海", "直", "器", "空")) {
            val (check, hand) = hand(sign)
            assertFalse(sign, check.passed)
            assertFalse(sign, hand!!.accepted)
        }
        assertEquals("Это китайский знак 时. В японском пишут 時.", signs.getValue("時").wrongForm())
        assertTrue(signs.getValue("海").wrongForm().startsWith("Так пишут в китайском. Внутри 毎"))
        // Any other mistake stays what it was.
        assertNull(hand("文", "大").second)
        assertNull(hand("安", "女").second)
    }

    /** Leniency to a Chinese hand must not let another sign through: 日 for 目, 大 for 犬. */
    @Test fun aLookalikeIsNotAccepted() {
        val wrong = ArrayList<String>()
        for (group in japaneseContrasts + hanziContrasts) for (asked in group.signs) for (drawn in group.signs) {
            if (asked == drawn || signs[asked]?.same != true || graph[asked] == null) continue
            val ink = runCatching { medians(drawn, WritingScript.CHINESE) }.getOrNull() ?: continue
            val model = medians(asked, WritingScript.JAPANESE)
            val check = WholeHanziMatcher.check(ink, model, components = graph[asked]!!.strokeComponents)
            if (check.passed) continue // The Japanese model took it before as well, see writingConfusion.
            val own = medians(asked, WritingScript.CHINESE)
            val hand = chineseHand(ink, check, signs[asked], own)?.takeIf { it.accepted } ?: continue
            // The screen asks this next.
            if (WholeHanziMatcher.closerAlternative(ink, hand.check, listOf(HanziCharacterData(drawn, emptyList(), ink))) == null)
                wrong += "$drawn for $asked"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The whole list: a sign called the same is taken by the trainer from a Chinese hand. */
    @Test fun everySameSignIsTaken() {
        val refused = signs.values.filter { it.same }.filter { s -> hand(s.sign).let { (check, hand) -> !check.passed && hand?.accepted != true } }
        assertEquals(emptyList<String>(), refused.map { it.sign })
    }

    @Test fun everyDifferenceIsExplained() {
        assertTrue(signs.size > 3000)
        for (s in signs.values) {
            assertTrue(s.sign, s.pinyin.isNotBlank() && s.strokes > 0 && s.chineseStrokes > 0)
            if (s.chinese == s.sign && s.strokes != s.chineseStrokes) assertTrue(s.sign, s.note.isNotEmpty())
            if (s.chinese != s.sign) assertEquals(s.sign, "", s.note)
        }
        assertEquals("cháng", signs.getValue("長").pinyin)
        assertEquals("xíng", signs.getValue("行").pinyin)
    }

    @Test fun whatIsWrittenInChineseIsOnlyChecked() {
        val link = written("学", "时", "海", "山")
        assertTrue(link.transfers("学"))
        for (sign in listOf("時", "海")) { assertTrue(link.written(sign)); assertFalse(sign, link.transfers(sign)) }
        assertFalse(link.transfers("木"))
        assertFalse(written("学", successes = 1).transfers("学"))
        assertEquals(listOf("山", "学"), link.ready(listOf("山"), { false }) { lexicon.kanji[it]?.level })
        assertEquals(listOf("学"), link.ready(listOf("山"), { it == "山" }) { lexicon.kanji[it]?.level })

        val card = WordCard(id = 1, language = "ja-JP", word = "学生", reading = "がくせい", translation = "студент", example = "", exampleTranslation = "",
            introducedAt = 1L)
        fun types(link: ChineseWriting?) = HanziDrills(graph, setOf("学", "生"), script = WritingScript.JAPANESE,
            transfers = { link?.transfers(it) == true }).writingSession(listOf(card), emptyMap(), listOf(card), 10L)
            .filter { it.subject == "学" && it.type == HanziDrillType.Study }.size
        assertEquals(1, types(null))
        assertEquals(0, types(link))
        // A miss in Japanese brings the lesson back: the profile is no longer new.
        val missed = HanziProfile().record(HanziSkill.Memory, HandwritingIssue.Recall, null, null, 5L)
        val again = HanziDrills(graph, setOf("学", "生"), script = WritingScript.JAPANESE, transfers = link::transfers)
            .writingSession(listOf(card), mapOf("学" to missed), listOf(card), 10L)
        assertTrue(again.any { it.subject == "学" && it.type == HanziDrillType.Study })
    }

    @Test fun aFreshSignOfTheDailyRoundIsCheckedAtOnce() {
        val profiles = mapOf("学" to HanziProfile(goal = HanziGoal.Write))
        fun daily(link: ChineseWriting?) = HanziDrills(graph, setOf("学"), script = WritingScript.JAPANESE,
            transfers = { link?.transfers(it) == true }).daily(profiles, emptyList(), 10L).filter { it.subject == "学" }.map { it.type }
        assertEquals(HanziDrillType.Study, daily(null).first())
        assertFalse(HanziDrillType.Study in daily(written("学")))
        assertTrue(HanziDrillType.Memory in daily(written("学")))
    }

    @Test fun theClueSaysWhatDiffers() {
        val drills = formDrills(FormRow("N4", listOf("海" to "海", "時" to "时")), { "" }) { signs.getValue(it).note }
        assertEquals("Внутри 毎 одна черта сверху вниз, в китайском 每 две точки", drills.first().clue)
        assertEquals("кит. 时", drills[1].clue)
    }
}
