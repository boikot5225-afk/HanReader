package com.hanreader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TtsLogTest {
    @Test
    fun journalSurvivesRestartAndKeepsOnlyTheLastLines() {
        val file = File(Files.createTempDirectory("tts-log").toFile(), "tts-log.txt")
        TtsLog.install(file)
        repeat(TtsLog.MAX_LINES + 10) { TtsLog.add("RA", "событие $it") }
        TtsLog.awaitWrites()

        TtsLog.install(file)
        TtsLog.add("RA", "после перезапуска")
        TtsLog.awaitWrites()

        val lines = TtsLog.lines()
        assertEquals(TtsLog.MAX_LINES, lines.size)
        assertTrue(lines.last().endsWith("[RA] после перезапуска"))
        assertTrue(lines[lines.size - 2].endsWith("событие ${TtsLog.MAX_LINES + 9}"))
        assertTrue(lines.none { it.endsWith("событие 10") })
    }
}
