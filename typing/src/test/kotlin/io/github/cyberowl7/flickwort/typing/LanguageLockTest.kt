// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanguageLockTest {
    private val lock = LanguageLock()

    private fun write(text: String) = text.split(' ').forEach { lock.write(it) }

    @Test fun `needs a few words`() {
        write("wir")
        assertNull(lock.text)
        write("treffen")
        assertEquals("wir treffen", lock.text)
    }

    @Test fun `counts a word once, however often it changes`() {
        write("wir treffen und")
        lock.write("uns", old = "und")
        assertEquals("wir treffen uns", lock.text)
        lock.takeBack("uns")
        assertEquals("wir treffen", lock.text)
        write("one two three four five six")
        lock.write("they", old = "wir") // too long ago, so that is another "wir"
        assertEquals("wir treffen one two three four five six they", lock.text)
    }

    @Test fun `stays until the keyboard closes`() {
        write("wir treffen uns")
        assertTrue(lock.settle(Language.GERMAN))
        assertFalse(lock.settle(Language.ENGLISH))
        write("see you later then")
        assertNull(lock.text)
        assertEquals(Language.GERMAN, lock.language)
        lock.release()
        assertNull(lock.language)
        assertFalse(lock.settle(Language.GERMAN)) // the answer to what was written before
    }

    @Test fun `the user has the last word`() {
        write("wir treffen uns")
        lock.pick(Language.ENGLISH)
        assertFalse(lock.settle(Language.GERMAN))
        lock.pick(Language.GERMAN)
        assertEquals(Language.GERMAN, lock.language)
    }

    @Test fun `hears of the words of a session as they are in the text`() {
        val session = TypingSession(OwnField(), null, suggests = true, language = lock)
        var now = 0L
        "one two three ".forEach { now += 1000; if (it == ' ') session.space(now) else session.type(Touch(0f, 0f, now, it)) }
        assertEquals("one two three", lock.text)
    }
}
