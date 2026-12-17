package com.hanreader.app.es

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.assertEquals
import org.junit.Test

class EsNarrativeTest {
    private val engine = EsEngineTest.load()
    private fun check(text: String, word: String, expected: String) {
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        val i = tokens.indexOfFirst { it.text == word }
        val token = tokens[i]
        assertEquals(text, expected, engine.glossShort(word, token.pinyin))
        val entry = engine.cardAnalyses(tokens, text, i, i).first().entry
        assertEquals(text, expected, engine.senses(entry).first())
    }

    @Test fun placesAndPeople() {
        check("El casco viejo de la ciudad tiene dos plazas.", "casco", "исторический центр")
        check("Los vecinos saludan al portero.", "portero", "консьерж")
        check("El principal impulsor del festival llegó.", "impulsor", "движущая сила")
        check("La mesa vecina está libre.", "vecina", "соседний")
    }

    @Test fun objectsAndActions() {
        check("Ana tocaba el saxofón.", "tocaba", "играть на инструменте")
        check("El viento deshacía lentamente la niebla.", "deshacía", "рассеивать")
        check("Vendí una pieza de anticuario.", "pieza", "антикварный предмет")
        check("Vimos una escuadra de barcos.", "escuadra", "эскадра")
        check("Lee la primera página.", "primera", "первый")
        check("Los resultados arrojados por el estudio son positivos.", "arrojados", "полученный")
    }

    @Test fun shortWordsAndClauses() {
        check("Quería que se lo contara.", "contara", "рассказывать")
        check("Ella se le acercó.", "acercó", "приближаться")
        check("Eso no los convertía en amigos.", "los", "их")
        check("Declararon en su contra.", "en", "против")
        check("Lo dejó con la palabra en la boca.", "boca", "не дав договорить")
        check("Revisó las llamadas y las de los vecinos.", "de", "от")
    }

    @Test fun literalSenses() {
        check("El portero detuvo el penalti.", "portero", "вратарь")
        check("El casco viejo tiene una grieta.", "casco", "шлем")
        check("Ella tocaba la pared.", "tocaba", "трогать")
        check("El vecino canta.", "vecino", "сосед")
        check("El mecánico cambió una pieza.", "pieza", "деталь")
    }
}
