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

    @Test fun oldBookFragmentsAreRemovedFromMemoryAndDisk() {
        val file = File(Files.createTempDirectory("tts-log").toFile(), "tts-log.txt")
        val prefix = "12-19 10:15:19.013 [RA] "
        file.writeText(prefix + "озвучить 1/2 «secret» (6)\n" +
            prefix + "прямая речь 2 «x»secret» (8)\n" +
            prefix + "заказ записи 3 «x\rsecret\ry» (10)\n" +
            prefix + "пауза\n")
        TtsLog.install(file)
        TtsLog.add("RA", "длина=18")
        TtsLog.awaitWrites()
        assertEquals(2, TtsLog.lines().size)
        assertTrue(TtsLog.lines().first().endsWith("пауза"))
        assertTrue(TtsLog.lines().last().endsWith("длина=18"))
        assertTrue(file.readLines() == TtsLog.lines())
        TtsLog.install(file)
        TtsLog.clear()
        TtsLog.awaitWrites()
        assertTrue(TtsLog.lines().isEmpty())
        assertTrue(!file.exists())
    }
}
