// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import io.github.cyberowl7.flickwort.typing.TypingReport.Kind
import kotlin.test.Test
import kotlin.test.assertEquals

/** Corrects "teh", "god" once "job" follows, and "ti me". Glides give "of" and then "if". */
private object MistakenEngine : SuggestionEngine {
    private fun textOf(touches: List<Touch>) = touches.joinToString("") { it.typed.toString() }

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) = when (textOf(touches)) {
        "teh" -> Suggestions(listOf("the", "tech"), "the")
        "adn" -> Suggestions(listOf("and", "add"))
        else -> Suggestions()
    }

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.mapIndexed { index, word ->
        "good".takeIf { word.shown == "god" && word.touches.isNotEmpty() && words.getOrNull(index + 1)?.shown == "job" }
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String) =
        "time".takeIf { textOf(first) + textOf(second) == "time" }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("of", "if", "or")
    override fun knows(word: String) = true
}

/** What a [TypingSession] tells its [Reporter]. */
class ReportingTest {
    private val field = CursorField("")
    private val report = TypingReport()
    private val session = TypingSession(
        field, MistakenEngine, suggests = true, corrects = { true }, reporter = report,
        shortcuts = mapOf("mfg" to "Gruesse")::get, expands = { true },
    )
    private var now = 0L

    /** Types [text], in which "<" is backspace. */
    private fun type(text: String) = text.forEach {
        now += 1000
        when (it) {
            ' ' -> session.space(now)
            '<' -> session.backspace()
            else -> session.type(Touch(0f, 0f, now, it))
        }
    }

    private fun glide() = session.glide(List(3) { PathPoint(0f, 0f, 0) }, Capitals.NONE)

    private fun tapAt(position: Int) {
        session.finish()
        field.select(position, position)
        session.revisit()
    }

    /** Checks all changes, written as "wrong > right". */
    private fun expect(kind: Kind, vararg changes: String) {
        val all = Kind.entries.associateWith { emptyList<String>() } + (kind to changes.toList())
        assertEquals(all, Kind.entries.associateWith { of -> report.changes(of).map { "${it.wrong} > ${it.right}" } })
        assertEquals(changes.size, report.total(kind))
    }

    private fun expectNothing() = expect(Kind.FIXED)

    @Test fun `words, glides and corrections are counted`() {
        type("teh god job ti me ")
        glide()
        type(" ok")
        session.finish()
        assertEquals("the good job time of ok", field.text)
        assertEquals(listOf(7, 1, 3), listOf(report.words, report.glides, report.corrections))
        expectNothing()
    }

    @Test fun `a correction that backspace takes back was wrong once the user goes on`() {
        type("teh <")
        expectNothing()
        type("a")
        expect(Kind.UNDONE, "the > teh")
    }

    @Test fun `a correction that is deleted was not right either, but neither was what was typed`() {
        type("teh <<<n ")
        assertEquals("ten ", field.text)
        expect(Kind.FIXED, "teh > ten")
    }

    @Test fun `the undo button counts too`() {
        type("teh ")
        session.undo()
        type("a ")
        expect(Kind.UNDONE, "the > teh")
    }

    @Test fun `undoing further says nothing about the correction`() {
        type("teh ")
        session.undo()
        session.undo()
        type("hello ")
        expectNothing()
    }

    @Test fun `corrections of earlier words and of spaces can be undone`() {
        type("god job <a ")
        type("ti me <a ")
        assertEquals("god job a ti me a ", field.text)
        expect(Kind.UNDONE, "time > ti me", "good > god")
    }

    @Test fun `a correction can be refused before it is made, or later`() {
        type("teh")
        session.pick("teh")
        type("a teh a ")
        tapAt(8)
        session.pick("teh")
        assertEquals("teh a teh a ", field.text)
        expect2Undone()
    }

    private fun expect2Undone() {
        assertEquals(listOf(TypingReport.Change("the", "teh", 2)), report.changes(Kind.UNDONE))
        assertEquals(listOf(2, 0), listOf(report.corrections, report.total(Kind.FIXED)))
    }

    @Test fun `a word that is deleted and typed again was fixed`() {
        type("so adn <<<nd then ")
        assertEquals("so and then ", field.text)
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `also if more was deleted with it`() {
        type("so adn then <<<<<<<<nd then ")
        assertEquals("so and then ", field.text)
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `also with a slide`() {
        type("so adn ")
        session.startSlide(deletes = true)
        session.slideWords(1)
        session.endSlide()
        type("and ")
        assertEquals("so and ", field.text)
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `also far into a text`() {
        type("word ".repeat(150) + "adn <<<nd ")
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `also in the middle of the text`() {
        type("helo you ")
        tapAt(3)
        type("l")
        tapAt(10)
        assertEquals("hello you ", field.text)
        expect(Kind.FIXED, "helo > hello")
    }

    @Test fun `also if a letter is only deleted there`() {
        type("helllo you ")
        tapAt(4)
        type("<")
        tapAt(9)
        assertEquals("hello you ", field.text)
        expect(Kind.FIXED, "helllo > hello")
    }

    @Test fun `also if it was selected`() {
        type("so adn then ")
        session.finish()
        field.select(3, 6)
        type("and")
        session.finish()
        assertEquals("so and then ", field.text)
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `also if another suggestion is picked for it`() {
        type("adn so ")
        tapAt(2)
        session.pick("and")
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `also if the spell checker has found it`() {
        type("so adn then ")
        session.review(3, 6, listOf("and"))
        session.pick("and")
        expect(Kind.FIXED, "adn > and")
    }

    @Test fun `the wrong word for a glide is told apart`() {
        glide()
        session.pick("if")
        glide()
        type("<out ")
        glide()
        tapAt(field.text.length - 1)
        session.pick("or")
        assertEquals("if out or", field.text)
        expect(Kind.GLIDED, "of > or", "of > out", "of > if")
    }

    @Test fun `gliding over a word replaces it`() {
        type("off a ")
        tapAt(1)
        glide()
        assertEquals("of a ", field.text)
        expect(Kind.FIXED, "off > of")
    }

    @Test fun `changing one's mind is no mistake`() {
        type("good <<<<<great ")
        type("one two <<<<<<<<that ")
        type("same <<<<<same ")
        type("shorter <<<<")
        session.finish()
        expectNothing()
    }

    @Test fun `new words and adding to the text are no mistakes`() {
        type("way")
        tapAt(0)
        type("a ")
        type("<, so< good")
        session.insert("x")
        session.finish()
        expectNothing()
    }

    @Test fun `parts of addresses are left out`() {
        type("me@exmaple <<<<<<ample ")
        assertEquals("me@example ".length, field.text.length)
        expectNothing()
    }

    @Test fun `shortcuts are left out`() {
        type("mfg <a mfg a ")
        tapAt(field.text.length - 3)
        session.pick("mfg")
        expectNothing()
    }
}
