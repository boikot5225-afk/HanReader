package com.hanreader.app

import android.app.Application
import java.io.File
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.room.withTransaction
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class Language(val tag: String, val title: String)
/** The cards of the language being read ([com.hanreader.app.lang.Languages.current]); other languages' cards stay stored. */
val languages: List<Language> get() = listOf(com.hanreader.app.lang.Languages.current.let { Language(it.tag, it.title) })

@OptIn(ExperimentalCoroutinesApi::class)
class LexiconViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = LexiconDatabase.get(app).cardDao()
    private val knownDao = LexiconDatabase.get(app).knownWordDao()
    private val booksDir = File(app.filesDir, "books").apply { mkdirs() }
    private val selection = MutableStateFlow(com.hanreader.app.lang.Languages.current.tag)
    private val settingsStore = LearningSettingsStore(app)
    private val preferences = MutableStateFlow(settingsStore.load(com.hanreader.app.lang.Languages.current.tag))
    val learningSettings: StateFlow<LearningSettings> = preferences.asStateFlow()
    val language: StateFlow<String> = selection.asStateFlow()
    val contexts: StateFlow<List<CardExample>> = selection.flatMapLatest {
        dao.observeExamples(it)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val cards: StateFlow<List<WordCard>> = selection.flatMapLatest {
        dao.observeByLanguage(it)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val readingExamples = ReadingExamplesRepository(LexiconDatabase.get(app))
    internal fun readingContexts(card: WordCard) = readingExamples.observe(card)
    internal fun addReadingExample(card: WordCard, encounterId: String, onDone: (Result<Boolean>) -> Unit) {
        viewModelScope.launch { onDone(runCatching { readingExamples.add(card, encounterId) }) }
    }

    fun selectLanguage(value: String) {
        if (languages.any { it.tag == value }) {
            preferences.value = settingsStore.load(value)
            selection.value = value
        }
    }

    fun setDailyLimit(value: Int) {
        if (value in LearningSettingsStore.DAILY_LIMITS) {
            updateSettings { it.copy(dailyNewWords = value) }
        }
    }

    fun setMixedPractice(value: Boolean) {
        updateSettings { it.copy(mixedPractice = value) }
    }

    fun setAutoSpeech(value: AutoSpeechMode) {
        updateSettings { it.copy(autoSpeech = value) }
    }

    fun setSpeechRate(value: Float) {
        val rounded = kotlin.math.round(value.coerceIn(0.7f, 1.3f) * 10f) / 10f
        updateSettings { it.copy(speechRate = rounded) }
    }

    private fun updateSettings(transform: (LearningSettings) -> LearningSettings) {
        val next = transform(preferences.value)
        preferences.value = next
        settingsStore.save(next)
    }

    fun import(rows: List<ImportCard>, onDone: (Result<ImportStats>) -> Unit) {
        val currentLanguage = selection.value
        viewModelScope.launch {
            onDone(runCatching { dao.importCards(currentLanguage, rows) })
        }
    }

    fun addContext(
        cardId: Long,
        example: String,
        translation: String,
        onDone: (Result<Boolean>) -> Unit
    ) {
        viewModelScope.launch {
            onDone(runCatching { dao.addContext(cardId, example, translation) })
        }
    }

    /** onDone(false): another card already has this word and translation. */
    fun editCard(
        card: WordCard,
        word: String,
        reading: String,
        translation: String,
        onDone: (Result<Boolean>) -> Unit
    ) {
        viewModelScope.launch {
            onDone(runCatching { dao.editCard(card.id, card.language, word, reading, translation) })
        }
    }

    /** exampleId 0 = the legacy example kept only on the card. onDone(false): duplicate. */
    fun editExample(
        cardId: Long,
        exampleId: Long,
        example: String,
        translation: String,
        onDone: (Result<Boolean>) -> Unit
    ) {
        viewModelScope.launch {
            onDone(runCatching { dao.editExample(cardId, exampleId, example, translation) })
        }
    }

    /** onDone(false): the last example of a word cannot be removed. */
    fun deleteExample(cardId: Long, exampleId: Long, onDone: (Result<Boolean>) -> Unit) {
        viewModelScope.launch {
            onDone(runCatching { dao.deleteExample(cardId, exampleId) })
        }
    }

    /** Writes every language to the file chosen by the user. onDone gets the number of words. */
    fun exportBackup(uri: Uri, onDone: (Result<Int>) -> Unit) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            onDone(runCatching {
                val backup = snapshot(app, System.currentTimeMillis())
                withContext(Dispatchers.IO) {
                    val stream = app.contentResolver.openOutputStream(uri, "wt")
                        ?: error("Не удалось открыть файл для записи")
                    stream.use { BackupArchive.write(it, backup, booksDir, com.hanreader.app.images.CardImageStore.get(app).dir) }
                }
                backup.cards.size
            })
        }
    }

    /** Reads and validates a backup without changing anything. */
    fun readBackup(uri: Uri, onDone: (Result<Backup>) -> Unit) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val dir = File(app.cacheDir, "restore/" + java.util.UUID.randomUUID())
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val stream = app.contentResolver.openInputStream(uri)
                        ?: error("Не удалось открыть файл")
                    stream.use { input ->
                        RestoreSession.lock.withLock {
                            BackupArchive.read(input, dir).copy(stagingDir = dir)
                        }
                    }
                }
            }
            // Cancellation may win the return from IO even after a successful extraction.
            if (result.isFailure) withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
            onDone(result)
        }
    }

    internal fun discardBackup(backup: Backup) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable + Dispatchers.IO) { backup.stagingDir?.deleteRecursively() }
        }
    }

    /** Replaces all words, progress and settings with the backup. */
    fun restoreBackup(backup: Backup, onDone: (Result<Unit>) -> Unit) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            onDone(runCatching {
                restoreUserBackup(getApplication(), backup)
                preferences.value = settingsStore.load(selection.value)
            })
        }
    }

    private val statsDao = LexiconDatabase.get(app).statsDao()

    fun markAlreadyKnown(card: WordCard, mode: ReviewMode) {
        viewModelScope.launch {
            LexiconDatabase.get(getApplication()).withTransaction {
                val latest = dao.getById(card.id) ?: return@withTransaction
                if (latest.introducedAt != 0L) return@withTransaction
                val now = System.currentTimeMillis()
                dao.update(ReviewSchedule.markAlreadyKnown(latest, mode, now).copy(
                    practiceResults = CardHistory.add(latest.practiceResults, CardAnswer(now, mode.name, true, known = true))))
                statsDao.addReview(com.hanreader.app.lang.LanguageDays.key(com.hanreader.app.reader.ReadingStats.today()))
            }
        }
    }

    internal fun gradeSkill(task: SkillTask, grade: RecallGrade, hints: Int) {
        viewModelScope.launch {
            LexiconDatabase.get(getApplication()).withTransaction {
                val latest = dao.getById(task.card.id) ?: return@withTransaction
                if (latest.word != task.card.word || latest.translation != task.card.translation ||
                    latest.language != task.card.language) return@withTransaction
                val now = System.currentTimeMillis()
                if (task.skill == WordPracticeSkill.DelayedPronunciation &&
                    !DelayedPronunciation.current(task, latest, dao.examplesFor(latest.id), now)) return@withTransaction
                dao.updatePractice(latest.id, SkillPractice.rate(latest.practiceResults, task.skill,
                    grade, hints, now, task.exampleId))
            }
        }
    }

    internal fun ratePractice(cardId: Long, skill: WordPracticeSkill, remembered: Boolean) {
        viewModelScope.launch {
            LexiconDatabase.get(getApplication()).withTransaction {
                val latest = dao.getById(cardId) ?: return@withTransaction
                val results = WordPractice.grade(latest.practiceResults, skill, remembered)
                dao.updatePractice(cardId, CardHistory.add(results, CardAnswer(System.currentTimeMillis(), skill.name, remembered)))
            }
        }
    }

    fun rate(card: WordCard, remembered: Boolean, mode: ReviewMode) =
        recordAnswer(card, mode) { latest, now -> CardHistory.rate(latest, remembered, now, mode) }

    internal fun rateRecall(card: WordCard, outcome: ReviewOutcome, exampleId: Long) =
        recordAnswer(card, ReviewMode.RECOGNITION) { latest, now -> CardLearning.rate(latest, outcome, now, exampleId) }

    private fun recordAnswer(card: WordCard, mode: ReviewMode, update: (WordCard, Long) -> WordCard) {
        viewModelScope.launch {
            LexiconDatabase.get(getApplication()).withTransaction {
                val latest = dao.getById(card.id) ?: return@withTransaction
                if (ReviewSchedule.dueAt(latest, mode) != ReviewSchedule.dueAt(card, mode) ||
                    ReviewSchedule.successCount(latest, mode) != ReviewSchedule.successCount(card, mode) ||
                    ReviewSchedule.lapses(latest, mode) != ReviewSchedule.lapses(card, mode)) return@withTransaction
                dao.update(update(latest, System.currentTimeMillis()))
                statsDao.addReview(com.hanreader.app.lang.LanguageDays.key(com.hanreader.app.reader.ReadingStats.today()))
            }
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            dao.delete(id)
            withContext(Dispatchers.IO) { com.hanreader.app.images.CardImageStore.get(getApplication()).delete(id) }
        }
    }
}

