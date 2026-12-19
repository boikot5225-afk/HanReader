package com.hanreader.app

import android.app.Application
import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRestoreSafetyTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = LexiconDatabase.get(app)
    private val prefs = app.getSharedPreferences("cloud48", 0)
    private val card = WordCard(1, "en-US", "book", "bʊk", "книга", "My book.", "")
    private val examples = listOf(
        CardExample(7, card.id, "My book.", ""),
        CardExample(12, card.id, "Her book.", "")
    )

    @Before @After fun clear() = runBlocking(Dispatchers.IO) {
        db.cardDao().deleteAllCards()
        prefs.edit().clear().commit()
        app.getSystemService(JobScheduler::class.java).cancelAll()
    }

    private fun staged(): Backup {
        val dir = File(app.cacheDir, "restore/" + UUID.randomUUID())
        check(dir.mkdirs())
        File(dir, "book.txt").writeText("Test")
        return Backup(1, listOf(card), examples, emptyList(), stagingDir = dir)
    }

    @Test fun cancelAndLateReadCleanUpButHandOffSurvivesScreenClosure() {
        val removed = mutableListOf<File>()
        val owner = PendingRestore { backup ->
            val dir = checkNotNull(backup.stagingDir)
            removed.add(dir)
            check(dir.deleteRecursively())
        }
        val cancel = staged()
        owner.receive(cancel)
        owner.cancel()
        owner.cancel()
        assertFalse(cancel.stagingDir!!.exists())

        val handedOff = staged()
        owner.receive(handedOff)
        assertSame(handedOff, owner.take())
        owner.close()
        assertTrue(handedOff.stagingDir!!.resolve("book.txt").isFile)
        handedOff.stagingDir!!.deleteRecursively()

        val late = staged()
        owner.receive(late)
        assertFalse(late.stagingDir!!.exists())
        assertEquals(listOf(cancel.stagingDir, late.stagingDir), removed)
    }

    @Test fun failingBeforeApplyStillDisposesTemporaryBooks() = runBlocking(Dispatchers.IO) {
        db.cardDao().replaceAll(listOf(card), examples)
        val invalid = staged().copy(cards = emptyList(), appearanceJson = """{"unexpected":1}""")
        assertTrue(runCatching { restoreUserBackup(app, invalid) }.isFailure)
        assertFalse(invalid.stagingDir!!.exists())
        assertEquals(examples, db.cardDao().allExamples())
    }

    @Test fun archivedExampleIdsSurviveReplacingAnExistingDatabaseAndReexport() = runBlocking(Dispatchers.IO) {
        val rated = card.copy(practiceResults = SkillPractice.rate("", WordPracticeSkill.Cloze,
            RecallGrade.AGAIN, 0, 400, examples.last().id))
        val data = Backup(1, listOf(rated), examples, emptyList())
        val old = examples.last().copy(example = "Unrelated example.")
        db.cardDao().replaceAll(listOf(card), listOf(old, old.copy(id = 97, example = "Later example.")))
        val imported = BackupFormat.decode(BackupFormat.encode(data))
        restoreUserBackup(app, imported)
        val roundTrip = BackupFormat.decode(BackupFormat.encode(snapshot(app, 42)))
        assertEquals(examples, roundTrip.examples)
        val answer = CardHistory.read(roundTrip.cards.single().practiceResults).single()
        assertEquals("Her book.", roundTrip.examples.single { it.id == answer.exampleId }.example)
        assertEquals(RecallGrade.AGAIN, answer.grade)
    }

    @Test fun importingLocalFileDisablesBothAutomaticDirectionsBeforeNextJob() = runBlocking(Dispatchers.IO) {
        val client = CloudSync(app, "test-device", "http://127.0.0.1:1") { error("unexpected network use") }
        client.record(8)
        client.schedule(true, twoWay = true)
        assertTrue(client.automatic)
        val local = staged()
        restoreUserBackup(app, local)
        assertFalse(local.stagingDir!!.exists())
        assertFalse(client.automatic)
        assertFalse(prefs.getBoolean("twoWay", false))
        assertNull(app.getSystemService(JobScheduler::class.java).getPendingJob(48001))
        client.synchronize()
        assertEquals(8L, client.revision)
    }
}
