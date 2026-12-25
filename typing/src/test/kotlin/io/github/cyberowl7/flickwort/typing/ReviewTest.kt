// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviewTest {
    private val field = CursorField("I recieve it")
    private val session = TypingSession(field, GlideEngine(), suggests = true)

    private fun review() = session.review(2, 9, listOf("receive", "relieve", "received", "revive"))

    @Test fun `picking a word replaces the mistake and nothing else`() {
        review()
        assertTrue(session.isReviewing)
        assertEquals(listOf("receive", "relieve", "received"), session.suggestions)
        assertEquals("recieve", field.selectedText())
        session.pick("receive")
        assertEquals("I receive it", field.text)
        assertEquals(9, field.end)
        assertFalse(session.isReviewing)
        assertEquals(emptyList(), session.suggestions)
    }

    @Test fun `a replaced mistake can be brought back`() {
        review()
        session.pick("receive")
        session.undo()
        assertEquals("I recieve it", field.text)
    }

    @Test fun `typing replaces the mistake as well`() {
        review()
        session.type(Touch(0f, 0f, 0, 'g'))
        assertFalse(session.isReviewing)
        assertEquals("I g it", field.text)
    }

    @Test fun `a word that is being typed is finished first`() {
        session.type(Touch(0f, 0f, 0, 's'))
        review()
        session.pick("receive")
        assertEquals("I receive its", field.text)
        session.endReview(field.text.length)
        assertEquals(13, field.end)
    }
}
