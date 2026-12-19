package com.hanreader.app.reader

import org.junit.Assert.*
import org.junit.Test

class TransferScenariosTest {
    private fun checkOptions(id: String, options: List<String>, correct: String) {
        assertEquals(id, 3, options.size)
        assertEquals(id, 3, options.map { it.trim().lowercase() }.distinct().size)
        assertEquals(id, 1, options.count { it == correct })
        assertTrue(id, options.all { it == it.trim() && it.any { c -> c in 'А'..'я' } })
    }

    @Test fun everySenseHasANewSceneAndTwoIndependentChoiceSets() {
        val bank = TransferBank.all
        assertTrue(bank.size >= 32)
        val texts = bank.flatMap { listOf(it.first.text, it.practice.text, it.delayed.text) }.toMutableSet()
        val questions = bank.flatMap { listOf(it.practice.question, it.delayed.question) }.toMutableSet()
        for (item in bank) {
            val id = item.id
            val task = transferScenario(id)
            assertEquals(id, task, transferScenario(id))
            val scene = task.scene
            assertTrue(id, texts.add(scene.text))
            assertTrue(id, questions.add(scene.question) && scene.question.endsWith("?"))
            assertTrue(id, scene.translation.any { it in 'А'..'я' })
            assertTrue(id, scene.focus.lowercase() in item.keys)
            assertTrue(id, scene.focus.isNotBlank() && scene.focus in scene.text)
            assertEquals(id, scene.text.indexOf(scene.focus), scene.text.lastIndexOf(scene.focus))
            assertTrue(id, scene.text.replace(scene.focus, "").any { it.isLetter() })
            assertFalse(id, '[' in scene.text || ']' in scene.text)
            checkOptions(id, scene.choices, scene.correct)
            checkOptions(id, task.choices, task.meaning)
            assertTrue(id, task.choices.none { it in item.choices || it in scene.choices })
        }
    }

    @Test fun productionHasItsOwnRussianPromptAndFullTargetLanguageExample() {
        val prompts = mutableSetOf<String>()
        val examples = mutableSetOf<String>()
        for (item in TransferBank.all) {
            val id = item.id
            val task = transferScenario(id)
            assertTrue(id, prompts.add(task.prompt) && task.prompt.any { it.isLetter() })
            assertTrue(id, task.prompt.filter { it.isLetter() }.all { it in 'А'..'я' || it in "Ёё" })
            assertTrue(id, item.keys.none { it in task.prompt.lowercase() })
            assertTrue(id, examples.add(task.example) && task.example.last() in ".?!。？！")
            assertTrue(id, item.keys.any { it in task.example.lowercase() })
            assertFalse(id, task.example.any { it in 'А'..'я' || it in "[]" })
            assertTrue(id, task.example !in listOf(item.first.text, item.practice.text, item.delayed.text, task.scene.text))
            assertNotEquals(id, task.prompt, task.scene.translation)
        }
    }

    @Test fun contrastiveReadingsAndDirectionOfTransferArePreserved() {
        fun check(id: String, focus: String, right: String, wrong: String) {
            val scene = transferScenario(id).scene
            assertEquals(id, focus, scene.focus)
            assertEquals(id, right, scene.correct)
            assertTrue(id, wrong in scene.choices && wrong != scene.correct)
        }
        check("zh-postpone", "推迟", "В июне", "В апреле")
        check("zh-give-back", "还", "Отдал владельцу", "Взял у владельца")
        check("en-collect", "picked up", "Забрал Джо", "Высадил Джо")
        check("en-decline", "turned down", "Отказался от картины", "Согласился взять картину")
        check("es-lack", "faltan", "Нужно ещё три", "Три лишних")
        check("es-lend", "presta", "Даёт на время", "Дарит")
        check("es-realize", "nos dimos cuenta", "Только тогда поняли, что его закрыли", "Уже час знали, что его закрыли")
        check("ja-borrow", "借りる", "Взять на время", "Вернуть")
        check("ja-first-day", "一日", "Первого числа", "Последнего числа")
    }
}
