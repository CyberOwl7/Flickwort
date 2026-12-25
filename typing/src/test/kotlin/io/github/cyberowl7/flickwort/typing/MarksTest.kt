// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

/** Knows the word "you", and corrects "yuo". */
private object YouEngine : SuggestionEngine {
    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) =
        if (touches.joinToString("") { it.typed.toString() } == "yuo") Suggestions(listOf("you"), "you") else Suggestions(listOf("you"))

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.map { null }
    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("you")
    override fun knows(word: String) = word != "yuo"
}

class MarksTest {
    private val field = CursorField("")
    private val asked = mutableListOf<String>()
    private val session = TypingSession(
        field, YouEngine, suggests = true, corrects = { true },
        isQuestion = {
            asked += it
            it.endsWith("how are you") || it.endsWith("what is node")
        },
    )
    private var now = 0L

    private fun type(text: String) {
        for (char in text) {
            now += 1000
            if (char == ' ') session.space(now) else session.type(Touch(0f, 0f, now, char))
        }
    }

    @Test fun `a period behind a question becomes a question mark`() {
        type("Hello how are you. Fine.")
        assertEquals("Hello how are you? Fine.", field.text)
        assertEquals(listOf("Hello how are you", "Hello how are you? Fine"), asked)
    }

    @Test fun `only the period key does that`() {
        type("how are you! how are you, how are you ")
        session.newLine()
        assertEquals("how are you! how are you, how are you \n", field.text)
        assertEquals(emptyList(), asked)
    }

    @Test fun `two quick spaces can also make a question mark`() {
        type("how are you ")
        session.space(now + 200)
        assertEquals("how are you? ", field.text)
        session.backspace()
        assertEquals("how are you. ", field.text)
    }

    @Test fun `the corrected text is looked at`() {
        type("how are yuo.")
        assertEquals("how are you?", field.text)
        session.backspace()
        assertEquals("how are you.", field.text)
        session.backspace()
        assertEquals("how are yuo.", field.text)
    }

    @Test fun `backspace brings the period back and then deletes it`() {
        type("how are you.")
        session.backspace()
        assertEquals("how are you.", field.text)
        type(" ok")
        assertEquals("how are you. ok", field.text)
        repeat(4) { session.backspace() }
        assertEquals("how are you", field.text)
    }

    @Test fun `undo brings the period back first`() {
        type("how are you.")
        session.undo()
        assertEquals("how are you.", field.text)
        session.undo()
        assertEquals("how are ", field.text)
    }

    @Test fun `works behind picked and glided words`() {
        type("how are y")
        session.pick("you")
        type(".")
        assertEquals("how are you? ", field.text)
        type("how are ")
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        type(".")
        assertEquals("how are you? how are you?", field.text)
    }

    @Test fun `more periods or letters show that the sentence goes on`() {
        type("how are you...")
        assertEquals("how are you...", field.text)
        type(" what is node.js")
        assertEquals("how are you... what is node.js", field.text)
        session.pick("you")
        type("how are y")
        session.pick("you")
        type("...")
        assertEquals("...", field.text.trim().takeLast(3))
    }

    @Test fun `another mark stays behind the question mark`() {
        type("how are you.!")
        assertEquals("how are you?!", field.text)
    }

    @Test fun `periods behind nothing are never looked at`() {
        type(". ")
        type("..")
        assertEquals(". ..", field.text)
        assertEquals(emptyList(), asked)
    }
}
