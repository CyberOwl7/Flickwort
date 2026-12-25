// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

/** Typing into the emoji search, which is a session without suggestions in a field of the keyboard. */
class SearchTypingTest {
    private val field = OwnField()
    private val session = TypingSession(
        field, GlideEngine(listOf("blaues"), listOf("Herz")), suggests = false, glides = true, remembersSteps = false, spacing = Spacing.WORDS,
    )

    private fun type(text: String) = text.forEach { if (it == ' ') session.space(0) else session.type(Touch(0f, 0f, 0, it)) }

    @Test fun `types and deletes letters`() {
        type("red hart")
        repeat(3) { session.backspace() }
        type("eart")
        assertEquals("red heart", field.text)
        repeat(20) { session.backspace() }
        assertEquals("", field.text)
    }

    @Test fun `glides words with spaces between them`() {
        val path = listOf(PathPoint(0f, 0f, 0), PathPoint(9f, 9f, 99))
        session.glide(path, Capitals.NONE)
        session.glide(path, Capitals.NONE)
        assertEquals("blaues Herz", field.text)
        session.backspace()
        assertEquals("blaues ", field.text)
        type("h")
        assertEquals("blaues h", field.text)
    }

    @Test fun `slides move the cursor and delete words`() {
        type("blue car")
        session.startSlide()
        session.slideCursor(-3)
        session.endSlide()
        type("s")
        assertEquals("blue scar", field.text)
        session.startSlide(deletes = true)
        session.slideWords(1)
        session.endSlide()
        assertEquals("blue car", field.text)
    }
}
