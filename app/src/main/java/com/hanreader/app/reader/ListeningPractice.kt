package com.hanreader.app.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class ListeningMode(val label: String) {
    CHECK("Самопроверка"), CONTINUOUS("Без текста"), ECHO("За диктором")
}

/** One visit to one chapter. Neither hearing a fragment nor showing it grades a card.
 * Keep fragment boundaries stable even if the user switches voice mid-session. */
internal class ListeningPractice(val fragments: List<Spoken>, start: Int) {
    init { require(start in fragments.indices) }

    var mode by mutableStateOf(ListeningMode.CHECK)
        private set
    var pause by mutableIntStateOf(5)
        private set
    var loop by mutableStateOf<IntRange?>(null)
        private set
    var position by mutableIntStateOf(start)
        private set
    val current get() = fragments[position]
    private val played = IntArray(fragments.size)
    private val exposed = BooleanArray(fragments.size)
    var visible by mutableStateOf(false)
        private set
    var reviewing by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    var answer by mutableStateOf<Boolean?>(null)
        private set
    val canAnswer get() = mode == ListeningMode.CHECK && loop == null && finished && !visible && !exposed[position]
    val atEnd get() = position == fragments.lastIndex && loop == null
    val next get() = loop?.takeIf { position == it.last }?.first ?: (position + 1) % fragments.size
    val waitSeconds get() = when {
        mode == ListeningMode.ECHO -> pause
        loop?.last == position -> 1
        else -> 0
    }

    fun enter(index: Int) {
        require(index in fragments.indices)
        position = index
        finished = false
        reviewing = false
        answer = null
        visible = mode == ListeningMode.ECHO
        if (visible) exposed[position] = true
    }

    /** Replay a revealed phrase once, even in echo/continuous mode. The repeat button
     * stays blind until the learner leaves this phrase or deliberately starts a loop. */
    fun restart(index: Int, withoutText: Boolean) {
        if (!withoutText && (!reviewing || loop != null || index != position)) return enter(index)
        require(index == position && exposed[index])
        loop = null
        reviewing = true
        visible = false
        finished = false
        // Keep the original answer and exposure. A replay is never another assessment.
    }

    fun completed() {
        if (finished) return
        played[position]++
        finished = true
    }

    fun select(value: ListeningMode) {
        mode = value
        loop = null
        enter(position)
    }

    fun setDelay(seconds: Int) {
        require(seconds in DELAYS)
        pause = seconds
    }

    fun loopLast(count: Int) {
        require(count in 1..position + 1)
        loop = position - count + 1..position
    }

    fun cancelLoop() { loop = null }

    fun reveal() {
        exposed[position] = true
        visible = true
    }

    /** The result is a self-report about this listening visit, not a test of unseen material.
     * Returning to a previously revealed fragment cannot yield another unaided answer. */
    fun answer(understood: Boolean, record: (Spoken, Boolean, Int) -> Unit) {
        if (!canAnswer) return
        answer = understood
        reveal()
        record(current, understood, played[position] - 1)
    }

    companion object {
        val DELAYS = listOf(2, 3, 5, 8, 12)
    }
}
