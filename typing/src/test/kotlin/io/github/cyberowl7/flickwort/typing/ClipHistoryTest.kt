// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

class ClipHistoryTest {
    private val history = ClipHistory()

    private fun expect(vararg texts: String) = assertEquals(texts.toList(), history.clips.map { it.text })

    @Test fun `the latest comes first and only once`() {
        history.add("one", 1)
        history.add("two", 2)
        history.add("one", 3)
        history.add("  \n", 4)
        expect("one", "two")
    }

    @Test fun `texts are forgotten after an hour unless they are pinned`() {
        history.add("early", 0)
        history.add("pinned", 0)
        history.add("late", 1000)
        history.setPinned("pinned", true, 10)
        assertEquals(ClipHistory.LIFETIME_MS, history.nextExpiryMs)
        history.expire(ClipHistory.LIFETIME_MS)
        expect("pinned", "late")
        history.expire(ClipHistory.LIFETIME_MS + 1000)
        expect("pinned")
        assertEquals(null, history.nextExpiryMs)
    }

    @Test fun `letting go of a pinned text leaves it for an hour`() {
        history.setPinned("text", true, 0)
        history.setPinned("text", false, 5000)
        history.expire(ClipHistory.LIFETIME_MS)
        expect("text")
        history.expire(ClipHistory.LIFETIME_MS + 5000)
        expect()
    }

    @Test fun `copying a pinned text again keeps it pinned`() {
        history.setPinned("text", true, 0)
        history.add("text", 1)
        history.removeUnpinned()
        expect("text")
    }

    @Test fun `only so many and not too long ones are remembered`() {
        history.setPinned("pinned", true, 0)
        repeat(ClipHistory.MOST + 5) { history.add("$it", it.toLong()) }
        history.add("x".repeat(ClipHistory.LONGEST + 1), 100)
        assertEquals(ClipHistory.MOST + 1, history.clips.size)
        assertEquals("${ClipHistory.MOST + 4}", history.clips[1].text)
    }

    @Test fun `only pinned texts are stored, whatever is in them`() {
        val texts = listOf("two\nlines\n", "C:\\new\\\\n", "\\", "😀 plain")
        texts.reversed().forEach { history.setPinned(it, true, 0) }
        history.add("secret", 1)
        val restored = ClipHistory()
        restored.add("copied meanwhile", 1)
        restored.restorePinned(history.storedPinned)
        assertEquals(texts + "copied meanwhile", restored.clips.map { it.text })
        restored.restorePinned("")
        assertEquals(5, restored.clips.size)
    }
}
