package com.hanreader.app.writing

import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WritingAlternativesTest {
    private val chinese = WritingScript.CHINESE
    private val graph = File("src/main/assets/hanzi/components.tsv").useLines { HanziComponents.read(it) }
    private val samples = mutableMapOf<String, HanziCharacterData>()

    private fun model(sign: String): HanziCharacterData = samples.getOrPut(sign) {
        ZipFile("src/main/assets/hanzi/hanzi-strokes.zip").use { zip ->
            val entry = zip.getEntry("characters/${sign.codePointAt(0).toString(16).uppercase()}.json")
            val lines = JSONObject(zip.getInputStream(entry).bufferedReader().use { it.readText() }).getJSONArray("medians")
            HanziCharacterData(sign, emptyList(), (0 until lines.length()).map { i ->
                val stroke = lines.getJSONArray(i)
                (0 until stroke.length()).map { j ->
                    val point = stroke.getJSONArray(j)
                    StrokePoint(point.getInt(0) / 1024f, (900 - point.getInt(1)) / 1024f)
                }
            })
        }
    }

    @Test fun sameWrongAnswersAreDetectedInMemoryAndEachDictationMode() {
        // Each pair is written sign followed by expected sign. The different-count cases
        // should still point to the actual sign rather than just reporting a missing stroke.
        val substitutions = listOf("未末", "末未", "土士", "士土", "日曰", "曰日", "人入", "入人", "千干", "干千",
            "木本", "大太", "天夫", "夫天", "己已", "已己", "口囗", "刀力", "力刀", "王玉", "牛午", "午牛")
        val types = listOf(HanziDrillType.Memory, HanziDrillType.WordAudio,
            HanziDrillType.ContextAudio, HanziDrillType.SentenceAudio)
        for (pair in substitutions) {
            val written = pair.take(1)
            val expected = pair.takeLast(1)
            val target = model(expected)
            val components = graph[expected]?.strokeComponents.orEmpty()
            for (type in types) {
                val task = HanziDrill(type, expected)
                val alternatives = writingAlternatives(task, expected, chinese, graph, emptySet()).map(::model)
                val ink = model(written).medians
                val wrong = WholeHanziMatcher.check(ink, target.medians, components = components)
                assertEquals("$written → $expected, $type", written, writingConfusion(target, ink, wrong, alternatives, chinese))

                val correct = target.medians.map { line -> line.map { p -> StrokePoint(.85f * p.x + .07f, .85f * p.y + .03f) } }
                val accepted = WholeHanziMatcher.check(correct, target.medians, components = components)
                assertTrue("$expected, $type", accepted.passed)
                assertNull("$expected, $type", writingConfusion(target, correct, accepted, alternatives, chinese))
            }
        }
    }

    @Test fun aSlightOvershootDoesNotByItselfPenalizeARecognizableSign() {
        val alternative = model("天")
        val target = model("夫")
        // Extend the falling stroke just above the upper bar, keeping the spacing of 天.
        val ink = alternative.medians.mapIndexed { index, stroke ->
            if (index == 2) stroke.map { it.copy(y = it.y - .06f * (1f - it.y) / (1f - stroke.first().y)) }
            else stroke
        }
        val score = WholeHanziMatcher.check(ink, target.medians)
        assertTrue(score.passed)
        assertEquals("天", WholeHanziMatcher.closerAlternative(ink, score, listOf(alternative)))
        assertNull(writingConfusion(target, ink, score, listOf(alternative), chinese))
    }

    @Test fun comparisonKeepsAllRelevantPairsWithoutGradingPartsAsWholeSigns() {
        val drill = HanziDrill(HanziDrillType.Contrast, "天", contrast = HanziContrast(listOf("天", "夭")))
        val candidates = writingAlternatives(drill, "天", chinese, graph, setOf("人"))
        assertEquals(listOf("夭", "夫"), candidates.take(2))
        assertFalse("天" in candidates)
        assertTrue(candidates.size <= 14)
        assertEquals(candidates.distinct(), candidates)
        val part = HanziDrill(HanziDrillType.MissingPart, "过", part = 0)
        assertTrue(writingAlternatives(part, "过", chinese, graph, emptySet()).isEmpty())
        val audio = HanziDrill(HanziDrillType.WordAudio, "未")
        assertTrue(writingAlternatives(audio, "未", WritingScript.JAPANESE, graph, emptySet()).isEmpty())
    }
}
