// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** Decides whether the next letter is a capital. */
class Shift {
    enum class State { OFF, ONCE, LOCKED }

    var state = State.OFF
        private set
    private var chosenByUser = false
    private var lastTapMs = Long.MIN_VALUE

    val isOn get() = state != State.OFF

    /** Whether it is on because the user wants it, and not because a sentence starts here. */
    val isChosen get() = state == State.LOCKED || state == State.ONCE && chosenByUser

    /** The shift key was tapped. Two quick taps lock it. */
    fun tap(timeMs: Long) {
        val isDoubleTap = lastTapMs != Long.MIN_VALUE && timeMs - lastTapMs <= DOUBLE_TAP_MS
        state = when {
            state == State.LOCKED -> State.OFF
            isDoubleTap -> State.LOCKED
            state == State.ONCE -> State.OFF
            else -> State.ONCE
        }
        lastTapMs = if (state == State.LOCKED) Long.MIN_VALUE else timeMs
        chosenByUser = true
    }

    /** A character was typed, so a single shift is used up. */
    fun onTyped() {
        chosenByUser = false
        lastTapMs = Long.MIN_VALUE
        if (state == State.ONCE) state = State.OFF
    }

    /** Follows what the text field wants at the cursor, unless the user has just chosen something else. */
    fun follow(wantsCapital: Boolean) {
        if (state == State.LOCKED || chosenByUser) return
        state = if (wantsCapital) State.ONCE else State.OFF
    }

    fun reset() {
        state = State.OFF
        chosenByUser = false
        lastTapMs = Long.MIN_VALUE
    }

    private companion object {
        const val DOUBLE_TAP_MS = 350
    }
}