internal suspend fun snapshot(app: Application, date: Long): Backup {
    val db = LexiconDatabase.get(app)
    val dao = db.cardDao()
    val knownDao = db.knownWordDao()
    val settingsStore = LearningSettingsStore(app)
    return db.withTransaction { Backup(
        exportedAt = date,
        transferJson = com.hanreader.app.reader.TransferStore.export(app),
        cards = dao.allCards(),
        examples = dao.allExamples(),
        settings = com.hanreader.app.lang.Languages.ALL.map { settingsStore.load(it.tag) },
        knownWords = knownDao.all(),
        userNames = db.userNameDao().all(),
        sources = dao.allSources(),
        library = LibraryBackup(
            books = db.bookDao().all(),
            bookmarks = db.bookmarkDao().all(),
            highlights = db.highlightDao().all(),
            ignored = db.bookDao().allIgnored(),
            progress = db.statsDao().allProgress(),
            languages = db.bookDao().all().associate { it.id to com.hanreader.app.lang.BookLanguages.of(app, it.id) }
                .filterValues { it != com.hanreader.app.lang.Languages.CHINESE.tag }
        ),
        userMeanings = db.userMeaningDao().all(),
        userSplits = db.userSplitDao().all().map { it.word },
        activity = db.statsDao().allDays(),
        aiChecks = db.aiCheckDao().forBackup(),
        wordHistory = db.wordHistoryDao().snapshot().copy(enabled = app.getSharedPreferences("word-history", 0).getBoolean("enabled", true)),
        hanzi = com.hanreader.app.writing.HanziProgressStore(app).export(),
        kanji = com.hanreader.app.writing.HanziProgressStore(app, com.hanreader.app.writing.WritingScript.JAPANESE).export(),
    ) }
}

