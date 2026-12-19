package com.hanreader.app.zh

import com.hanreader.app.ai.AiContext
import com.hanreader.app.reader.*
import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Original synthetic examples; no complete book or quoted prose is required by CI. */
class ZhContextRegressionTest {
    @Test fun surnameDoesNotChangeTheSeason() {
        for (s in listOf("夏家的孩子来了。", "他是夏三爷。", "夏先生在家。")) {
            assertEquals(s, "Ся (фамилия)", sense(token(s, "夏")))
        }
        assertEquals("начало лета", sense(token("夏初天气暖和。", "夏初")))
        assertEquals("лето", sense(token("我爱夏，也爱冬。", "夏")))
    }

    @Test fun publishNeedsACompleteWordAndRespectsManualSplits() {
        val s = "他在会上公表了。"
        val t = token(s, "公表")
        assertEquals("обнародовать", sense(t))
        assertEquals("gōngbiǎo", t.pinyin)
        assertEquals(t.text, s.substring(t.start, t.end))
        assertFalse(engine.chapter(listOf(s), TextOptions(blocked = setOf("公表")))(s).tokens.any { it.text == "公表" })
        assertFalse(engine.chapter(listOf("外公表示同意。"), TextOptions())("外公表示同意。").tokens.any { it.text == "公表" })
        assertEquals("выражать", sense(token("他向大家表敬意。", "表")))
        assertEquals("выражать", sense(token("她向老师表由衷的谢意。", "表")))
        assertNull(token("我看了一下表。", "表").contextMeaning)
    }

    @Test fun drivingNeedsAVehicleOrAnExplicitDriverInTheSameClause() {
        assertEquals("вести машину", engine.glossShort(token("周末我开车去郊外。", "开车")))
        for (text in listOf("我父亲以前开公共汽车。", "回家的路上，小张坐在后面，车是小王开的。", "车是他开的。")) {
            val drive = token(text, "开")
            assertEquals(text, "kāi", drive.pinyin)
            assertEquals(text, "водить", engine.glossShort(drive))
            assertEquals(text, "водить", sense(drive))
        }
        for (text in listOf("他在上海开了一家餐厅。", "车门是他开的。", "车是我的。门是他开的。")) {
            assertEquals(text, "открывать", engine.glossShort(token(text, "开")))
        }
    }

    @Test fun establishmentClassifierLeavesFamilyAlone() {
        for (text in listOf("他们打算在河边开一家书店。", "他在上海开了一家餐厅。")) {
            assertEquals(text, "одно (о заведении)", sense(token(text, "一家")))
        }
        assertNull(token("我们一家在家吃饭。", "一家").contextMeaning)
    }

    @Test fun plansAndEventTimeDoNotChangeTheDefaultVerbOrLocation() {
        assertEquals("планы", sense(token("你有什么打算？", "打算")))
        for (text in listOf("我打算明年去北京。", "他们打算在河边开一家书店。", "她打算毕业后去医院工作。")) {
            assertEquals(text, "планировать", engine.glossShort(token(text, "打算")))
        }
        for (text in listOf("她打算毕业后去医院工作。", "最后一位客人离开后，店主才关门。")) {
            assertEquals(text, "после", sense(token(text, "后")))
        }
        assertNull(token("他站在树后。", "后").contextMeaning)
    }

    @Test fun pastExperienceAndSecurityScreeningUseDifferentGuo() {
        val seen = token("我见过这位保安。", "过")
        assertEquals("guo", seen.pinyin)
        assertEquals("частица опыта · доводилось", sense(seen))
        val bags = "所有箱包都要过安检。"
        assertEquals("нужно", sense(token(bags, "要")))
        assertEquals("guò", token(bags, "过").pinyin)
        assertEquals("пройти", sense(token(bags, "过")))
        assertEquals("досмотр", sense(token(bags, "安检")))
        assertEquals("guo", token("你见过安检员吗？", "过").pinyin)
    }

    @Test fun raindropsAndTimeRemainDistinct() {
        assertEquals("несколько капель", sense(token("几点冷雨落在窗上。", "几点")))
        assertEquals("который час", sense(token("现在几点了？", "几点")))
        assertNull(token("明天几点下雨？", "几点").contextMeaning)
    }

    @Test fun disparagingPassengerLabelRequiresBothCuesInOneClause() {
        assertEquals("деревенщина (пренебр.)", sense(token("他嘲笑第一次坐地铁的土人。", "土人")))
        assertNull(token("博物馆里有一个小小的土人。", "土人").contextMeaning)
        assertNull(token("第一次坐地铁。那是他捏的土人。", "土人").contextMeaning)
    }

