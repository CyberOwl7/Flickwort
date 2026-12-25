// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LateReportTest {
    /** The app starts with [selected] characters selected, and tells about each change [delay] changes later. */
    private fun type(selected: Int, changes: List<Int>, delay: Int) {
        val cursor = CursorTracker()
        cursor.start(selected)
        assertTrue(cursor.onReport(selected, selected, 0, selected))
        val reports = ArrayDeque<List<Int>>()
        var start = 0
        var end = selected
        fun report() = reports.removeFirst().let { (oldStart, oldEnd, position) ->
            assertFalse(cursor.onReport(oldStart, oldEnd, position, position), "delay $delay: $oldStart,$oldEnd to $position")
        }
        for (change in changes) {
            cursor.moveBy(change)
            reports += listOf(start, end, end + change)
            end += change
            start = end
            if (reports.size > delay) report()
        }
        while (reports.isNotEmpty()) report()
        assertTrue(cursor.onReport(end, end, end - 2, end - 2)) // the user moves it
    }

    @Test fun `a move to a place that the app never reported is noticed`() {
        var now = 0L
        val cursor = CursorTracker { now }
        cursor.start(3)
        for (change in listOf(1, 1, -1, -1)) cursor.moveBy(change) // the app only tells that nothing changed
        now += 3000
        assertTrue(cursor.onReport(3, 3, 5, 5))
    }

    @Test fun `typing over a selection is not a move, however late the app reports it`() {
        for (delay in 0..6) type(selected = 20, changes = listOf(-20) + List(9) { 1 }, delay)
    }

    @Test fun `deleting and typing on is not a move, however late the app reports it`() {
        for (delay in 0..8) type(selected = 5, changes = listOf(-4, 1, 1, 1, -1, -1, 1, 5, -3, -1, 1, 1), delay)
    }
}
