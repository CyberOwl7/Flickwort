// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A text field with the cursor at the end. */
private class FakeField(var text: String = "", private val sharesText: Boolean = true) : TextTarget {
    var composing = ""
    var selected = 0
    var backspacePresses = 0
    val all get() = text + composing

    private fun replaceSelection() {
        text = text.dropLast(selected)
        selected = 0
    }

    override fun commit(text: String) {
        replaceSelection()
        composing = ""
        this.text += text
    }

    override fun compose(text: String) {
        replaceSelection()
        composing = text
    }

    override fun finishComposing() {
        text += composing
        composing = ""
    }

    override fun textBefore(length: Int) = if (sharesText) all.takeLast(length) else ""
    override fun hasSelection() = selected > 0
    override fun deleteBefore(length: Int) {
        check(composing.isEmpty())
        text = text.dropLast(length)
    }

    override fun pressBackspace() {
        backspacePresses++
    }

    override fun batch(edits: () -> Unit) = edits()
}

private class FakeEngine(private vararg val words: String) : SuggestionEngine {
    val calls = mutableListOf<Pair<String, String>>()
    var lastTouches = emptyList<Touch>()
    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int): List<String> {
        lastTouches = touches.toList()
        calls += touches.joinToString("") { it.typed.toString() } to before
        return words.take(limit)
    }
}

class TypingSessionTest {
    private val field = FakeField()
    private val engine = FakeEngine("hello", "help", "held", "helm")
    private val session = TypingSession(field, engine, suggests = true)
    private var now = 0L

    private fun TypingSession.enter(text: String) = text.forEach {
        now += 1000
        if (it == ' ') space(now) else type(Touch(0f, 0f, now, it))
    }

    @Test fun `types words, spaces and symbols`() {
        session.enter("it's 5 (ok), done")
        assertEquals("it's 5 (ok), done", field.all)
    }

    @Test fun `suggests words but never changes what was typed`() {
        session.enter("helo")
        assertEquals(listOf("hello", "help", "held"), session.suggestions)
        session.enter(" ")
        assertEquals("helo ", field.all)
        assertTrue(session.suggestions.isEmpty())
    }

    @Test fun `does not suggest what is already typed`() {
        session.enter("help")
        assertEquals(listOf("hello", "held", "helm"), session.suggestions)
    }

    @Test fun `passes the text before the word to the engine`() {
        session.enter("oh he")
        assertEquals("he" to "oh ", engine.calls.last())
    }

    @Test fun `suggestions follow the case of the word`() {
        session.enter("Hel")
        assertEquals("Hello", session.suggestions.first())
        session.enter(" HEL")
        assertEquals("HELLO", session.suggestions.first())
        assertEquals("I'm", TypingSession.matchCase("I'm", "im"))
        assertEquals("GROẞ", TypingSession.matchCase("groß", "GRO"))
    }

    @Test fun `picking a suggestion adds a space that punctuation takes back`() {
        session.enter("hel")
        session.pick("hello")
        assertEquals("hello ", field.all)
        session.enter("!")
        assertEquals("hello! ", field.all)
        session.enter("?")
        assertEquals("hello!? ", field.all)
        session.enter("ok")
        assertEquals("hello!? ok", field.all)
    }

    @Test fun `punctuation leaves a typed space alone`() {
        session.enter("ok :)")
        assertEquals("ok :)", field.all)
    }

    @Test fun `two quick spaces make a period`() {
        session.enter("ok")
        session.space(10_000)
        session.space(10_200)
        assertEquals("ok. ", field.all)
        session.space(10_300)
        assertEquals("ok.  ", field.all)
    }

    @Test fun `two slow spaces stay spaces`() {
        session.enter("ok")
        session.space(10_000)
        session.space(12_000)
        assertEquals("ok  ", field.all)
    }

    @Test fun `backspace shortens the word and then the text before it`() {
        session.enter("a bc")
        repeat(3) { session.backspace() }
        assertEquals("a", field.all)
        assertFalse(session.isInWord)
        repeat(2) { session.backspace() }
        assertEquals("", field.all)
    }

    @Test fun `backspace deletes a whole emoji`() {
        for (emoji in listOf("😀", "é", "👍🏽", "🇩🇪", "👩‍👩‍👧")) {
            field.text = "x$emoji"
            session.backspace()
            assertEquals("x", field.all, emoji)
        }
    }

    @Test fun `backspace deletes the selection`() {
        field.text = "one two"
        field.selected = 3
        session.backspace()
        assertEquals("one ", field.all)
    }

    @Test fun `typing replaces the selection`() {
        field.text = "one two"
        field.selected = 3
        session.enter("six")
        assertEquals("one six", field.all)
    }

    @Test fun `backspace works in apps that keep their text to themselves`() {
        val field = FakeField(sharesText = false)
        TypingSession(field, engine, suggests = true).backspace()
        assertEquals(1, field.backspacePresses)
    }

    @Test fun `never shows a password to the engine`() {
        val session = TypingSession(field, engine, suggests = false)
        session.enter("hunter2")
        session.space(now + 1)
        session.space(now + 2)
        assertEquals("hunter2  ", field.text)
        assertTrue(engine.calls.isEmpty())
        assertTrue(session.suggestions.isEmpty())
        assertFalse(session.isInWord)
    }

    @Test fun `works before the engine is ready`() {
        TypingSession(field, null, suggests = true).enter("hi you")
        assertEquals("hi you", field.all)
    }

    @Test fun `switching languages keeps the word and looks for it on the new keys`() {
        val german = FakeEngine("Haus")
        val letters = KeyboardLayout(Page.LETTERS, 1100f, 400f, language = Language.GERMAN)
        session.enter("so Hzß")
        session.switchTo(german, letters)
        assertEquals("so Hzß", field.all)
        assertEquals("Hzß" to "so ", german.calls.single())
        assertEquals(listOf("Haus"), session.suggestions)
        for (touch in german.lastTouches) {
            assertEquals(touch.typed.lowercaseChar(), letters.keyAt(touch.x, touch.y).letter)
        }
        session.enter("e")
        assertEquals("so Hzße", field.all)
    }

    @Test fun `switching languages leaves taps alone that the new keys cannot explain`() {
        session.type(Touch(7f, 8f, 0, 'ä'))
        session.switchTo(engine, KeyboardLayout(Page.LETTERS, 1000f, 400f))
        assertEquals(listOf(Touch(7f, 8f, 0, 'ä')), engine.lastTouches)
        session.switchTo(null, null)
        assertTrue(session.suggestions.isEmpty())
        assertEquals("ä", field.all)
    }

    @Test fun `switching languages between words changes nothing`() {
        session.enter("hel")
        session.pick("hello")
        session.switchTo(engine, null)
        session.enter("!")
        assertEquals("hello! ", field.all)
    }

    @Test fun `finishing keeps the word`() {
        session.enter("hel")
        session.finish()
        assertEquals("hel", field.text)
        session.enter("p")
        assertEquals("p" to "hel", engine.calls.last())
    }
}