    @Test fun politicalAlignmentsUseTheirOwnDictionaryGlosses() {
        val text = "他们想扶植一个亲西方政府，而库奇马从2000年开始亲俄。另一派亲中。"
        val prepared = engine.chapter(listOf(text), TextOptions())(text)
        val block = ReaderBlock.Text(prepared.text, false, prepared.tokens, shown = prepared.shown)
        val chapter = ChapterContent(0, "Test", listOf(block), 0, text.length)
        val fragment = AiContext.build(7, chapter, 0, "chapter.xhtml", engine, emptyMap(), "ANY", includeMissing = true)!!
        for ((word, expected) in mapOf("亲西方" to "прозападный", "亲俄" to "пророссийский", "亲中" to "прокитайский")) {
            val token = prepared.tokens.single { it.text == word }
            assertEquals(expected, engine.glossShort(token))
            assertTrue(engine.cardTranslation(word).orEmpty().startsWith(expected))
            assertTrue(token.start until token.end in fragment.protected)
            assertFalse(fragment.terms.any { it.start == token.start })
        }
        assertTrue(AiContext.bookTermSpans(block, mapOf("亲西方政府" to "прокитайское правительство", "亲俄" to "прозападный")).isEmpty())
        assertEquals("родной", engine.glossShort("亲"))
    }

    @Test fun writingQuestionUsesAnOdourSenseAndPreservesAnExplicitTranslation() {
        val example = "第二天早上，他发现厨房里有一股难闻的味儿。"
        val card = com.hanreader.app.WordCard(language = "zh-CN", word = "一股", reading = "yī gǔ",
            translation = "связка; пучок", example = example, exampleTranslation = "")
        assertEquals("запах", com.hanreader.app.chineseWritingPrompt(card, example, engine))
        assertEquals("мой перевод", com.hanreader.app.chineseWritingPrompt(card.copy(translation = "мой перевод"), example, engine))
        assertEquals("сила, мощный импульс", com.hanreader.app.chineseWritingPrompt(card, "一股力量涌了上来。", engine))
    }
    @Test fun grammaticalSuoIsNotAPlace() {
        assertTrue(sense(token("乌克兰经济所涉及的问题", "所")).startsWith("частица"))
        assertTrue(sense(token("他所做的事", "所")).startsWith("частица"))
        assertTrue(sense(token("他所说的话", "所说")).contains("сказанное"))
        assertTrue(sense(token("一所学校", "所")).startsWith("счётное"))
        assertEquals("поток тепла", sense(token("一股热流", "一股")))
    }

    companion object {
        val engine: ZhEngine by lazy {
            val dir=File("src/main/assets/zh")
            fun lines(name:String)=File(dir,name).readLines().asSequence()
            ZhRules.current=ZhRules.load(File(dir,"context.tsv"))
            ZhEngine(ZhDictionary.map(File(dir,"lexicon.bin")),0,HskLevels.parse(lines("hsk.tsv")),
                ZhEngine.parseRussian(lines("ru.tsv")),ZhEngine.parseRussian(lines("ru_ai.tsv")),
                ZhEngine.parseNames(lines("names.tsv")),File(dir,"script.tsv").inputStream().use { ZhScript.parse(it) },
                ZhEngine.parseRussianChars(lines("ru_chars.tsv")),ZhEngine.parseMeasures(lines("measure.tsv")))
        }
    }
    private fun token(text:String,word:String):RToken = engine.chapter(listOf(text),TextOptions())(text).tokens.first { it.text==word }
    private fun sense(t:RToken)=engine.russianSenses(t.text,t.pinyin,t.contextMeaning).first()

