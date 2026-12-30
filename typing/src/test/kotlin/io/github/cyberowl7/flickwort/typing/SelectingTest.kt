// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectingTest {
    /** The cursor is at the "|", or what is between two of them is selected. */
    private class Typing(marked: String) {
        val field = marked.replace("|", "").let { OwnField(it, marked.indexOf('|'), marked.lastIndexOf('|') - if (marked.count { c -> c == '|' } > 1) 1 else 0) }
        val session = TypingSession(field, engine = null, suggests = false)
        val now get() = with(field) { if (start == end) text.take(start) + "|" + text.drop(end) else "${text.take(start)}|${text.substring(start, end)}|${text.drop(end)}" }

        fun type(text: String) = text.forEach { if (it == ' ') session.space(0) else session.type(Touch(0f, 0f, 0, it)) }
    }

    private fun Typing.selectMore(expected: String) {
        assertTrue(session.selectMore())
        assertEquals(expected, now)
    }

    private fun Typing.move(move: Move, expected: String, selects: Boolean = false) {
        session.move(move, selects)
        assertEquals(expected, now)
    }

    @Test fun `selecting again selects more`() {
        val typing = Typing("One.\nHow are y|ou? Fine, thanks.\nBye")
        typing.selectMore("One.\nHow are |you|? Fine, thanks.\nBye")
        typing.selectMore("One.\n|How are you?| Fine, thanks.\nBye")
        typing.selectMore("One.\n|How are you? Fine, thanks.|\nBye")
        typing.selectMore("|One.\nHow are you? Fine, thanks.\nBye|")
        assertFalse(typing.session.selectMore())
    }

    @Test fun `steps that select nothing new are skipped`() {
        val typing = Typing("hello |")
        typing.selectMore("|hello| ")
        typing.selectMore("|hello |")
        assertFalse(typing.session.selectMore())
        assertFalse(Typing("|").session.selectMore())
    }

    @Test fun `spaces around a paragraph are no reason to stop there`() {
        val typing = Typing("One.\nTwo |")
        typing.selectMore("One.\n|Two| ")
        typing.selectMore("|One.\nTwo |")
    }

    @Test fun `a selection across sentences grows to the paragraph`() {
        Typing("One two. Th|ree. Fo|ur.\nFive").selectMore("|One two. Three. Four.|\nFive")
        Typing("One\nt|wo\nth|ree\nfour").selectMore("One\n|two\nthree|\nfour")
    }

    @Test fun `the word before the cursor counts, and the next one at the start`() {
        Typing("well, |").selectMore("|well|, ")
        Typing("ab| cd").selectMore("|ab| cd")
        Typing("  |  Straße").selectMore("    |Straße|")
        Typing("don|'t go").selectMore("|don't| go")
    }

    @Test fun `the cursor moves word by word`() {
        val typing = Typing("Well, that| is it.")
        typing.move(Move.PREVIOUS_WORD, "Well, |that is it.")
        typing.move(Move.PREVIOUS_WORD, "|Well, that is it.")
        typing.move(Move.PREVIOUS_WORD, "|Well, that is it.")
        typing.move(Move.NEXT_WORD, "Well|, that is it.")
        typing.move(Move.NEXT_WORD, "Well, that| is it.")
        typing.move(Move.END, "Well, that is it.|")
        typing.move(Move.START, "|Well, that is it.")
    }

    @Test fun `a selection grows where the first move goes, and shrinks again`() {
        val back = Typing("one two |three| four")
        back.move(Move.PREVIOUS_WORD, "one |two three| four")
        back.move(Move.PREVIOUS_WORD, "|one two three| four")
        back.move(Move.NEXT_WORD, "one| two three| four")
        val on = Typing("one two |three| four five")
        on.move(Move.NEXT_WORD, "one two |three four| five")
        on.move(Move.PREVIOUS_WORD, "one two |three |four five")
        on.move(Move.END, "one two |three four five|")
    }

    @Test fun `selecting starts at the cursor`() {
        val typing = Typing("one two| three")
        typing.move(Move.PREVIOUS_WORD, "one |two| three", selects = true)
        typing.move(Move.PREVIOUS_WORD, "|one two| three")
        typing.session.unselect()
        assertEquals("one two| three", typing.now)
    }

    @Test fun `what was deleted comes back`() {
        val typing = Typing("one |two |three")
        typing.session.deleteSelection()
        assertEquals("one |three", typing.now)
        typing.session.undo()
        assertEquals("one two three", typing.field.text)
        typing.session.deleteSelection()
        assertEquals("one two three", typing.field.text)
    }

    @Test fun `a word that is being typed is finished first`() {
        val typing = Typing("|")
        typing.type("hi you")
        typing.selectMore("hi |you|")
        typing.type("me")
        assertEquals("hi me|", typing.now)
    }

    @Test fun `selecting everything forgets no steps`() {
        val typing = Typing("|")
        typing.type("hi you")
        typing.selectMore("hi |you|")
        typing.selectMore("|hi you|")
        typing.session.deleteSelection()
        typing.session.undo()
        assertEquals("hi you|", typing.now)
        typing.session.undo()
        assertEquals("hi |", typing.now)
    }
}
