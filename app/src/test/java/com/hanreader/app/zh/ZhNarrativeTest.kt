package com.hanreader.app.zh

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Local context with real token boundaries, independently of any AI or user dictionary. */
class ZhNarrativeTest {
    companion object {
        private val dir = File("src/main/assets/zh")
        private val segmenter = ZhSegmenter(ZhDictionary.map(File(dir, "lexicon.bin")))
        private val rules = ZhRules.load(File(dir, "context.tsv"))
    }

    private fun expect(text: String, word: String, pinyin: String, meaning: String? = null) {
        val tokens = segmenter.segment(text)
        val i = tokens.indices.single { tokens[it].text == word }
        val reading = rules.reading(word, tokens.getOrNull(i - 1)?.text, tokens.getOrNull(i + 1)?.text, tokens, i)
        assertEquals(text, pinyin, reading?.ifBlank { null } ?: tokens[i].entry?.pinyin)
        assertEquals(text, meaning, rules.meaning(tokens, i))
    }

    @Test fun movementAndAppearance() {
        expect("这周很忙。", "周", "zhōu", "неделя")
        expect("他弓起背走路。", "背", "bèi")
        expect("他背起书包。", "背", "bēi")
        expect("单薄的衣衫。", "单薄", "dān bó", "тонкий")
        expect("他的身体很单薄。", "单薄", "dān bó")
        expect("他重又坐下。", "重", "chóng", "снова")
        expect("箱子很重。", "重", "zhòng")
        expect("他左摇右扭地听完。", "地", "de")
    }

    @Test fun voicesAndTitles() {
        expect("他应了一声。", "应", "yìng", "откликнуться")
        expect("你应努力工作。", "应", "yīng")
        expect("他冷喝一句。", "喝", "hè", "крикнуть")
        expect("他喝了一口水。", "喝", "hē")
        expect("冲岳军道：“好！”", "冲", "chòng", "обращаясь к")
        expect("他冲进走道。", "冲", "chōng")
        expect("王总很忙。", "总", "zǒng", "директор")
        expect("他总想退休。", "总", "zǒng")
    }

    @Test fun actionsAndStates() {
        expect("我给他解了围。", "解", "jiě", "выручить")
        expect("他解了题。", "解", "jiě")
        expect("令他大为失望。", "令", "lìng", "вызвать")
        expect("令他回家。", "令", "lìng")
        expect("他数到三。", "数", "shǔ")
        expect("员工多为年轻的白领。", "为", "wéi", "являться")
        expect("请多为学生考虑。", "为", "wèi")
        expect("把闹钟调快。", "调", "tiáo", "перевести часы")
        expect("他调到北京。", "调", "diào")
        expect("他不懂拆弹。", "拆", "chāi", "обезвредить")
        expect("他不懂拆弹。", "弹", "dàn", "бомба")
        expect("他弹钢琴。", "弹", "tán")
    }
}
