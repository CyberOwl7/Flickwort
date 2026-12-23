// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

/**
 * Tells cursor moves made by the user or the app apart from those that typing causes.
 *
 * Apps report the cursor late. While typing fast, reports about earlier letters arrive after later ones were sent.
 */
class CursorTracker {
    private var expected = UNKNOWN

    /** The field was opened with the cursor at [position], or -1 if the app doesn't say. */
    fun start(position: Int) {
        expected = position
    }

    /** Typing moved the cursor by [change] characters. */
    fun moveBy(change: Int) {
        if (expected != UNKNOWN) expected = (expected + change).coerceAtLeast(0)
    }

    /** Handles a report from the app. Returns true if something other than typing moved the cursor. */
    fun onReport(oldStart: Int, oldEnd: Int, start: Int, end: Int): Boolean {
        if (start == end) {
            if (start == expected) return false
            val isOnTheWay = expected != UNKNOWN && oldStart == oldEnd &&
                (start.toLong() - oldStart) * (expected.toLong() - start) > 0
            if (isOnTheWay) return false
        }
        expected = end
        return true
    }

    private companion object {
        const val UNKNOWN = -1
    }
}
