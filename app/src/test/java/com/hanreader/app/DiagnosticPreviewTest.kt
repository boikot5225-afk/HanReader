package com.hanreader.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class DiagnosticPreviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val reports get() = File(app.filesDir, "crashes").apply { mkdirs() }

    @Test fun decliningKeepsEveryReportInSettings() {
        CrashLog.clear(app)
        File(reports, "crash-1.txt").writeText("First")
        File(reports, "crash-2.txt").writeText("Second")
        File(reports, "error-3.txt").writeText("Third")
        compose.setContent { MaterialTheme { CrashPrompt() } }
        compose.onNodeWithText("Отправить").assertDoesNotExist()
        compose.onNodeWithText("Не надо").performClick()
        compose.runOnIdle {
            assertFalse(CrashLog.hasCrash(app))
            assertEquals(setOf("First", "Second", "Third"), CrashLog.reports(app).map { it.readText() }.toSet())
        }
    }

    @Test fun previewIncludesHeaderAndOldestLineThenRemainsFrozen() {
        TtsLog.install(app)
        TtsLog.clear()
        repeat(301) { TtsLog.add("RA", "строка №$it") }
        TtsLog.awaitWrites()
        compose.setContent { MaterialTheme { TtsLogSection() } }
        compose.onNodeWithText("Отправить").assertDoesNotExist()
        compose.onNodeWithText("Посмотреть").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("Отправить") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Android ", substring = true))
        list.performScrollToNode(hasText("строка №0", substring = true))
        TtsLog.clear()
        list.performScrollToNode(hasText("строка №300", substring = true))
        compose.onNodeWithText("Закрыть").performClick()
        compose.onNodeWithText("Отправить").assertDoesNotExist()
    }

    @Test fun olderExceptionMessagesAreExcludedAndLargeSnapshotsDoNotOverwriteOneAnother() {
        CrashLog.clear(app)
        val legacy = File(reports, "error-1.txt")
        legacy.writeText("App\nAndroid\nModel\nTime\nType\nОткрытие\n\n" +
            "java.lang.IllegalStateException: secret text\nsecret\nsecret.example\n\tat app.Reader.open(Reader.kt:4)\n" +
            "Caused by: java.io.IOException: secret path\n")
        val first = CrashLog.text(app)
        assertFalse("secret" in first)
        assertTrue("java.lang.IllegalStateException" in first && "java.io.IOException" in first)
        val previous = diagnosticFile(app, first)
        val second = "sample\n".repeat(32_000)
        val current = diagnosticFile(app, second)
        assertNotEquals(previous, current)
        assertEquals(first, previous.readText())
        assertEquals(second, current.readText())
    }
}
