package com.hanreader.app.reader

import org.junit.Assert.*
import org.junit.Test

class TransferBankTest {
    @Test fun stableIdentifiersResolveToOneSenseAndLanguage() {
        val tags = setOf("zh-CN", "en-US", "es-ES", "ja-JP")
        val bank = TransferBank.all
        assertEquals(tags, bank.map { it.language }.toSet())
        assertEquals(bank.size, bank.distinctBy { it.id }.size)
        for (language in tags) {
            val items = TransferBank.forLanguage(language)
            assertTrue(language, items.size >= 8)
            assertEquals(bank.filter { it.language == language }, items)
            for (item in items) {
                assertTrue(item.id, item.id.matches(Regex("[a-zA-Z0-9_-]{1,48}")))
                assertTrue(item.id, item.id.startsWith(language.take(2) + "-"))
                assertEquals(item, TransferBank.byId(item.id))
            }
        }
        assertNull(TransferBank.byId("unknown"))
        assertTrue(TransferBank.forLanguage("unknown").isEmpty())
    }

    private fun assertChoices(id: String, choices: List<String>, correct: String) {
        assertEquals(id, 3, choices.size)
        assertTrue(id, choices.all { it.isNotBlank() && it == it.trim() })
        assertEquals(id, choices.size, choices.distinctBy { it.lowercase() }.size)
        assertEquals(id, 1, choices.count { it == correct })
    }

    @Test fun practiceAndDelayedScenesAreDistinctAndHaveOneAnswer() {
        val texts = mutableSetOf<String>()
        val questions = mutableSetOf<String>()
        for (item in TransferBank.all) {
            val id = item.id
            assertChoices(id, item.choices, item.meaning)
            assertTrue(id, item.synonyms.isNotEmpty())
            assertTrue(id, item.synonyms.all { it.isNotBlank() && it !in item.choices })
            assertTrue(id, item.contrast.any { it in 'А'..'я' })
            assertTrue(id, item.reading.isNotBlank())
            assertTrue(id, item.word.lowercase() in item.keys)
            assertTrue(id, item.keys.all { it.isNotBlank() && it == it.trim().lowercase() })
            assertTrue(id, item.first.question.isEmpty() && item.first.choices.isEmpty() && item.first.correct.isEmpty())
            for (scene in listOf(item.first, item.practice, item.delayed)) {
                assertTrue(id, texts.add(scene.text))
                assertTrue(id, '[' !in scene.text && ']' !in scene.text)
                assertTrue(id, scene.focus.lowercase() in item.keys)
                assertTrue(id, scene.text.contains(scene.focus))
                assertEquals(id, scene.text.indexOf(scene.focus), scene.text.lastIndexOf(scene.focus))
                assertTrue(id, scene.text.removeRange(scene.text.indexOf(scene.focus),
                    scene.text.indexOf(scene.focus) + scene.focus.length).any { it.isLetter() })
                assertTrue(id, scene.translation.any { it in 'А'..'я' })
            }
            for (scene in listOf(item.practice, item.delayed)) {
                assertTrue(id, scene.question.endsWith("?") && questions.add(scene.question))
                assertChoices(id, scene.choices, scene.correct)
            }
        }
    }

    @Test fun headwordAndInflectedFormsRemainDiscoverable() {
        fun find(language: String, key: String) =
            TransferBank.forLanguage(language).single { key.lowercase() in it.keys }
        assertEquals("推迟", find("zh-CN", "推遲").word)
        assertEquals("huán", find("zh-CN", "还").reading)
        assertEquals("run out of", find("en-US", "Ran out of").word)
        assertEquals("tocar", find("es-ES", "te toca").word)
        assertEquals("間に合う", find("ja-JP", "間に合わなかった").word)
        assertEquals("ついたち", find("ja-JP", "一日").reading)
    }

    @Test fun reviewedScenesKeepTheirIntendedSenseAndOutcome() {
        fun entry(id: String) = requireNotNull(TransferBank.byId(id))
        val repayment = entry("zh-give-back").delayed
        assertTrue(repayment.text.contains("向我借了五十元"))
        assertEquals("30 юаней", repayment.correct)
        assertEquals("Нет, замена была вынужденной", entry("zh-have-to").delayed.correct)
        assertEquals("На открытом воздухе", entry("en-hold-event").practice.correct)
        assertEquals("Провести его", entry("en-hold-event").delayed.correct)
        assertEquals("Он в жёлтой футболке", entry("es-wear").delayed.correct)
        assertEquals("Найти ещё трёх игроков", entry("es-lack").delayed.correct)
        assertEquals("Мы заметили ошибку с сахаром", entry("es-realize").delayed.correct)
        assertEquals("あく", entry("ja-open").reading)
        assertTrue(entry("ja-open").practice.text.contains("ドアが開きます"))
        assertEquals("Выбрал капитана", entry("ja-decide").delayed.correct)
    }
}
