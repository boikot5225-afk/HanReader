package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.LexiconTheme
import com.hanreader.app.ai.AiClient
import com.hanreader.app.ai.AiKeyVault
import com.hanreader.app.ai.AiReply
import com.hanreader.app.ai.AiSettings
import com.hanreader.app.ai.ContextAi
import com.hanreader.app.ai.TextModel
import com.hanreader.app.lang.BookLanguages
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class GeneratedTextUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun selectingGenreAndLevelSendsTheRequestAndOpensTheSavedBook() = generate(false)
    @Test fun practiceShowsOriginalAndSendsSelectedSenseOnlyAfterConfirmation() = generate(true)

    private fun generate(practice: Boolean) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val previous = Languages.current
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val settings = AiSettings(app, AiKeyVault(app) { key })
        settings.vault.save("test-key")
        settings.refresh()
        settings.update(settings.config.value.copy(enabled = true, consent = true))
        var sent: Pair<String, JSONObject>? = null
        val ai = ContextAi(app, settings, AiClient { _, model, payload ->
            sent = model to payload
            AiReply("""{"title":"La llave","paragraphs":["Ana encontró una llave en la estación."],"synopsis":"Ana tiene la llave."}""", 65, true)
        })
        val opened = AtomicReference<Pair<Long, Int>?>()
        try {
            Languages.current = Languages.SPANISH
            val vm = ReaderViewModel(app, ai)
            if (practice) {
                val card = com.hanreader.app.WordCard(1, "es-ES", "llave", "", "ключ", "Mi llave.", "Мой ключ.")
                compose.setContent { LexiconTheme {
                    com.hanreader.app.ReadingPracticeScreen(listOf(card), vm, {}) { id, chapter, _ ->
                        opened.set(id to chapter)
                    }
                } }
                compose.waitUntil(15_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    compose.onAllNodesWithText("Открыть отрывки").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Открыть отрывки").performScrollTo().performClick()
                compose.onNodeWithText("Mi llave.").assertExists()
                compose.onNodeWithText("Рассказ с DeepSeek · 1/5").performClick()
                compose.onNodeWithText("llave — ключ").assertExists()
                assertEquals(null, sent)
            } else compose.setContent { LexiconTheme { GeneratedTextSheet(vm, { id, chapter -> opened.set(id to chapter) }, {}) } }
            for (label in listOf("A2", "Хоррор", "Flash")) {
                val chip = compose.onNodeWithText(label).performScrollTo()
                chip.performSemanticsAction(SemanticsActions.OnClick)
                chip.assertIsSelected()
            }
            compose.onNodeWithText("Создать и читать").performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(15_000) {
                shadowOf(Looper.getMainLooper()).idle()
                opened.get() != null || vm.textGeneration.value is TextGeneration.Failed
            }
            val (model, request) = checkNotNull(sent)
            val (id, chapter) = checkNotNull(opened.get()) { "Generation state: ${vm.textGeneration.value}" }
            assertEquals(practice, request.has("targets"))
            if (practice) assertEquals("ключ", request.getJSONArray("targets").getJSONObject(0).getString("meaning"))
            assertEquals(TextModel.FLASH.id, model)
            assertEquals("A2", request.getString("level"))
            assertEquals("Хоррор", request.getString("genre"))
            assertEquals(0, chapter)
            assertEquals("La llave", runBlocking { LexiconDatabase.get(app).bookDao().get(id)?.title })
        } finally {
            opened.get()?.first?.let { id -> runBlocking {
                val dao = LexiconDatabase.get(app).bookDao()
                dao.get(id)?.let { File(app.filesDir, "books/${it.fileName}").delete() }
                dao.delete(id)
                BookLanguages.remove(app, id)
            } }
            settings.vault.delete()
            Languages.current = previous
        }
    }
}
