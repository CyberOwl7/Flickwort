// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class FixTest {
    private val field = CursorField("I recieve it an is ok")
    private val session = TypingSession(field, GlideEngine(), suggests = true)
    private val word = TextChange(2, 9, "receive")
    private val all = listOf(word, TextChange(12, 12, ","), TextChange(13, 15, "and it"))

    @Test fun `a fix replaces the mistake and nothing else`() {
        session.fix(listOf(word))
        assertEquals("I receive it an is ok", field.text)
        assertEquals(field.text.length, field.end)
        assertFalse(field.hasSelection())
    }

    @Test fun `several are taken back at once`() {
        session.fix(all)
        assertEquals("I receive it, and it is ok", field.text)
        assertEquals(field.text.length, field.end)
        session.undo()
        assertEquals("I recieve it an is ok", field.text)
        assertFalse(session.canUndo)
    }

    @Test fun `what was typed before can still be undone after that`() {
        session.type(Touch(0f, 0f, 0, '!'))
        session.fix(all)
        session.undo()
        assertEquals("I recieve it an is ok!", field.text)
        session.undo()
        assertEquals("I recieve it an is ok", field.text)
    }

    @Test fun `something can be only too much`() {
        session.fix(listOf(TextChange(9, 12, "")))
        assertEquals("I recieve an is ok", field.text)
        session.undo()
        assertEquals("I recieve it an is ok", field.text)
    }

    @Test fun `the cursor stays at the same words`() {
        for ((cursor, expected) in listOf(0 to 0, 2 to 2, 9 to 9, 12 to 12, 13 to 14, 18 to 23)) {
            field.select(cursor, cursor)
            session.finish()
            session.fix(all)
            assertEquals(expected, field.end, "from $cursor")
            session.undo()
        }
    }

    @Test fun `a word that is being typed is finished first`() {
        session.type(Touch(0f, 0f, 0, 's'))
        session.fix(listOf(word))
        assertEquals("I receive it an is oks", field.text)
        assertFalse(session.isInWord)
    }
}