    @Test fun sensesDoNotPollutePronunciationOrOtherOccurrences() {
        repeat(3) {
            val bank=token("妖精看守着银行的金库。","妖精")
            val forest=token("山里的妖精躲在洞穴里。","妖精")
            assertEquals("гоблин",sense(bank))
            assertEquals("нечистая сила",sense(forest))
            assertEquals(bank.pinyin,forest.pinyin)
            assertFalse(bank.pinyin.contains('#'))
            assertNotEquals(bank.glossKey,forest.glossKey)
            assertEquals("нечистая сила",engine.russianSenses("妖精").first())
        }
    }
    @Test fun senseWindowCrossesACommaButNotASentence() {
        assertEquals("гоблин",sense(token("妖精开着小车，穿过银行来到金库。","妖精")))
        assertEquals("нечистая сила",sense(token("妖精躲在山里。银行很远。","妖精")))
    }
    @Test fun aSelectedSenseAgreesAcrossHintCardAndSave() {
        val t=token("妖精在银行工作。","妖精")
        assertEquals("гоблин",engine.glossShort(t))
        assertEquals("гоблин",sense(t))
        assertTrue(engine.cardTranslation(t.text,t.pinyin,t.contextMeaning)!!.startsWith("гоблин"))
    }
    @Test fun respectableBuildingIsDistinctFromDignity() {
        assertTrue(sense(token("那是一栋非常体面的宅邸。","体面")).contains("респектабельный"))
        assertEquals("достоинство",sense(token("他忘记了体面。","体面")))
    }
    @Test fun spendingAndFlowerKeepTheirOwnMeanings() {
        assertEquals("потратить", sense(token("他花了三天找工作。", "花")))
        assertEquals("цветок", sense(token("她把花放在桌子上。", "花")))
    }
    @Test fun coveringAShiftInSpeechHasItsOwnMeaningAndReading() {
        val shift = token("那车我再给你倒几天班吧啊然后你嘴严实点扣车这事千万别跟丽茹说。", "倒")
        assertEquals("подменить на смене", sense(shift))
        assertEquals("dǎo", shift.pinyin)
        assertEquals("поработать посменно", sense(token("他得倒三个星期班。", "倒")))
        assertNull(token("他倒了一杯水然后上班。", "倒").contextMeaning)
        assertNull(token("他倒在地上。", "倒").contextMeaning)
    }
    @Test fun tellingSomeoneNotToBotherUsesTheActiveSense() {
        val effort = token("别费劲了，门瘪了，从里边推不开，我帮帮你啊。", "费劲")
        assertEquals("стараться зря", engine.glossShort(effort))
        assertEquals("стараться зря", sense(effort))
        assertEquals("требовать усилий", sense(token("打开这扇门很费劲。", "费劲")))
    }
    @Test fun cookingAnEggIsDistinctFromLyingDown() {
        val egg = token("来，吃上食，给你卧了个鸡蛋。", "卧")
        assertEquals("сварить яйцо без скорлупы", engine.glossShort(egg))
        assertEquals("wò", egg.pinyin)
        val lying = token("他卧在床上。", "卧")
        assertNull(lying.contextMeaning)
        assertTrue(sense(lying).contains("лежать"))
    }
    @Test fun pixieAndElfRemainDistinct() {
        assertEquals("пикси",sense(token("洛哈特把小精灵带进教室。","小精灵")))
        assertEquals("эльф",sense(token("树林里的小精灵唱着歌。","小精灵")))
    }
    @Test fun enumerationDoesNotMakeTheAdverbialParticleEarth() {
        val a=token("他慢慢地、轻轻地放下杯子。","地")
        assertEquals("de",a.pinyin)
        assertEquals("dì",token("脚下的地，很硬。","地").pinyin)
    }
    @Test fun magicalEntitiesAndSpellsAreWholeDefinedUnits() {
        for((word,ru) in listOf("家养小精灵" to "эльф","摄魂怪" to "дементор","食死徒" to "Пожиратель",
            "魁地奇" to "квиддич","阿瓦达索命" to "Авада","呼神护卫" to "Патронум","统统石化" to "Тоталус",
            "幻影移形" to "аппарация","厄里斯魔镜" to "Еиналеж","复方汤剂" to "оборотное",
            "阿尼马格斯" to "анимаг","老魔杖" to "Бузинная")) {
            val t=token("他看见了${word}。",word)
            assertEquals(word,t.text)
            assertEquals(word.length,t.syllables.size)
            assertTrue(word,engine.cardTranslation(word).orEmpty().contains(ru,true))
        }
    }
    @Test fun traditionalTextUsesTheSameSenseRulesWithoutMovingOffsets() {
        val text="妖精在銀行的金庫前。"
        val t=token(text,"妖精")
        assertEquals("гоблин",sense(t))
        assertEquals("妖精",text.substring(t.start,t.end))
    }
    @Test fun perReadingMeaningsAlsoApplyToMulticharacterWords() {
        val heavy=token("他重重地坐下。","重重")
        assertTrue(heavy.pinyin,heavy.pinyin.startsWith("zhòng"))
        assertTrue(engine.russianSenses(heavy.text,heavy.pinyin,heavy.contextMeaning).first().contains("тяж"))
    }
    @Test fun aCompoundWithoutItsOwnReadingStillKnowsMusic() {
        val text="音乐声从窗外传来。"
        val tokens=engine.chapter(listOf(text),TextOptions())(text).tokens
        val t=tokens.first { '乐' in it.text }
        assertEquals("yuè",t.syllables[t.text.indexOf('乐')])
    }

    @Test fun ageIsNotPhysicalLength() {
        val older=token("他比我长三岁。","长")
        assertEquals("zhǎng",older.pinyin)
        assertTrue(sense(older).startsWith("старше"))
        assertEquals("cháng",token("桌子长三米。","长").pinyin)
    }
    @Test fun literaryBiographyDoesNotReplaceTheMainNarrativeEverywhere() {
        assertEquals("биография; жизнеописание",sense(token("我要给这位老人做正传。","正传")))
        assertEquals("главная тема романа",sense(token("我们回到小说的正传。","正传")))
    }
    @Test fun dictionaryAliasesResolveWithoutCyclesOrContextCaching() {
        assertEquals(engine.russianSenses("光彩"),engine.russianSenses("光采"))
        val cycle=ZhEngine(engine.dictionary,0,russianAi=mapOf("甲" to "вариант 乙","乙" to "вариант 甲"))
        assertEquals(listOf("вариант 乙"),cycle.russianSenses("甲"))
    }
    @Test fun modalZhideHasTheAttestedFullTone() {
        assertEquals("zhǐdé",token("他只得回家。","只得").pinyin)
    }

}
