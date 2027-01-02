// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

/** Corrects "teh", "their" once "soon" follows, and "ti me". */
private object SlippingEngine : FakeSuggestions() {
    override fun suggest(touches: List<Touch>, before: String, limit: Int) =
        if (touches.text() == "teh") Suggestions(listOf("the", "tech"), "the") else Suggestions(listOf("tech"))

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.mapIndexed { index, word ->
        "there".takeIf { word.shown == "their" && word.touches.isNotEmpty() && words.getOrNull(index + 1)?.shown == "soon" }
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String) =
        "time".takeIf { first.text() + second.text() == "time" }

    override fun knows(word: String) = word != "teh"
}

/** What backspace does after Flickwort has changed something. */
class TakesBackTest {
    private val field = CursorField("")
    private val learned = mutableListOf<String>()
    private val report = TypingReport()
    private val typist = Typist()
    private var takesBack = TakesBack.SECOND_PRESS
    private val session = TypingSession(
        field, SlippingEngine, suggests = true, corrects = { true },
        learner = object : Learner {
            override fun learn(word: String) = learned.plusAssign(word)
            override fun notice(word: String) = Unit
        },
        isQuestion = { it.endsWith("how are you") },
        missingCommas = { text -> listOf(text.indexOf(" dass")).filter { it > 0 && text[it - 1] != ',' } },
        shortcuts = mapOf("mfg" to "Kind regards")::get,
        expands = { true },
        takesBack = { takesBack },
        reporter = report,
    )

    /** Types [text], in which "<" is backspace, into the empty field and checks what is there then. */
    private fun expect(expected: String, text: String) {
        session.finish()
        field.select(0, field.text.length)
        typist.type(session, text)
        assertEquals(expected, field.text, text)
    }

    @Test fun `a period can go behind a corrected word`() {
        expect("see the.", "see teh <.")
        expect("see the! ok", "see teh.<! ok")
        expect("see the\n", "see teh <\n")
        expect("Kind regards,", "mfg <,")
        expect("time.", "ti me <.")
        assertEquals(emptyList(), learned)
        assertEquals(0, report.total(TypingReport.Kind.UNDONE))
    }

    @Test fun `the second press brings back what was typed`() {
        expect("see teh", "see teh <<")
        expect("see teh", "see teh.<<")
        expect("mfg", "mfg <<")
        expect("ti me", "ti me <<")
        expect("see teh ok", "see teh << ok")
    }

    @Test fun `what came back is only remembered if it stays`() {
        expect("see ", "see teh <<<<<")
        expect("see tech", "see teh <<<ch")
        assertEquals(emptyList(), learned)
        expect("see teh.", "see teh <<.")
        assertEquals(listOf("teh"), learned)
        assertEquals(1, report.total(TypingReport.Kind.UNDONE))
    }

    @Test fun `what was typed is offered after the first press`() {
        expect("see the", "see teh <")
        assertEquals("teh", session.suggestions.first())
        session.pick("teh")
        assertEquals("see teh", field.text)
        assertEquals(listOf("teh"), learned)
        assertEquals(1, report.total(TypingReport.Kind.UNDONE))
    }

    @Test fun `the correction is offered after the second press, and picking it forgets what came back`() {
        expect("see teh", "see teh <<")
        assertEquals("the", session.suggestions.first())
        session.pick("the")
        typist.type(session, " ok")
        assertEquals("see the ok", field.text)
        assertEquals(emptyList(), learned)
        assertEquals(0, report.total(TypingReport.Kind.UNDONE))
    }

    @Test fun `changes further back stay, and the undo button still takes them back`() {
        expect("there soo", "their soon <<")
        expect("ich glaube, das", "ich glaube dass <<")
        expect("there soon", "their soon <")
        repeat(2) { session.undo() }
        assertEquals("their soon ", field.text)
    }

    @Test fun `a question mark still becomes the period that was typed`() {
        expect("how are you.", "how are you.<")
        expect("how are you", "how are you.<<")
    }

    @Test fun `holding backspace only deletes`() {
        for (mode in TakesBack.entries) {
            takesBack = mode
            expect("see the ", "see teh ")
            repeat(3) { session.backspace(isHeld = true) }
            assertEquals("see t", field.text)
        }
        assertEquals(emptyList(), learned)
    }

    @Test fun `backspace can take back everything at once`() {
        takesBack = TakesBack.FIRST_PRESS
        expect("see teh ", "see teh <")
        expect("their soon ", "their soon <")
        expect("ich glaube dass ", "ich glaube dass <")
        expect("mfg ", "mfg <")
    }

    @Test fun `backspace can leave everything alone`() {
        takesBack = TakesBack.NEVER
        expect("see th", "see teh <<")
        expect("Kind regard", "mfg <<")
        expect("how are you", "how are you.<")
        expect("how are you.", "how are you.<.")
        expect("how are you?", "how are you.")
        expect("see the", "see teh <")
        assertEquals("teh", session.suggestions.first())
        repeat(2) { session.undo() }
        assertEquals("see teh ", field.text)
    }
}
