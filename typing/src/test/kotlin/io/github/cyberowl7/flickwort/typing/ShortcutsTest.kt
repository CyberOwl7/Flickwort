// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShortcutsTest {
    private val shortcuts = Shortcuts().apply {
        put("mfg", "Mit freundlichen Grüßen")
        put("omw", "on my way!")
        put("mail", "me@example.com")
        put("Adr", " Example Street 1\r\n12345 Town\\n \n")
    }

    @Test fun `texts keep their line breaks when they are stored`() {
        val restored = Shortcuts(shortcuts.toString())
        assertEquals("Example Street 1\n12345 Town\\n", restored["adr"]?.text)
        assertEquals(listOf("Adr", "mail", "mfg", "omw"), restored.all.map { it.name })
        assertEquals(shortcuts.all, restored.all)
        assertEquals(emptyList(), Shortcuts("").all)
        assertEquals(emptyList(), Shortcuts("damaged\n\n").all)
    }

    @Test fun `capitals make no difference, except at the start of a sentence`() {
        assertEquals("on my way!", shortcuts.expand("omw"))
        assertEquals("On my way!", shortcuts.expand("Omw"))
        assertEquals("On my way!", shortcuts.expand("OMW"))
        assertEquals("Mit freundlichen Grüßen", shortcuts.expand("Mfg"))
        assertEquals("me@example.com", shortcuts.expand("Mail"))
        assertNull(shortcuts.expand("om"))
    }

    @Test fun `a shortcut can be changed, renamed and removed`() {
        assertTrue(shortcuts.put("MFG", "Many greetings", old = "mfg"))
        assertEquals("MFG", shortcuts["mfg"]?.name)
        assertTrue(shortcuts.put("vg", "Viele Grüße", old = "MFG"))
        assertNull(shortcuts["mfg"])
        shortcuts.remove("VG")
        assertNull(shortcuts["vg"])
    }

    @Test fun `what can't be typed as one word is no shortcut`() {
        for (name in listOf("", "a", "a b", "a-b", "a\tb", "a".repeat(21))) assertFalse(shortcuts.put(name, "text"), name)
        assertFalse(shortcuts.put("mfg", " \n", old = "mfg"))
        assertEquals("Mit freundlichen Grüßen", shortcuts["mfg"]?.text)
    }
}

/** Corrects "mfg" and "teh", and joins every two words that it may. */
private object EagerEngine : SuggestionEngine {
    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) = when (touches.joinToString("") { it.typed.toString() }) {
        "mfg" -> Suggestions(listOf("mug", "mfg"), "mug")
        "teh" -> Suggestions(listOf("the"), "the")
        else -> Suggestions(listOf("hello"))
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String) = "joined"
    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean): List<String?> {
        check(words.none { ' ' in it.shown }) { "that is no word" }
        return words.map { null }
    }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("job")
    override fun knows(word: String) = false
}

class ExpandingTest {
    private val field = CursorField("")
    private val told = mutableListOf<String>()
    private val learner = object : Learner {
        override fun learn(word: String) {
            told += word
        }

        override fun notice(word: String) {
            told += word
        }
    }
    private val shortcuts = Shortcuts().apply {
        put("mfg", TEXT)
        put("adr", "Example Street 1\n12345 Town")
        put("mail", "me@example.com")
    }
    private var now = 0L

    private fun session(
        engine: SuggestionEngine? = EagerEngine,
        suggests: Boolean = true,
        expands: Boolean = true,
        spacing: Spacing = Spacing.SENTENCES,
    ) = TypingSession(
        field, engine, suggests, corrects = { expands }, learner = learner, spacing = spacing,
        shortcuts = shortcuts::expand, expands = { expands },
    )

    private val session = session()

    private fun type(text: String, session: TypingSession = this.session) = text.forEach {
        now += 1000
        when (it) {
            ' ' -> session.space(now)
            '\n' -> session.newLine()
            else -> session.type(Touch(0f, 0f, now, it))
        }
    }

    @Test fun `a finished shortcut becomes its text, before any correction`() {
        type("mfg")
        assertEquals(listOf(TEXT, "mfg", "mug"), session.suggestions)
        assertEquals(TEXT, session.correction)
        type(" ")
        assertEquals("$TEXT ", field.text)
        type("mfg, (mfg) mfg\n")
        assertEquals("$TEXT $TEXT, ($TEXT) $TEXT\n", field.text)
        assertEquals(emptyList(), told)
    }

    @Test fun `it works before the engine is there`() {
        type("mfg ", session(engine = null))
        assertEquals("$TEXT ", field.text)
    }

    @Test fun `parts of something longer are no shortcuts`() {
        type("#mfg a@mfg ")
        assertEquals("#mfg a@mfg ", field.text)
    }

    @Test fun `backspace brings the letters back, and nothing is learned from that`() {
        type("mfg.")
        assertEquals("$TEXT.", field.text)
        session.backspace()
        assertEquals("mfg.", field.text)
        type(" ok mfg ")
        assertEquals("mfg. ok $TEXT ", field.text)
        assertFalse("mfg" in told)
    }

    @Test fun `undo takes back the text first and then the letters`() {
        type("adr ")
        assertEquals("Example Street 1\n12345 Town ", field.text)
        session.undo()
        assertEquals("adr ", field.text)
        session.undo()
        assertEquals("", field.text)
        assertFalse(session.canUndo)
    }

    @Test fun `the letters can be kept by picking them`() {
        type("mfg")
        session.pick("mfg")
        assertEquals("mfg ", field.text)
        assertEquals(emptyList(), told)
    }

    @Test fun `a picked text gets a space, and the next words are judged without it`() {
        type("mfg")
        session.pick(TEXT)
        assertEquals("$TEXT ", field.text)
        type("teh ")
        assertEquals("$TEXT the ", field.text)
        session.undo()
        session.undo()
        session.undo()
        assertEquals("mfg", field.text)
    }

    @Test fun `gliding on after a shortcut writes its text`() {
        type("mfg")
        session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
        assertEquals("$TEXT job", field.text)
    }

    @Test fun `where words are left alone, the text is only offered`() {
        val session = session(expands = false, spacing = Spacing.NONE)
        type("mail", session)
        assertEquals("me@example.com", session.suggestions.first())
        assertNull(session.correction)
        assertFalse(session.canHide("me@example.com"))
        session.pick("me@example.com")
        assertEquals("me@example.com", field.text)
        type(" mail ", session)
        assertEquals("me@example.com mail ", field.text)
    }

    @Test fun `it is offered again when the cursor is put in the letters`() {
        type("mfg ")
        session.backspace()
        session.finish()
        field.select(1, 1)
        session.revisit()
        assertEquals(TEXT, session.suggestions.first())
        session.pick(TEXT)
        assertEquals("$TEXT ", field.text)
    }

    @Test fun `passwords have no shortcuts`() {
        val session = session(suggests = false)
        type("mfg ", session)
        assertEquals("mfg ", field.text)
        assertEquals(emptyList(), session.suggestions)
    }

    private companion object {
        const val TEXT = "Mit freundlichen Grüßen"
    }
}
