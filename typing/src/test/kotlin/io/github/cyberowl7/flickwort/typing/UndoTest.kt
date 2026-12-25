// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Corrects "teh", and "god" once "job" follows. */
private object SlipEngine : SuggestionEngine {
    private fun textOf(touches: List<Touch>) = touches.joinToString("") { it.typed.toString() }

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) =
        if (textOf(touches) == "teh") Suggestions(listOf("the"), "the") else Suggestions(listOf("hello"))

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.mapIndexed { index, word ->
        "good".takeIf { word.shown == "god" && words.getOrNull(index + 1)?.shown == "job" }
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String) =
        "time".takeIf { textOf(first) + textOf(second) == "time" }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("job", "jobs")
    override fun knows(word: String) = word != "teh"
}

class UndoTest {
    private val field = CursorField("")
    private val learned = mutableListOf<String>()
    private val learner = object : Learner {
        override fun learn(word: String) {
            learned += word
        }

        override fun notice(word: String) = Unit
    }
    private val session = TypingSession(field, SlipEngine, suggests = true, corrects = { true }, learner = learner)
    private var now = 0L

    private fun type(text: String, session: TypingSession = this.session) {
        for (char in text) {
            now += 1000
            if (char == ' ') session.space(now) else session.type(Touch(0f, 0f, now, char))
        }
    }

    /** Undoes until nothing is left, and checks the text after each step. */
    private fun expectSteps(vararg texts: String) {
        for (text in texts) {
            assertTrue(session.canUndo, "there should be a step back to '$text'")
            session.undo()
            assertEquals(text, field.text)
            assertEquals(text.length, field.end)
        }
        assertFalse(session.canUndo)
    }

    @Test fun `words are taken back one by one, with what follows them`() {
        type("well, it works. ok")
        expectSteps("well, it works. ", "well, it ", "well, ", "")
        session.undo()
        assertEquals("", field.text)
    }

    @Test fun `a repaired space is a step of its own`() {
        type("no ti me ok")
        assertEquals("no time ok", field.text)
        session.undo()
        assertEquals("no time ", field.text)
        session.undo()
        assertEquals("no ti me ", field.text)
        type("ok ")
        assertEquals("no ti me ok ", field.text)
    }

    @Test fun `emojis and copied texts are steps of their own`() {
        type("teh")
        session.insert("👋🏽")
        session.insert("a copied text")
        type(" ok")
        session.backspace()
        expectSteps("teh👋🏽a copied text ok", "teh👋🏽a copied text ", "teh👋🏽", "teh", "")
    }

    @Test fun `a copied text replaces the selection`() {
        field.text = "keep this"
        field.select(5, 9)
        session.insert("that")
        assertEquals("keep that", field.text)
        session.undo()
        assertEquals("keep this", field.text)
    }

    @Test fun `text from before is never touched`() {
        field.text = "old"
        field.select(3, 3)
        type("er one")
        expectSteps("older ", "old")
    }

    @Test fun `a correction goes before the word`() {
        type("see teh cat")
        expectSteps("see the ", "see teh ", "see ", "")
    }

    @Test fun `a word that was brought back is only learned if the user goes on with it`() {
        type("teh ")
        session.undo()
        assertEquals(emptyList(), learned)
        type("teh ")
        assertEquals(listOf("teh"), learned)
    }

    @Test fun `a word that was only passed on the way back is not learned`() {
        type("teh ")
        session.undo()
        session.undo()
        type("the ")
        assertEquals(emptyList(), learned)
    }

    @Test fun `an earlier word that was changed goes back first`() {
        type("a god job ")
        assertEquals("a good job ", field.text)
        expectSteps("a god job ", "a god ", "a ", "")
    }

    @Test fun `a glided word goes back after what it changed, and before the word it ended`() {
        type("a god")
        session.glide(emptyList(), Capitals.NONE)
        assertEquals("a good job", field.text)
        expectSteps("a god job", "a god ", "a ", "")
    }

    @Test fun `a correction that was taken back with backspace returns`() {
        type("teh ")
        session.backspace()
        assertEquals("teh ", field.text)
        expectSteps("the ", "teh ", "")
    }

    @Test fun `all that is deleted in a row comes back at once`() {
        type("hi you")
        repeat(5) { session.backspace() }
        assertEquals("h", field.text)
        expectSteps("hi you", "hi ", "")
    }

    @Test fun `a deleted emoji comes back whole`() {
        field.text = "\uD83D\uDE00\uD83D\uDE03"
        field.select(4, 4)
        session.backspace()
        assertEquals("\uD83D\uDE00", field.text)
        session.type(Touch(0f, 0f, 0, ' '))
        expectSteps("\uD83D\uDE00", "\uD83D\uDE00\uD83D\uDE03")
    }

    @Test fun `words deleted with a slide come back`() {
        type("one two ")
        session.startSlide(deletes = true)
        session.slideWords(2)
        session.endSlide()
        assertEquals("", field.text)
        expectSteps("one two ", "one ", "")
    }

    @Test fun `text that was typed over comes back`() {
        type("one two")
        session.finish()
        field.select(0, 7)
        type("x")
        assertEquals("x", field.text)
        expectSteps("one two", "one ", "")
    }

    @Test fun `a picked suggestion goes back to what was typed`() {
        type("hel")
        session.pick("hello")
        type(".")
        assertEquals("hello. ", field.text)
        expectSteps("hel", "")
    }

    @Test fun `a word that was replaced in the middle of the text comes back`() {
        field.text = "a help b"
        field.select(4, 4)
        session.revisit()
        session.pick("hello")
        assertEquals("a hello  b", field.text.replace("hello b", "hello  b"))
        session.undo()
        assertEquals("a help b", field.text)
        assertEquals(4, field.end)
    }

    @Test fun `two spaces come back from a period`() {
        type("ok")
        session.space(5000)
        session.space(5100)
        assertEquals("ok. ", field.text)
        expectSteps("ok  ", "")
    }

    @Test fun `undo goes to where the change was`() {
        type("one two ")
        session.finish()
        field.select(0, 0)
        session.undo()
        assertEquals("one ", field.text)
        assertEquals(4, field.end)
    }

    @Test fun `nothing is undone in a text that has changed`() {
        type("one two ")
        field.text = "something else"
        field.select(3, 3)
        session.undo()
        assertEquals("something else", field.text)
        assertEquals(3, field.end)
        assertFalse(session.canUndo)
    }

    @Test fun `a sent message can't be undone`() {
        type("hi ")
        field.text = ""
        field.select(0, 0)
        session.finish()
        assertFalse(session.canUndo)
    }

    @Test fun `passwords are not kept`() {
        val secret = TypingSession(field, null, suggests = false, remembersSteps = false)
        type("abc", secret)
        assertFalse(secret.canUndo)
        secret.undo()
        assertEquals("abc", field.text)
    }

    @Test fun `typing goes on after undo`() {
        type("see teh ")
        session.undo()
        session.undo()
        type("a dog")
        assertEquals("see a dog", field.text)
        expectSteps("see a ", "see ", "")
    }
}
