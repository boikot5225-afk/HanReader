package com.hanreader.app.media

import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.AiClient
import com.hanreader.app.ai.AiReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaImporterTest {
    @get:Rule val folder = TemporaryFolder()

    private val pieces = listOf(0L to 16_000L, 16_000L to 32_000L, 32_000L to 48_000L)
    private fun job() = MediaJob(folder.newFolder("job")).apply { create(MediaJob.Spec("content://x/1", "Запись", "zh-CN", "。")) }
    private fun recognized(i: Int) = Recognized("第${i}句。", listOf(TimedWord("第${i}句", 0, 400)), 1.0, 0.001)

    @Test fun droppedConnectionIsRetriedAndOnlyTheFailedPieceIsResent() = runBlocking {
        val job = job()
        val sent = ArrayList<Int>()
        val pauses = ArrayList<Long>()
        var failures = 2
        val importer = MediaImporter(ApplicationProvider.getApplicationContext(), sleep = { pauses += it })
        val out = importer.recognize(job, pieces, {}, encode = { byteArrayOf(pieces.indexOf(it).toByte()) }) { audio ->
            sent += audio[0].toInt()
            if (audio[0].toInt() == 1 && failures-- > 0) throw TransientFailure("Нет связи с OpenRouter. Проверь интернет.")
            recognized(audio[0].toInt())
        }
        assertEquals(listOf(0, 1, 1, 1, 2), sent)
        assertEquals(listOf(5_000L, 10_000L), pauses)
        assertEquals(listOf("第0句。", "第1句。", "第2句。"), out.map { it.text })
    }

    @Test fun aStoppedJobContinuesWithoutPayingAgainForSavedPieces() = runBlocking {
        val job = job()
        val importer = MediaImporter(ApplicationProvider.getApplicationContext(), sleep = {})
        // The balance ran out on the second piece: no retry, the first piece stays on disk.
        try {
            importer.recognize(job, pieces, {}, encode = { byteArrayOf(pieces.indexOf(it).toByte()) }) { audio ->
                if (audio[0].toInt() == 1) throw AiFailure("Недостаточно средств на балансе OpenRouter.")
                recognized(audio[0].toInt())
            }
            fail("expected the failure")
        } catch (e: AiFailure) {
            assertTrue(e !is TransientFailure)
        }
        assertEquals(1, job.doneCount(pieces.size))
        // «Продолжить» in a new process: the same folder, a new importer.
        val again = MediaJob(job.dir)
        val sent = ArrayList<Int>()
        val out = MediaImporter(ApplicationProvider.getApplicationContext(), sleep = {})
            .recognize(again, pieces, {}, encode = { byteArrayOf(pieces.indexOf(it).toByte()) }) { audio ->
                sent += audio[0].toInt()
                recognized(audio[0].toInt())
            }
        assertEquals(listOf(1, 2), sent)
        assertEquals(listOf(TimedWord("第0句", 0, 400)), out[0].words)
        assertEquals(0.001, out[0].cost!!, 1e-9)
    }

    @Test fun noInternetStopsWithThePiecesKept() = runBlocking {
        val job = job()
        val importer = MediaImporter(ApplicationProvider.getApplicationContext(), online = { false }, sleep = {})
        try {
            importer.recognize(job, pieces, {}, encode = { byteArrayOf(pieces.indexOf(it).toByte()) }) { audio ->
                if (audio[0].toInt() == 2) throw TransientFailure("OpenRouter не ответил вовремя.")
                recognized(audio[0].toInt())
            }
            fail("expected the failure")
        } catch (e: TransientFailure) {
            assertTrue(e.userMessage.contains("Продолжить"))
        }
        assertEquals(2, job.doneCount(pieces.size))
    }

    @Test fun layoutIsUsedOnlyWhenTheDecodedSoundIsComplete() {
        val job = job()
        val layout = MediaJob.Layout(48_000, 3_000, false, pieces)
        job.saveLayout(layout)
        job.pcm.writeBytes(ByteArray(1000))
        assertNull(job.layout())
        job.pcm.writeBytes(ByteArray(96_000))
        assertEquals(layout, job.layout())
    }

    @Test fun contextCorrectionsAndDialogueBreaksKeepWordTimes() {
        val text = "明天有其中考试。好，我知道了。"
        val words = listOf(TimedWord("明天", 100, 250), TimedWord("其中", 500, 680),
            TimedWord("考试", 680, 880), TimedWord("好", 920, 1000), TimedWord("知道", 1130, 1320))
        val review = MediaTextReview.apply(text, Transcript.align(text, words), """{
            "edits":[{"from":"其中","to":"期中"},{"from":"好","to":"— 好"}],
            "break_before":["好，我知道"]
        }""")
        val paragraphs = Transcript.paragraphsWithTimings(review.text, review.words, "。", review.breaks)
        assertEquals(listOf("明天有期中考试。", "— 好，我知道了。"), paragraphs.map { it.text })
        assertEquals(listOf(100L, 920L), paragraphs.map { it.sentences.single().t0 })
        assertEquals(MediaSpan(3, 5, 500, 680), paragraphs.first().words[1])
        assertEquals(MediaSpan(2, 3, 920, 1000), paragraphs.last().words.first())
    }

    @Test fun ambiguousEditsAndChangesToNumbersLeaveTheSourceIntact() {
        val text = "Yes, yes. Yes, 27."
        val words = Transcript.align(text, listOf(TimedWord("Yes", 0, 100), TimedWord("27", 500, 600)))
        val review = MediaTextReview.apply(text, words, """{
            "edits":[{"from":"Yes","to":"No"},{"from":"27","to":"72"}], "break_before":["Yes"]
        }""")
        assertEquals(text, review.text)
        assertEquals(words, review.words)
        assertTrue(review.breaks.isEmpty())
    }
    private val ja = "。！？!?…\n"
    private val en = ".!?…;\n"

    @Test fun interruptedReviewReusesSavedTextAndCanAlsoBeSkipped() = runBlocking {
        val job = job()
        val spec = requireNotNull(job.spec()).copy(reviewText = true)
        job.create(spec)
        val layout = MediaJob.Layout(48_000, 3_000, false, pieces)
        job.saveLayout(layout)
        job.pcm.writeBytes(ByteArray(96_000))
        val recognized = pieces.indices.map(::recognized)
        recognized.forEachIndexed(job::savePiece)
        val sent = ArrayList<String>()
        val empty = AiReply("""{"edits":[],"break_before":[]}""", null, true)
        val importer = MediaImporter(ApplicationProvider.getApplicationContext(), ai = AiClient { _, model, payload ->
            assertEquals("deepseek-flash", model)
            val text = payload.getString("text")
            sent += text
            if (text == recognized[1].text && sent.size == 2) throw AiFailure("Connection interrupted")
            if (text == recognized[0].text) assertEquals(recognized[1].text, payload.getString("after"))
            empty
        })
        try {
            importer.prepareText(job, spec, layout, recognized, {}) { "key" }
            fail("expected the failure")
        } catch (_: AiFailure) {
            assertEquals(empty.content, job.review(0))
            assertNull(job.review(1))
        }
        val reopened = MediaJob(job.dir)
        assertTrue(reopened.canSkipReview())
        val paragraphs = importer.prepareText(reopened, requireNotNull(reopened.spec()), layout, recognized, {}) { "key" }
        assertEquals(listOf(recognized[0].text, recognized[1].text, recognized[1].text, recognized[2].text), sent)
        assertEquals(listOf(0L, 1000L, 2000L), paragraphs.map { it.words.single().t0 })
        reopened.skipReview()
        assertEquals(recognized.map { it.text }, importer.prepareText(reopened, requireNotNull(reopened.spec()), layout, recognized, {}) {
            error("No DeepSeek key needed to create the original book")
        }.map { it.text })
    }
}
