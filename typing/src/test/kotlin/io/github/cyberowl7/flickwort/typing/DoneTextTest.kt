// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

class DoneTextTest {
    private val done = DoneText().apply {
        follow("Hallo")
        use("Hallo", "Hello", 5)
    }

    private fun rest(text: String) = text.drop(done.follow(text))

    @Test fun `only what is typed behind a translation is new`() {
        assertEquals("", rest("Hello"))
        assertEquals(" Wie", rest("Hello Wie"))
        assertEquals(" Wie geht", rest("Hello Wie geht"))
    }

    @Test fun `the translation can be changed`() {
        rest("Hello Wie")
        assertEquals(" Wie", rest("Heello Wie"))
        assertEquals(" Wie", rest("Hlo Wie"))
        assertEquals(" Wie", rest("Well, Hlo Wie"))
    }

    @Test fun `what is deleted across its end makes it shorter`() {
        rest("Hello Wie geht")
        assertEquals("", rest("Hel"))
        assertEquals("fe", rest("Helfe"))
    }

    @Test fun `undo brings everything back`() {
        assertEquals("Hallo", rest("Hallo"))
        assertEquals("Hallo du", rest("Hallo du"))
    }

    @Test fun `the next message is new`() {
        assertEquals("", rest(""))
        assertEquals("Hello", rest("Hello"))
    }

    @Test fun `another text is new`() {
        assertEquals("Was ist das", rest("Was ist das"))
        done.use("Was ist das", "What is that.", 13)
        assertEquals("Oder das.", rest("Oder das."))
    }

    @Test fun `several translations add up`() {
        rest("Hello Wie geht")
        done.use("Hello Wie geht", "Hello How are", 13)
        assertEquals("", rest("Hello How are"))
        assertEquals(" Wie geht", rest("Hello Wie geht"))
    }
}
