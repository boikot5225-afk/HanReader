package com.hanreader.app

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeLeft

/**
 * Waits like [ComposeTestRule.waitUntil]; on a timeout the failure says what was on the screen and
 * what the app logged (errors and warnings), so a run on CI explains itself without the device.
 */
fun ComposeTestRule.waitOrExplain(what: String, timeoutMs: Long, condition: () -> Boolean) {
    try {
        waitUntil(timeoutMs, condition)
    } catch (e: ComposeTimeoutException) {
        val screen = runCatching { onRoot(useUnmergedTree = false).printToString(maxDepth = 12) }.getOrElse { "(no screen: $it)" }
        val log = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "brief", "-t", "400", "*:W"))
            p.inputStream.bufferedReader().readLines().takeLast(120).joinToString("\n")
        }.getOrElse { "(no log: $it)" }
        val mem = Runtime.getRuntime().let { "heap used ${(it.totalMemory() - it.freeMemory()) shr 20} MB of max ${it.maxMemory() shr 20} MB" }
        throw AssertionError("Timed out after $timeoutMs ms waiting for: $what\n$mem\n--- screen ---\n$screen\n--- log ---\n$log", e)
    }
}

/** Room may still be delivering the import. A LazyColumn does not compose off-screen covers. */
internal fun ComposeTestRule.openImportedBook(title: String) {
    val cover = hasText(title) and hasClickAction()
    waitOrExplain("clickable library entry for $title", 30_000) {
        try {
            onNode(hasScrollToIndexAction()).performScrollToNode(cover)
            true
        } catch (_: AssertionError) {
            // The library can still be showing its empty state on the first pass.
            false
        }
    }
    onNode(cover).performClick()
}

/** The pager also composes neighbours, including a chapter transition page with a duplicate footer. */
private fun ComposeTestRule.visibleNode(matcher: androidx.compose.ui.test.SemanticsMatcher): Boolean {
    val nodes = onAllNodes(matcher).fetchSemanticsNodes()
    // Reading bounds may trigger a Compose layout pass and must run on the UI thread.
    return runOnUiThread { nodes.any { !it.boundsInRoot.isEmpty } }
}

private fun ComposeTestRule.visibleText(text: String, substring: Boolean = false): Boolean =
    visibleNode(hasText(text, substring = substring))

internal fun ComposeTestRule.turnFirstPage(firstChapter: String, nextChapter: String) {
    // The first layout can still be replaced while the language engine analyses the chapter.
    val coverage = hasContentDescription("Подготовиться к разделу", substring = true)
    fun ready(title: String) = visibleText(title) && visibleText("1 / ", substring = true) &&
        visibleNode(coverage)
    waitOrExplain("first page of $firstChapter", 60_000) { ready(firstChapter) }
    val crossesChapter = visibleText("1 / 1")
    // Stay clear of the system Back gesture at the screen edge.
    onNode(hasScrollToIndexAction()).performTouchInput {
        swipeLeft(startX = width * 0.85f, endX = width * 0.15f, durationMillis = 350)
    }
    // A single-page chapter starts asynchronous loading. Compose idle alone misses this transition.
    if (crossesChapter) {
        waitOrExplain("first page of $nextChapter", 60_000) {
            ready(nextChapter)
        }
    } else {
        waitOrExplain("second page of $firstChapter", 15_000) {
            visibleText(firstChapter) && visibleText("2 / ", substring = true)
        }
    }
}
