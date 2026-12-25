// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * Tells cursor moves made by the user or the app apart from those that typing causes.
 *
 * Apps report the cursor late. While typing fast, reports about earlier letters arrive after later ones were sent.
 *
 * @param now a clock in milliseconds
 */
class CursorTracker(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** The cursor, or a selection that ends [at] a position. */
    private class Position(val at: Int, val sinceMs: Long, val start: Int = at)

    /** Where typing has put the cursor, since the last report. The last one is where it should end up. */
    private val expected = ArrayDeque<Position>()

    /** Where the cursor or the end of the selection should be by now, or null if the app doesn't say. */
    val position get() = expected.lastOrNull()?.at

    /** The field was opened with the cursor at [position], or -1 if the app doesn't say. */
    fun start(position: Int) {
        expected.clear()
        if (position >= 0) expected += Position(position, now())
    }

    /** Typing moved the cursor by [change] characters. */
    fun moveBy(change: Int) {
        val last = expected.lastOrNull() ?: return
        expected += Position((last.at + change).coerceAtLeast(0), now())
        if (expected.size > MOST) expected.removeFirst()
    }

    /** The keyboard itself selected the text from [start] to [end], or put the cursor there if they are the same. */
    fun select(start: Int, end: Int) {
        expected += Position(end, now(), start)
        if (expected.size > MOST) expected.removeFirst()
    }

    /** Handles a report from the app. Returns true if something other than typing moved the cursor. */
    fun onReport(oldStart: Int, oldEnd: Int, start: Int, end: Int): Boolean {
        // apps can skip positions, and later the user may well move the cursor to one of those
        while (expected.size > 1 && now() - expected.first().sinceMs > LATEST_MS) expected.removeFirst()
        val index = expected.indexOfFirst { it.start == start && it.at == end }
        if (index >= 0) {
            // still counts, because the app can report the same position again
            repeat(index) { expected.removeFirst() }
            return false
        }
        if (start == end) {
            // apps can also report steps in between, such as half of a word that was replaced
            val last = expected.lastOrNull()?.at?.toLong()
            if (last != null && oldStart == oldEnd && (start.toLong() - oldStart) * (last - start) > 0) return false
        }
        start(end)
        return true
    }

    private companion object {
        /** How many late reports to be ready for. */
        const val MOST = 100
        const val LATEST_MS = 1500
    }
}
