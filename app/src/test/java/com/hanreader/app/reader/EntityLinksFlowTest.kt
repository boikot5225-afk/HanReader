package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.lang.Languages
import com.hanreader.app.wiki.WikiArticle
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EntityLinksFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db get() = LexiconDatabase.get(app)
    private val previous = Languages.current
    private lateinit var vm: ReaderViewModel
    private fun await(condition: () -> Boolean) { compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); condition() } }
    private fun awaitSharedRecord() {
        await { compose.onAllNodesWithText("Общая запись: 王小明").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun mutate(work: ((Result<Unit>) -> Unit) -> Unit): Result<Unit> {
        var result: Result<Unit>? = null
        work { result = it }; await { result != null }; return result!!
    }
    @Before fun setup() {
        Languages.current = Languages.CHINESE
        runBlocking { withContext(Dispatchers.IO) { db.clearAllTables() } }
        vm = ReaderViewModel(app)
        compose.activity.viewModelStore.put("reader", vm)
        var imported: Result<Long>? = null
        vm.importText("Fixture", "王小明来到郭先生的家，小明请大家帮忙。那个人在家里。") { imported = it }
        await { imported != null }; vm.openBook(imported!!.getOrThrow())
        await { vm.open.value?.let { !it.loading && it.chapter != null && it.entity.analyzedTokens > 0 } == true && vm.analysis.value.isEmpty() }
    }
    @After fun cleanup() { compose.activity.viewModelStore.clear(); Languages.current = previous }
    private fun rows() = runBlocking { db.highlightDao().all().filter { it.bookId == vm.open.value!!.entity.id } }
    private fun create(name: String, note: String): Highlight {
        mutate { done -> vm.linkEntity(name, null, note, done) }.getOrThrow()
        return rows().first { it.text == name }
    }

    @Test fun linkingUsesOneNoteAndWikiSourceAndUndoKeepsBothOriginalRecords() {
        val full = create("王小明", "Основная заметка")
        val short = create("小明", "Старая отдельная заметка")
        mutate { vm.linkEntity("小明", full.id, onDone = it) }.getOrThrow()
        // A note editor may still hold a snapshot from before the alias was added.
        vm.updateHighlight(full.copy(note = "Основная заметка обновлена"))
        await { rows().any { it.id == full.id && it.note == "Основная заметка обновлена" } }
        assertEquals(listOf("小明"), EntityLinks.aliases(rows().first { it.id == full.id }))
        assertEquals(full.id, EntityLinks.root(rows().first { it.id == short.id }, rows())!!.id)
        assertEquals("Старая отдельная заметка", rows().first { it.id == short.id }.note)
        val chapter = vm.open.value!!.chapter!!
        val bi = chapter.blocks.indexOfFirst { it is ReaderBlock.Text }
        val block = chapter.blocks[bi] as ReaderBlock.Text
        val start = block.text.lastIndexOf("小明")
        val target = WikiNoteTarget(full.bookId, chapter.index, chapter.title, bi, start, start + "小明".length,
            "小明", block.text, full.text)
        val article = WikiArticle("zh", 42, "王小明同志", "Описание из Википедии.", 321, 1234, false)
        runBlocking { vm.saveWikipediaNote(target, article, article.extract) }
        val linked = rows().first { it.id == full.id }
        assertTrue(linked.note.startsWith("Основная заметка")); assertTrue(linked.note.contains(article.revisionUrl))
        assertFalse(rows().first { it.id == short.id }.note.contains(article.revisionUrl))
        mutate { vm.unlinkEntity(full.id, "小明", it) }.getOrThrow()
        assertEquals(short.id, EntityLinks.root(rows().first { it.id == short.id }, rows())!!.id)
        assertEquals(listOf("小明"), EntityLinks.blocked(rows().first { it.id == full.id }))
        val id = full.bookId
        vm.closeBook(); vm.openBook(id)
        await { vm.open.value?.let { !it.loading && it.chapter != null } == true }
        assertEquals("Старая отдельная заметка", rows().first { it.id == short.id }.note)
        assertTrue(rows().first { it.id == full.id }.note.contains(article.revisionUrl))
    }
    @Test fun aVariantInheritedFromALinkedEntryCanAlsoBeDetached() {
        val full = create("王小明", "Главная заметка")
        val short = create("小明", "Отдельная заметка")
        mutate { vm.linkEntity("老板", short.id, onDone = it) }.getOrThrow()
        mutate { vm.linkEntity("小明", full.id, onDone = it) }.getOrThrow()
        mutate { vm.linkEntity("老板", full.id, onDone = it) }.getOrThrow() // Already in this group.
        mutate { vm.unlinkEntity(full.id, "老板", it) }.getOrThrow()
        assertFalse(rows().any { EntityLinks.aliases(it).contains("老板") })
        assertEquals(full.id, EntityLinks.root(rows().first { it.id == short.id }, rows())!!.id)
        assertEquals("Отдельная заметка", rows().first { it.id == short.id }.note)
    }
    @Test fun duplicateAssignmentsAndLinksToAnotherBookAreRejectedWithoutChangingNotes() {
        val a = create("王小明", "Основа")
        val b = create("李小明", "Другой человек")
        mutate { vm.linkEntity("小明", a.id, onDone = it) }.getOrThrow()
        assertTrue(mutate { vm.linkEntity("小明", b.id, onDone = it) }.isFailure)
        assertTrue(EntityLinks.aliases(rows().first { it.id == b.id }).isEmpty())
        val other = runBlocking { db.bookDao().insert(BookEntity(title = "Other", author = "", fileName = "other.epub", chapterCount = 1)) }
        val foreignId = runBlocking { db.highlightDao().insert(a.copy(id = 0, bookId = other, text = "Other person")) }
        assertTrue(mutate { vm.linkEntity("Alias", foreignId, onDone = it) }.isFailure)
        assertEquals("Основа", rows().first { it.id == a.id }.note)
        vm.closeBook()
        assertTrue(mutate { vm.linkEntity("Alias", a.id, onDone = it) }.isFailure)
    }
    @Test fun panelCanLinkAddAVariantAndUnlinkUsingTheActualRoomFlow() {
        val full = create("王小明", "Общее описание")
        val block = ReaderBlock.Text("小明", false, listOf(RToken("小明", "", com.hanreader.app.zh.TokenKind.HAN, 0, 2, true)))
        compose.setContent { LexiconTheme {
            val all by vm.highlights(full.bookId).collectAsState(initial = emptyList())
            val wide = all.filter { it.chapterIndex == -1 }
            val match = EntityLinks.at(wide, block, 0, 2)
            EntityLinksPanel(wide, match?.entry, "小明", match?.automatic == true,
                onLink = { text, id, done -> vm.linkEntity(text, id, "", done) }, onUnlink = vm::unlinkEntity)
        } }
        compose.onNodeWithText("Это тот же человек или термин…").performClick()
        compose.onNodeWithText("王小明", substring = false).performClick()
        await { rows().any { EntityLinks.aliases(it).contains("小明") } }
        awaitSharedRecord()
        compose.onNodeWithText("Варианты имени и названия").performClick()
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(bitmap))
        java.io.File("build/screens").mkdirs()
        java.io.File("build/screens/entity-links.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        compose.onNodeWithText("Другой вариант имени или названия").performTextReplacement("王小明同志")
        compose.onNodeWithText("Добавить вариант во всей книге").performClick()
        await { rows().any { EntityLinks.aliases(it).contains("王小明同志") } }
        compose.onNodeWithText("Это другое — отменить связь").performClick()
        await { rows().any { EntityLinks.blocked(it).contains("小明") } }
        assertFalse(rows().any { EntityLinks.aliases(it).contains("小明") })
    }

    @Test fun aFullNameSavedLocallyCanBeChosenForASurnameWithoutLosingEitherNote() {
        val short = create("小明", "Прежняя заметка фамилии")
        val c = vm.open.value!!.chapter!!
        val bi = c.blocks.indexOfFirst { it is ReaderBlock.Text }
        val b = c.blocks[bi] as ReaderBlock.Text
        val start = b.shown.indexOf("王小明")
        val localId = runBlocking { db.highlightDao().insert(Highlight(bookId = short.bookId, chapterIndex = c.index, blockIndex = bi,
            startChar = start, endChar = start + 3, color = 1, note = "Заметка полного имени", text = "王小明", chapterTitle = c.title)) }
        compose.setContent { LexiconTheme {
            val all by vm.highlights(short.bookId).collectAsState(initial = emptyList())
            val wide = all.filter { it.chapterIndex == -1 }
            val current = wide.firstOrNull { it.id == short.id }?.let { EntityLinks.root(it, wide) }
            EntityLinksPanel(all, current, "小明", false,
                onLink = { text, id, done -> vm.linkEntity(text, id, onDone = done) }, onUnlink = vm::unlinkEntity,
                onUseSaved = vm::linkSavedEntity)
        } }
        compose.onNodeWithText("Это тот же человек или термин…").performClick()
        compose.onNodeWithText("Сохранённое выделение · станет общей записью").assertExists()
        val dialogRoot = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val picture = android.graphics.Bitmap.createBitmap(dialogRoot.width, dialogRoot.height, android.graphics.Bitmap.Config.ARGB_8888)
        dialogRoot.draw(android.graphics.Canvas(picture))
        java.io.File("build/screens").mkdirs()
        java.io.File("build/screens/saved-name-picker.png").outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        picture.recycle()
        compose.onNodeWithText("王小明", substring = false).performClick()
        await { rows().any { it.chapterIndex == -1 && it.text == "王小明" } }
        val root = rows().single { it.chapterIndex == -1 && it.text == "王小明" }
        awaitSharedRecord()
        assertEquals(root.id, EntityLinks.root(rows().first { it.id == short.id }, rows().filter { it.chapterIndex == -1 })!!.id)
        val local = rows().first { it.id == localId }
        assertEquals("Заметка полного имени", local.note); assertEquals(1, local.color)
        assertEquals(root.text, local.entityName); assertEquals("Прежняя заметка фамилии", rows().first { it.id == short.id }.note)
        assertEquals(root, Highlights.bookWideAt(rows().filter { it.chapterIndex == -1 }, b, b.shown.lastIndexOf("小明"), b.shown.lastIndexOf("小明") + 2))
        mutate { vm.linkSavedEntity(localId, "小明", it) }.getOrThrow()
        assertEquals(2, rows().count { it.chapterIndex == -1 }) // Idempotent, old surname record retained.
    }

    @Test fun savedNameLinkIsAtomicAndRejectsForeignRecordsAndConflictingAliases() {
        val other = create("别的名字", "Чужая запись")
        mutate { vm.linkEntity("小明", other.id, onDone = it) }.getOrThrow()
        val source = Highlight(bookId = other.bookId, chapterIndex = 0, blockIndex = 0, startChar = 0, endChar = 3,
            color = 2, text = "王小明", note = "Исходная заметка", chapterTitle = "Раздел")
        val id = runBlocking { db.highlightDao().insert(source) }
        assertTrue(mutate { vm.linkSavedEntity(id, "小明", it) }.isFailure)
        assertFalse(rows().any { it.chapterIndex == -1 && it.text == "王小明" })
        assertEquals("", rows().first { it.id == id }.entityName)
        val foreignBook = runBlocking { db.bookDao().insert(BookEntity(title = "Other", author = "", fileName = "foreign.epub", chapterCount = 1)) }
        val foreignId = runBlocking { db.highlightDao().insert(source.copy(bookId = foreignBook)) }
        assertTrue(mutate { vm.linkSavedEntity(foreignId, "New alias", it) }.isFailure)
        runBlocking { db.highlightDao().delete(id) }
        assertTrue(mutate { vm.linkSavedEntity(id, "New alias", it) }.isFailure)
        vm.closeBook()
        assertTrue(mutate { vm.linkSavedEntity(foreignId, "New alias", it) }.isFailure)
    }

    @Test fun aNewFullNameCanBeSavedDirectlyWithoutOpeningTheLinkPicker() {
        val book = vm.open.value!!.entity.id
        compose.setContent { LexiconTheme {
            val all by vm.highlights(book).collectAsState(initial = emptyList())
            val current = all.firstOrNull { it.chapterIndex == -1 && it.text == "王小明" }
            EntityLinksPanel(all, current, "王小明", false,
                onLink = { text, id, done -> vm.linkEntity(text, id, onDone = done) }, onUnlink = vm::unlinkEntity,
                onUseSaved = vm::linkSavedEntity)
        } }
        compose.onNodeWithText("Создать общую запись для этого названия").performClick()
        await { rows().any { it.chapterIndex == -1 && it.text == "王小明" } }
        awaitSharedRecord()
    }
}
