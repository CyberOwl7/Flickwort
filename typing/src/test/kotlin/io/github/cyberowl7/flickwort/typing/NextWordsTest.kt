// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Offers "next" and "words" after any text, corrects "teh", and remembers what it was asked. */
private object NextEngine : SuggestionEngine {
    var asked = mutableListOf<String>()

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
        val typed = touches.joinToString("") { it.typed.toString() }
        return if (typed == "teh") Suggestions(listOf("the"), "the") else Suggestions(listOf("other"))
    }

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.map { null }
    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("glided", "glide")
    override fun knows(word: String) = true

    override fun next(before: String, capitals: Capitals, limit: Int): List<String> {
        asked += before
        return listOf("next", "words").map { if (capitals == Capitals.FIRST) it.replaceFirstChar(Char::uppercase) else it }
    }
}

class NextWordsTest {
    private val field = CursorField("")
    private val studied = mutableListOf<Pair<String, List<String>>>()
    private var isOn = true
    private var now = 0L
    private val session = TypingSession(
        field, NextEngine.also { it.asked.clear() }, suggests = true, corrects = { true },
        learner = object : Learner {
            override fun learn(word: String) = Unit
            override fun notice(word: String) = Unit
            override fun study(text: String, words: List<String>) {
                studied += text to words
            }
        },
        wantsCapital = { it.isEmpty() || it.endsWith(". ") },
        offersNext = { isOn },
    )

    private fun type(text: String) = text.forEach {
        now += 1000
        if (it == ' ') session.space(now) else session.type(Touch(0f, 0f, now, it))
    }

    @Test fun `offers the next words after a space and in an empty field`() {
        session.start()
        assertEquals(listOf("Next", "Words"), session.suggestions)
        type("so")
        assertEquals(listOf("other"), session.suggestions)
        type(" ")
        assertEquals(listOf("next", "words"), session.suggestions)
        assertEquals("so ", NextEngine.asked.last())
        type("on. ")
        assertEquals(listOf("Next", "Words"), session.suggestions)
    }

    @Test fun `a hidden word is not offered again`() {
        type("so ")
        assertTrue(session.canHide("words"))
        session.hide("Words")
        assertEquals(listOf("next"), session.suggestions)
        type("on ")
        assertEquals(listOf("next"), session.suggestions)
        session.glide(emptyList(), Capitals.NONE)
        session.hide("glide")
        assertEquals(listOf("glided"), session.suggestions)
        assertEquals("so on glided", field.text)
    }

    @Test fun `what was typed is no suggestion to hide`() {
        type("teh")
        assertFalse(session.canHide("teh"))
        assertTrue(session.canHide("the"))
        assertFalse(session.canHide("two words"))
    }

    @Test fun `offers nothing in the middle of something or if it is off`() {
        type("5")
        session.finish()
        session.revisit()
        assertEquals(emptyList(), session.suggestions)
        isOn = false
        type(" ")
        assertEquals(emptyList(), session.suggestions)
        assertEquals(emptyList(), NextEngine.asked)
    }

    @Test fun `picked words follow each other and can be undone one by one`() {
        type("so ")
        session.pick("next")
        assertEquals("so next ", field.text)
        assertEquals("so next ", NextEngine.asked.last())
        session.pick("words")
        assertEquals("so next words ", field.text)
        type(".")
        assertEquals("so next words. ", field.text)
        session.undo()
        assertEquals("so next ", field.text)
        session.undo()
        assertEquals("so ", field.text)
    }

    @Test fun `the same text is not looked up twice`() {
        type("so ")
        session.revisit()
        session.revisit()
        assertEquals(1, NextEngine.asked.count { it == "so " })
    }

    @Test fun `studies what was typed when the app has sent it`() {
        type("see teh cat")
        field.text = ""
        field.select(0, 0)
        session.finish()
        session.revisit()
        assertEquals(listOf("see the cat" to listOf("see", "the", "cat")), studied)
        assertEquals(listOf("Next", "Words"), session.suggestions)
        session.finish()
        session.leave()
        assertEquals(1, studied.size)
    }

    @Test fun `studies the text without what was deleted`() {
        type("see you")
        repeat(3) { session.backspace() }
        type("me")
        session.leave()
        assertEquals("see me", studied.single().first)
    }

    @Test fun `studies glided and picked words`() {
        session.glide(emptyList(), Capitals.NONE)
        session.pick("glide")
        session.pick("next")
        session.leave()
        assertEquals("glide next ", studied.single().first)
        assertEquals(listOf("glide", "next"), studied.single().second.takeLast(2))
    }

    @Test fun `studies nothing if it is off`() {
        isOn = false
        type("see you ")
        session.leave()
        isOn = true
        session.leave()
        assertEquals(emptyList(), studied)
    }

    @Test fun `long texts are studied in parts`() {
        repeat(100) { type("word ") }
        session.leave()
        assertEquals(100, studied.sumOf { it.second.size })
        assertEquals(List(studied.size) { true }, studied.map { (text, words) -> text.split(' ').size > words.size })
    }

    @Test fun `words that end with a slide or another symbol are studied once`() {
        type("well-known fact")
        session.startSlide()
        session.slideCursor(-4)
        session.endSlide()
        session.leave()
        assertEquals("well-known fact" to listOf("well", "known", "fact"), studied.single())
    }

    @Test fun `words that are deleted with a slide are not studied`() {
        type("see you there")
        session.startSlide(deletes = true)
        session.slideWords(1)
        session.endSlide()
        assertEquals("see you ", field.text)
        assertEquals(listOf("next", "words"), session.suggestions)
        session.leave()
        assertEquals("see you ", studied.single().first)
    }
}