internal suspend fun restoreSnapshot(app: Application, backup: Backup, guard: suspend () -> Unit = {}) {
    val dao = LexiconDatabase.get(app).cardDao()
    val knownDao = LexiconDatabase.get(app).knownWordDao()
    val db = LexiconDatabase.get(app)
    withContext(Dispatchers.Default) { WordHistoryBackupFormat.validate(backup.wordHistory, backup.library) }
    if (backup.appearanceJson != null) validateAppearance(backup.appearanceJson)
    RestoreSession.apply(app, backup) {
        guard()
        dao.replaceAll(backup.cards, backup.examples)
        backup.sources?.let { dao.insertSourcesStrict(it) }
        backup.library?.let { lib ->
            val books = db.bookDao()
            books.deleteAll()
            // Word counts are rebuilt by the next analysis; «Не учить» marks survive it.
            books.insertAllStrict(lib.books.map { it.copy(analyzedTokens = 0) })
            db.bookmarkDao().insertAllStrict(lib.bookmarks)
            db.highlightDao().insertAllStrict(lib.highlights)
            lib.ignored.chunked(2_000).forEach { books.insertWords(it) }
            db.statsDao().putProgressAll(lib.progress)
            // Deleting books cascades old checks. Restore every state and the exact
            // ids/hashes so reopening the same context never spends tokens again.
            backup.aiChecks?.let { db.aiCheckDao().restore(it) }
        }
        backup.wordHistory?.let { db.wordHistoryDao().replaceAll(it) }
        backup.userSplits?.let { list ->
            db.userSplitDao().removeAll()
            db.userSplitDao().putAll(list.map { com.hanreader.app.UserSplit(it) })
        }
        backup.userMeanings?.let { list ->
            db.userMeaningDao().removeAll()
            db.userMeaningDao().putAll(list)
        }
        backup.activity?.let { days ->
            db.statsDao().clearDays()
            db.statsDao().putDays(days)
        }
        backup.knownWords?.let { knownDao.replaceAll(it) }
        backup.userNames?.let { names ->
            val dao = LexiconDatabase.get(app).userNameDao()
            dao.removeAll()
            dao.putAll(names)
        }
    }
    if (backup.appearanceJson != null) AppearanceStore.reload(app)
}
