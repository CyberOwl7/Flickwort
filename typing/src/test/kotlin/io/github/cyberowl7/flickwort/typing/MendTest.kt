// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

/** Corrects "teh", and changes "a" before "old", "is" after "they", and "and our" as soon as the word after them is there. */
private object SentenceEngine : SuggestionEngine {
    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) =
        if (touches.joinToString("") { it.typed.toString() } == "teh") Suggestions(listOf("the"), "the") else Suggestions()

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.map { null }
    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("old", "odd")
    override fun knows(word: String) = true

    override fun mend(text: String, ends: Boolean): List<TextChange> {
        val rules = listOf(Regex("\\ba(?= old\\b)") to "an", Regex("(?<=\\bthey )is(?= \\w)") to "are", Regex(" our(?= \\w)") to "/or")
        val found = rules.flatMap { (wrong, right) -> wrong.findAll(text).map { TextChange(it.range.first, it.range.last + 1, right) } }
        val last = Regex("\\bthe(?=[.!?]*$)").find(text)?.takeIf { ends }?.let { TextChange(it.range.first, it.range.last + 1, "then") }
        return (found + listOfNotNull(last)).sortedBy { it.start }
    }
}

class MendTest {
    private val field = CursorField("")
    private var mends = true
    private val session = TypingSession(field, SentenceEngine, suggests = true, corrects = { true }, mends = { mends })
    private var now = 0L

    private fun type(text: String) {
        for (char in text) {
            now += 1000
            when (char) {
                ' ' -> session.space(now)
                '\n' -> session.newLine()
                '<' -> session.backspace()
                '*' -> session.glide(listOf(PathPoint(0f, 0f, 0)), Capitals.NONE)
                else -> session.type(Touch(0f, 0f, now, char))
            }
        }
    }

    private fun assertTypes(expected: String, keys: String) {
        type(keys)
        assertEquals(expected, field.text)
    }

    @Test fun `a word changes when the next one shows that it is wrong`() {
        assertTypes("it was a old", "it was a old")
        assertTypes("it was an old ", " ")
        assertTypes("it was an old house. ", "house. ")
    }

    @Test fun `also long after it was typed`() {
        type("they ")
        mends = false
        type("is one two three four five")
        mends = true
        assertTypes("they are one two three four five ", " ")
    }

    @Test fun `backspace brings one after the other back for good`() {
        mends = false
        type("they is a old")
        mends = true
        assertTypes("they are an old ", " ")
        assertTypes("they is an old ", "<")
        assertTypes("they is a old ", "<")
        assertTypes("they is a old one ", "one ")
    }

    @Test fun `undo brings all back at once and for good`() {
        mends = false
        type("they is a old")
        mends = true
        type(" ")
        session.undo()
        assertTypes("they is a old ", "")
        assertTypes("they is a old one ", "one ")
    }

    @Test fun `what was changed by hand does not come back`() {
        assertTypes("so a old ", "so a old x<<<<<<<<a old ")
        assertTypes("so a old. an old ", "<. a old ")
    }

    @Test fun `picked words stay`() {
        type("they i")
        session.pick("is")
        assertTypes("they is old ", "old ")
    }

    @Test fun `text that was there before stays`() {
        session.insert("they is ")
        assertTypes("they is an old ", "a old ")
        session.finish()
        field.select(0, 0)
        session.finish()
        type("so ")
        assertEquals("so they is an old ", field.text)
    }

    @Test fun `spaces can go as well`() {
        assertTypes("you and/or me ", "you and our me ")
        assertTypes("you and our me ", "<")
    }

    @Test fun `works together with corrections and glides`() {
        assertTypes("the a old", "teh a old")
        assertTypes("the an old ", " ")
        assertTypes("the an old they is", "they is")
        assertTypes("the an old they are old", "*")
        assertTypes("the an old they are old and a", " and a")
        assertTypes("the an old they are old and an old", "*")
    }

    @Test fun `the end of the sentence is a reason as well`() {
        assertTypes("so then.", "so teh.")
        assertTypes("so then. so then.", " so the.")
    }
}
