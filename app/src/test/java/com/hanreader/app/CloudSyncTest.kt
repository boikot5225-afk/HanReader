package com.hanreader.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class CloudSyncTest {
    @Test fun reproducibleArchiveAndSettings() {
        val dir = Files.createTempDirectory("cloudsync").toFile()
        try {
            val appearance = """{"ADAPTIVE.pinyin":"UNKNOWN","ADAPTIVE.restoreFailedReading":true,"highContrastHints":true,"glossFade":true,"lineSpacing":1.2,"fontSize":22}"""
            validateAppearance(appearance)
            val backup = Backup(0,emptyList(),emptyList(),emptyList(),appearanceJson=appearance)
            fun make() = ByteArrayOutputStream().also { BackupArchive.write(it,backup,dir) }.toByteArray()
            val bytes = make()
            assertArrayEquals(bytes,make())
            assertEquals(appearance,BackupArchive.read(bytes.inputStream(),dir.resolve("test")).appearanceJson)
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",digest48("abc".toByteArray()))
        } finally { dir.deleteRecursively() }
    }

    @Test fun preferencesCannotOptIntoCloudOrChangeType() {
        for (input in listOf("""{"auto":true}""","""{"token":"secret"}""","""{"fontSize":"22"}""",
            """{"ADAPTIVE.fontSize":2}""","""{"highContrastHints":1}""","""{"brightness":200}""","""{"pinyin":false}""")) {
            assertThrows(IllegalArgumentException::class.java) { validateAppearance(input) }
        }
    }
}
