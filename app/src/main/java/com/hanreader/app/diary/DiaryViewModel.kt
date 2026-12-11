package com.hanreader.app.diary

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hanreader.app.BookEntity
import com.hanreader.app.ImportCard
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.ai.AiContext
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.ContextAi
import com.hanreader.app.epub.TextEpub
import com.hanreader.app.lang.BookLanguages
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.ChapterBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipFile

internal class DiaryViewModel(private val app: Application) : AndroidViewModel(app) {
    private val db = LexiconDatabase.get(app)
    private val books = db.bookDao()
    private val directory = File(app.filesDir, "books").apply { mkdirs() }
    private val preferences = app.getSharedPreferences("diary", android.content.Context.MODE_PRIVATE)
    private val language = Languages.current.tag
    val entries = books.observeAll().combine(BookLanguages.changes) { list, _ ->
        list.filter { DiaryEntry.isDiaryBook(it.fileName) && BookLanguages.of(app, it.id) == language }
            .sortedWith(compareByDescending<BookEntity> { it.addedAt }.thenByDescending { it.id })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val mistakesVersion = MutableStateFlow(0L)
    @OptIn(ExperimentalCoroutinesApi::class)
    val mistakes = combine(entries.map { rows -> rows.map { it.fileName } }.distinctUntilChanged(), mistakesVersion) { files, _ -> files }
        .mapLatest { files -> withContext(Dispatchers.IO) {
            diaryMistakeTrends(files.mapNotNull { name -> runCatching { DiaryEntry.read(File(directory, name)) }.getOrNull() })
        } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _draft = MutableStateFlow<DiaryEntry?>(null)
    val draft = _draft.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy = _busy.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    val ai = ContextAi.get(app)

    private val saving = Mutex()
    private var autosave: Job? = null
    private var saved: Pair<DiaryEntry, Long>? = null

    fun newEntry() {
        if (_busy.value != null || _draft.value != null) return
        saved = null
        _message.value = null
        _draft.value = DiaryEntry(language, nativeLanguage = DiaryLanguage.fromTag(preferences.getString("native_language", "").orEmpty()))
    }

    fun edit(book: BookEntity) = action("Открываю запись…") {
        val entry = withContext(Dispatchers.IO) { DiaryEntry.read(File(directory, book.fileName)) }
        require(entry.language == language)
        saved = entry to book.id
        _draft.value = entry
    }

    fun title(value: String) = update { it.copy(title = value.take(120)) }
    fun original(value: String) = update { it.copy(original = value) }
    fun query(value: String) = update { it.copy(query = value) }
    fun nativeLanguage(value: DiaryLanguage) {
        update { it.copy(nativeLanguage = value) }
        preferences.edit().putString("native_language", value.tag).apply()
    }

    private fun update(transform: (DiaryEntry) -> DiaryEntry) {
        val draft = _draft.value ?: return
        _draft.value = transform(draft)
        autosave?.cancel()
        autosave = viewModelScope.launch {
            delay(250)
            try { saveDraft() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _message.value = "Не удалось сохранить черновик." }
        }
    }

    fun flush() {
        if (_draft.value == null) return
        viewModelScope.launch {
            try { saveDraft() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _message.value = "Не удалось сохранить черновик." }
        }
    }

    private suspend fun saveDraft(): Long? = saving.withLock {
        val entry = _draft.value ?: return@withLock null
        val previous = saved
        if (previous?.first == entry) return@withLock previous.second
        if (previous == null && entry.isEmpty) return@withLock null

        // Finish the atomic write even if a newer edit cancels the autosave that started it.
        withContext(NonCancellable) {
            val id = withContext(Dispatchers.IO) {
                val target = File(directory, entry.fileName)
                entry.write(target)
                if (previous == null) {
                    try {
                        books.insert(BookEntity(title = entry.displayTitle, author = "Дневник",
                            fileName = target.name, chapterCount = 1, addedAt = entry.date))
                            .also { BookLanguages.set(app, it, entry.language) }
                    } catch (e: Exception) {
                        target.delete()
                        throw e
                    }
                } else {
                    val textChanged = previous.first.readingText != entry.readingText
                    if (previous.first.displayTitle != entry.displayTitle || textChanged)
                        books.updateDiaryBook(previous.second, entry.displayTitle, textChanged)
                    previous.second
                }
            }
            saved = entry to id
            if (previous?.first?.mistakes.orEmpty() != entry.mistakes) mistakesVersion.value++
            id
        }
    }

    fun closeEditor() = action("Сохраняю запись…") {
        saveDraft()
        _draft.value = null
        saved = null
    }

    fun translate() = action("Перевожу…") {
        val entry = _draft.value ?: return@action
        val source = entry.query.trim().takeIf(String::isNotEmpty) ?: return@action
        if (source.length > DiaryAi.MAX_QUERY) throw AiFailure("Сократи фрагмент для перевода до ${DiaryAi.MAX_QUERY} символов.")
        val reply = ai.repository.diaryRequest(DiaryAi.TRANSLATE, entry.language, entry.nativeLanguage, source)
        val translation = withContext(Dispatchers.Default) { DiaryAi.translation(reply, source, entry.nativeLanguage) }
        update { latest -> latest.copy(translations = latest.translations.filterNot {
            it.source == source && it.nativeLanguage == entry.nativeLanguage
        } + translation) }
        saveDraft()
    }

    fun check() = action("Проверяю запись…") {
        val entry = _draft.value ?: return@action
        if (entry.original.isBlank()) return@action
        if (entry.original.length > DiaryAi.MAX_TEXT) throw AiFailure("Проверка доступна для записей до ${DiaryAi.MAX_TEXT} символов.")
        val reply = ai.repository.diaryRequest(DiaryAi.REVIEW, entry.language, entry.nativeLanguage, entry.original)
        val review = withContext(Dispatchers.Default) { DiaryAi.review(reply, entry.original, entry.nativeLanguage) }
        update { it.withReview(review) }
        saveDraft()
        if (_draft.value?.original != entry.original) _message.value = "Текст изменился во время проверки. Ответ сохранён для предыдущей версии."
    }

    fun requestNatural() = action("Подбираю естественный вариант…") {
        val entry = _draft.value ?: return@action
        val review = entry.currentReview ?: return@action
        if (review.naturalText != null) return@action
        val text = review.render().text
        if (text.length > DiaryAi.MAX_NATURAL_TEXT) throw AiFailure("Запись слишком длинная для естественного варианта.")
        val reply = ai.repository.diaryRequest(DiaryAi.NATURAL, entry.language, entry.nativeLanguage, text)
        val natural = withContext(Dispatchers.Default) { DiaryAi.natural(reply) }
        update { latest -> if (latest.review == review) latest.copy(review = review.copy(naturalText = natural)) else latest }
        saveDraft()
    }

    fun addTranslation(translation: DiaryTranslation, word: String = translation.text) = action("Сохраняю карточку…") {
        val entry = _draft.value ?: return@action
        val reading = translation.reading.takeIf { word == translation.text }.orEmpty()
        addCard(entry.language, entry.readingText, word, reading, translation.source)
    }

    fun addWord(word: DiaryWord) = action("Сохраняю карточку…") {
        val entry = _draft.value ?: return@action
        addCard(entry.language, entry.review?.render()?.text ?: entry.readingText, word.text, word.reading, word.meaning)
    }

    private suspend fun addCard(language: String, text: String, word: String, reading: String, meaning: String) {
        val start = text.indexOf(word)
        val example = if (start >= 0) ChapterBuilder.sentence(text, start, start + word.length).trim() else ""
        val result = db.cardDao().importCards(language, listOf(ImportCard(0, word, reading, meaning, example.ifBlank { word },
            if (example.isBlank() || example == word) meaning else "")))
        _message.value = if (result.added > 0) "Карточка добавлена." else if (result.examplesAdded > 0)
            "Контекст добавлен к карточке." else "Эта карточка уже есть."
    }

    fun readEntry(onOpen: (Long) -> Unit) = action("Открываю запись…") {
        if (_draft.value?.readingText.isNullOrBlank()) return@action
        saveDraft()?.let(onOpen)
    }

    fun readSaved(book: BookEntity, onOpen: (Long) -> Unit) = action("Открываю запись…") {
        val entry = withContext(Dispatchers.IO) { DiaryEntry.read(File(directory, book.fileName)) }
        if (entry.readingText.isBlank()) throw AiFailure("В этой записи пока нет текста для чтения.")
        onOpen(book.id)
    }

    fun delete(book: BookEntity) = action("Удаляю запись…") {
        withContext(Dispatchers.IO + NonCancellable) {
            removeBook(book)
            books.findByFileName(collectionName)?.let { removeBook(it) }
        }
    }

    private suspend fun removeBook(book: BookEntity) {
        books.delete(book.id)
        BookLanguages.remove(app, book.id)
        Files.deleteIfExists(File(directory, book.fileName).toPath())
    }

    private val collectionName: String get() = "diary-collection-$language.epub"

    /** Materialises a reading copy with the existing EPUB pipeline. The individual EPUBs are authoritative. */
    fun readAll(onOpen: (Long) -> Unit) = action("Собираю книгу дневника…") {
        val id = withContext(Dispatchers.IO + NonCancellable) {
            val chapters = entries.value.asReversed().map { DiaryEntry.read(File(directory, it.fileName)) }
                .filter { it.readingText.isNotBlank() }
            if (chapters.isEmpty()) throw AiFailure("В дневнике пока нет записей для чтения.")
            val key = AiContext.hash(JSONArray(chapters.map {
                JSONArray(listOf(it.id, it.displayTitle, it.readingText))
            }).toString())
            val target = File(directory, collectionName)
            val previous = books.findByFileName(collectionName)
            val currentKey = runCatching { ZipFile(target).use { zip ->
                zip.getInputStream(zip.getEntry(COLLECTION_METADATA)).bufferedReader().use { JSONObject(it.readText()).getString("key") }
            } }.getOrNull()
            if (previous != null && currentKey == key) return@withContext previous.id
            val tmp = File.createTempFile("diary-volume-", ".part", directory)
            try {
                TextEpub.write(tmp, "Дневник", "Amauta Reader", language, UUID.randomUUID().toString(),
                    chapters.map { TextEpub.Chapter(it.displayTitle, it.readingText.lines().filter(String::isNotBlank)) },
                    COLLECTION_METADATA, JSONObject().put("key", key).toString())
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                if (previous != null) {
                    books.extendGeneratedBook(previous.id, target.name, target.name, chapters.size)
                    previous.id
                } else {
                    books.insert(BookEntity(title = "Дневник", author = "Amauta Reader",
                        fileName = target.name, chapterCount = chapters.size)).also { BookLanguages.set(app, it, language) }
                }
            } finally { tmp.delete() }
        }
        onOpen(id)
    }

    private fun action(label: String, block: suspend () -> Unit) {
        if (_busy.value != null) return
        _message.value = null
        _busy.value = label
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: AiFailure) { _message.value = e.userMessage }
            catch (_: Exception) { _message.value = "Не удалось выполнить действие. Попробуй ещё раз." }
            finally { _busy.value = null }
        }
    }

    companion object {
        private const val COLLECTION_METADATA = "META-INF/amauta-diary-collection.json"
    }
}
