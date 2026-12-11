package com.hanreader.app.diary

import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.AiReply
import com.hanreader.app.epub.BookFiles
import com.hanreader.app.epub.EpubBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiaryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyTargetedCorrectionsChangeTheReadingVersion() {
        val original = "I goes home. I goes out."
        val result = DiaryAi.review(reply("""
            {"corrections":[{"quote":"I goes","occurrence":2,"replacement":"I go","explanation":"После I нужна форма go."}],
             "style":["Второе предложение можно уточнить."],
             "words":[{"text":"go out","reading":"","meaning":"выходить"},{"text":"yesterday","reading":"","meaning":"вчера"}]}
        """), original)
        val corrected = result.render()
        assertEquals("I goes home. I go out.", corrected.text)
        assertEquals("I go", corrected.text.substring(corrected.highlights.single()))
        assertEquals(listOf("go out"), result.words.map { it.text })
        assertEquals(listOf("Второе предложение можно уточнить."), result.style)
    }

    @Test fun rejectsAmbiguousOrOverlappingCorrections() {
        val original = "ここに行く。ここに座る。"
        val ambiguous = """{"quote":"ここ","replacement":"そこ","explanation":"Смысл."}"""
        assertThrows(AiFailure::class.java) {
            DiaryAi.review(reply("""{"corrections":[$ambiguous],"style":[],"words":[]}"""), original)
        }
        assertThrows(AiFailure::class.java) {
            DiaryAi.review(reply("""{"corrections":[
                {"quote":"ここに行く","replacement":"そこに行く","explanation":"Смысл."},
                {"quote":"に行く","replacement":"へ行く","explanation":"Частица."}
            ], "style":[],"words":[]}"""), original)
        }
    }

    @Test fun diaryArchivePreservesDraftHistoryAndTheCorrectedTextOpensInTheReader() {
        val original = "我昨天去店。${'\n'}我买了一个苹果。"
        val translation = DiaryAi.translation(reply("""
            {"text":"我去了商店","reading":"wǒ qù le shāngdiàn","explanation":"了 показывает завершённое действие.","alternatives":["我去过商店"]}
        """), "Я сходил в магазин")
        val review = DiaryAi.review(reply("""
            {"corrections":[{"quote":"去店","replacement":"去了商店","explanation":"Уточняем место и завершённость."}],
             "style":[],"words":[{"text":"商店","reading":"shāngdiàn","meaning":"магазин"}]}
        """), original)
        val entry = DiaryEntry("zh-CN", title = "Запись & слова", original = original, query = translation.source,
            translations = listOf(translation), review = review)
        val file = File(folder.root, entry.fileName)
        entry.write(file)
        assertEquals(entry, DiaryEntry.read(file))
        BookFiles.open(file).use { book ->
            assertEquals(entry.displayTitle, book.title)
            assertEquals(listOf("我昨天去了商店。", "我买了一个苹果。"), book.blocks(0).filterIsInstance<EpubBlock.Text>().map { it.text })
        }

        val changed = entry.copy(original = "我今天在家。")
        changed.write(file)
        val restored = DiaryEntry.read(file)
        assertNull(restored.currentReview)
        assertEquals(changed.original, restored.readingText)
        assertEquals(review, restored.review)
        assertEquals(original, restored.review?.source)
        assertEquals("我昨天去了商店。\n我买了一个苹果。", restored.review?.render()?.text)
        assertFalse(restored.isEmpty)
    }

    @Test fun nativeLanguageIsSentForBothRequestsAndPreservedInTheArchive() {
        val nativeLanguage = DiaryLanguage.SPANISH
        val source = "Hoy descanso."
        val original = "I rests today."
        val payload = DiaryAi.payload(DiaryAi.TRANSLATE, "en-US", nativeLanguage, source)
        assertEquals("en-US", payload.getString("language"))
        assertEquals("es", payload.getString("native_language"))
        val checked = DiaryAi.payload(DiaryAi.REVIEW, "en-US", nativeLanguage, original)
        assertEquals("es", checked.getString("native_language"))

        val translation = DiaryAi.translation(reply("""
            {"text":"I rest today.","reading":"","explanation":"Un hábito en presente.","alternatives":[]}
        """), source, nativeLanguage)
        val review = DiaryAi.review(reply("""
            {"corrections":[{"quote":"I rests","replacement":"I rest","explanation":"Con I, el verbo va sin -s."}],
             "style":[],"words":[]}
        """), original, nativeLanguage)
        val entry = DiaryEntry("en-US", original = original, translations = listOf(translation), review = review,
            nativeLanguage = nativeLanguage)
        val file = File(folder.root, entry.fileName)
        entry.write(file)
        assertEquals(entry, DiaryEntry.read(file))
        assertEquals("I rest today.", DiaryEntry.read(file).readingText)
    }

    @Test fun naturalVersionDoesNotReplaceMinimalCorrectionsInTheReader() {
        val source = "I buyed bread."
        val review = DiaryAi.review(reply("""
            {"corrections":[{"quote":"buyed","replacement":"bought","explanation":"Неправильный глагол.","kind":"VERB_FORMS"}],
             "style":["Можно уточнить, что это была буханка."],"words":[]}
        """), source)
        val natural = DiaryAi.natural(reply("""{"text":"I picked up some bread."}"""))
        val entry = DiaryEntry("en-US", original = source).withReview(review.copy(naturalText = natural))
        val file = File(folder.root, entry.fileName)
        entry.write(file)
        val saved = DiaryEntry.read(file)
        assertEquals(natural, saved.review?.naturalText)
        assertEquals("I bought bread.", saved.readingText)
        assertEquals(DiaryMistakeSample("buyed", "bought"), saved.mistakes[DiaryMistakeKind.VERB_FORMS])
        BookFiles.open(file).use { book ->
            assertEquals("I bought bread.", book.blocks(0).filterIsInstance<EpubBlock.Text>().single().text)
        }
    }

    @Test fun writingHintsSurviveReloadAndOmitCompleteTranslations() {
        val source = "В целом я устал"
        val translation = DiaryAi.translation(reply("""
            {"text":"总的来说，我累了。","reading":"","explanation":"Усталость.","alternatives":["总体而言，我累了。"],
             "is_sentence":true,"hints":[
                {"text":"总的来说","reading":"zǒng de lái shuō","meaning":"в целом"},
                {"text":"总的来说我累了","meaning":"В целом я устал"},
                {"text":"总体而言，我累了","meaning":"В целом я устал"},
                {"text":"我……","meaning":"я…"}
             ]}
        """), source)
        assertTrue(translation.isSentence)
        assertEquals(listOf("总的来说", "我……"), translation.hints.map { it.text })
        val entry = DiaryEntry("zh-CN", query = source, translations = listOf(translation))
        val file = File(folder.root, entry.fileName)
        entry.write(file)
        assertEquals(translation, DiaryEntry.read(file).translations.single())
    }

    @Test fun mistakeTrendsCountEntriesAndKeepEvidenceAfterRecheckingCorrectedText() {
        val first = DiaryReview("in Sunday and in Monday", listOf(
            DiaryCorrection(0, 2, "on", "День недели.", DiaryMistakeKind.PREPOSITIONS),
            DiaryCorrection(14, 16, "on", "День недели.", DiaryMistakeKind.PREPOSITIONS)), emptyList(), emptyList())
        val entry = DiaryEntry("en-US", original = first.source).withReview(first).withReview(first)
        val fixedText = entry.readingText
        val edited = entry.copy(original = fixedText).withReview(DiaryReview(fixedText, emptyList(), emptyList(), emptyList()))
        val file = File(folder.root, edited.fileName)
        edited.write(file)
        val restored = DiaryEntry.read(file)
        assertTrue(diaryMistakeTrends(listOf(restored, restored)).isEmpty())

        val second = DiaryReview("at Tuesday", listOf(
            DiaryCorrection(0, 2, "on", "День недели.", DiaryMistakeKind.PREPOSITIONS)), emptyList(), emptyList())
        val other = DiaryEntry("en-US", original = second.source).withReview(second)
        assertEquals(listOf(DiaryMistakeTrend(DiaryMistakeKind.PREPOSITIONS, 2, DiaryMistakeSample("at", "on"))),
            diaryMistakeTrends(listOf(other, restored)))
    }

    private fun reply(json: String) = AiReply(json.trimIndent(), null, true)
}
