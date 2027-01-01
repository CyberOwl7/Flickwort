// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A text field with the cursor at the end. Like those of Jetpack Compose, it makes the edits of a batch at the end, and
 * until then it only knows the text from before.
 */
private class FakeField(var text: String = "", private val sharesText: Boolean = true) : TextTarget {
    var composing = ""
    var selected = 0
    var backspacePresses = 0
    val all get() = text + composing
    private var beforeBatch: String? = null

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

    override fun textBefore(length: Int) = if (sharesText) (beforeBatch ?: all.dropLast(selected)).takeLast(length) else ""
    override fun textAfter(length: Int) = ""
    override fun hasSelection() = selected > 0
    override fun selectedText() = text.takeLast(selected)
    override fun cursorPosition(): Int? = null
    override fun expectedPosition(): Int? = null
    override fun select(start: Int, end: Int) = error("there is no position to start from")
    override fun pressArrow(arrow: Arrow) = Unit
    override fun deleteAfter(length: Int) = check(length == 0)
    override fun deleteBefore(length: Int) {
        check(composing.isEmpty())
        text = text.dropLast(length)
    }

    override fun pressBackspace() {
        backspacePresses++
    }

    override fun batch(edits: () -> Unit) {
        beforeBatch = all.dropLast(selected)
        edits()
        beforeBatch = null
    }
}

/**
 * Knows [words], offers the first ones, and makes [corrections] and changes in [hindsight], by "word next" or
 * "word * next". The end of a sentence is a "." there. Two words with a space that was a slip are in [slips], by
 * "one two".
 */
private class FakeEngine(
    private vararg val words: String,
    private val corrections: Map<String, String> = emptyMap(),
    private val hindsight: Map<String, String> = emptyMap(),
    private val slips: Map<String, String> = emptyMap(),
) : FakeSuggestions() {
    val spaces = mutableListOf<Touch>()

    val calls = mutableListOf<Pair<String, String>>()
    var lastTouches = emptyList<Touch>()

    override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
        lastTouches = touches.toList()
        val typed = touches.text()
        calls += typed to before
        val correction = corrections[typed]
        return Suggestions((listOfNotNull(correction) + words).distinct().take(limit), correction)
    }

    override fun rejoin(first: List<Touch>, space: Touch, second: List<Touch>, before: String): String? {
        spaces += space
        return slips["${first.text()} ${second.text()}"]
    }

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.indices.map { index ->
        val typed = words[index].touches.text()
        val next = words.drop(index + 1).map { it.shown } + listOfNotNull(".".takeIf { ends })
        next.getOrNull(0)?.let { hindsight["$typed $it"] } ?: next.getOrNull(1)?.let { hindsight["$typed * $it"] }
    }

    override fun knows(word: String) = word in words

    override fun isSlip(word: String, before: String) = word == "recieve"
}

private class FakeLearner : Learner {
    val learned = mutableListOf<String>()
    val noticed = mutableListOf<String>()

    override fun unnotice(word: String) {
        noticed -= word
    }

    override fun learn(word: String) {
        learned += word
    }

    override fun notice(word: String) {
        noticed += word
    }
}

class TypingSessionTest {
    private val field = FakeField()
    private val engine = FakeEngine("hello", "help", "held", "helm")
    private val session = TypingSession(field, engine, suggests = true)
    private val typist = Typist()

    private fun TypingSession.enter(text: String) = typist.type(this, text)

    @Test fun `types words, spaces and symbols`() {
        session.enter("it's 5 (ok), done")
        assertEquals("it's 5 (ok), done", field.all)
    }

    @Test fun `suggests words but leaves uncertain ones alone`() {
        session.enter("helo")
        assertEquals(listOf("hello", "help", "held"), session.suggestions)
        session.enter(" ")
        assertEquals("helo ", field.all)
        assertTrue(session.suggestions.isEmpty())
    }

    @Test fun `passes the text before the word to the engine`() {
        session.enter("oh he")
        assertEquals("he" to "oh ", engine.calls.last())
    }

    @Test fun `corrects all of a word that the user goes on with after deleting its end`() {
        val engine = FakeEngine("hello", corrections = mapOf("helo" to "hello", "teh" to "the"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true })
        session.enter("oh hex.")
        repeat(2) { session.backspace() }
        session.enter("lo")
        assertEquals("helo" to "oh ", engine.calls.last())
        assertEquals("oh helo", field.all)
        session.enter(" ")
        assertEquals("oh hello ", field.all)
        session.backspace()
        assertEquals("oh helo ", field.all)
    }

    @Test fun `leaves a word alone that the user changes back by hand`() {
        val engine = FakeEngine("the", corrections = mapOf("teh" to "the", "thx" to "the"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true })
        session.enter("teh ok")
        repeat(4) { session.backspace() }
        session.enter("x ")
        assertEquals("thx ", field.all)
    }

    @Test fun `later words do not change what is behind an apostrophe`() {
        val engine = FakeEngine("man", hindsight = mapOf("n man" to "'n"))
        fun typed(text: String): String {
            val field = FakeField()
            TypingSession(field, engine, suggests = true, corrects = { true }).enter(text)
            return field.all
        }
        assertEquals("dis 'n man ", typed("dis n man "))
        assertEquals("dis 'n man ", typed("dis 'n man "))
    }

    @Test fun `does not take a part of an address for a word`() {
        val engine = FakeEngine("hello", corrections = mapOf("helo" to "hello"))
        val session = TypingSession(FakeField("www.he"), engine, suggests = true, corrects = { true })
        session.enter("lo")
        assertEquals("lo" to "www.he", engine.calls.last())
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

    @Test fun `an emoji or a copied text leaves the word before it alone`() {
        session.enter("helo")
        session.insert("😀")
        session.insert("")
        assertEquals("helo😀", field.all)
        assertTrue(session.suggestions.isEmpty())
        session.enter(" ")
        session.insert("two words")
        assertEquals("helo😀 two words", field.all)
    }

    @Test fun `a word right after an emoji is corrected like any other`() {
        val engine = FakeEngine("hello", corrections = mapOf("helo" to "hello"))
        for (before in listOf("😀", "❤️", "👋🏽", "1️⃣")) {
            val field = FakeField()
            val session = TypingSession(field, engine, suggests = true, corrects = { true })
            session.insert(before)
            session.enter("helo ")
            assertEquals("${before}hello ", field.all)
        }
    }

    @Test fun `punctuation leaves a typed space alone`() {
        session.enter("ok :)")
        assertEquals("ok :)", field.all)
    }

    @Test fun `two spaces stay two spaces if the user turned periods off`() {
        val session = TypingSession(field, engine, suggests = true, makesPeriods = { false })
        session.enter("hi")
        session.space(10_000)
        session.space(10_200)
        assertEquals("hi  ", field.all)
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
        session.space(typist.now + 1)
        session.space(typist.now + 2)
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

    @Test fun `moving the keys keeps the word and looks for it on the new places`() {
        val narrow = KeyboardLayout(Page.LETTERS, 780f, 400f)
        session.enter("so hel")
        session.moveKeys(narrow)
        assertEquals("so hel", field.all)
        assertEquals("hel" to "so ", engine.calls.last())
        for (touch in engine.lastTouches) assertEquals(touch.typed, narrow.keyAt(touch.x, touch.y).letter)
        session.enter("p ")
        session.backspace()
        session.moveKeys(KeyboardLayout(Page.LETTERS, 1000f, 400f))
        assertEquals("so help", field.all)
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

    // correction

    private val learner = FakeLearner()
    private val smart = FakeEngine(
        "the", "there", "their", "you", "see", "soon",
        corrections = mapOf("teh" to "the", "Teh" to "The", "sson" to "soon", "dont" to "don't"),
        hindsight = mapOf("their soon" to "there", "teh you" to "they", "sson see" to "sson"),
    )
    private val correcting = TypingSession(field, smart, suggests = true, corrects = { true }, learner = learner)

    @Test fun `a finished word is corrected`() {
        for ((typed, expected) in listOf("teh " to "the ", "teh." to "the.", "(teh)" to "(the)", "teh? " to "the? ")) {
            field.text = ""
            correcting.enter(typed)
            assertEquals(expected, field.all)
            correcting.finish()
        }
        field.text = ""
        correcting.enter("teh")
        correcting.newLine()
        assertEquals("the\n", field.all)
        assertTrue(learner.learned.isEmpty() && learner.noticed.isEmpty())
    }

    @Test fun `the strip shows the correction and what was typed`() {
        correcting.enter("teh")
        assertEquals("the", correcting.correction)
        assertEquals(listOf("the", "teh", "there"), correcting.suggestions)
        correcting.enter(" ")
        assertEquals(null, correcting.correction)
        assertTrue(correcting.suggestions.isEmpty())
    }

    @Test fun `backspace right after a correction brings back what was typed and remembers it`() {
        for (separator in listOf(" ", ".")) {
            field.text = "see "
            correcting.enter("teh$separator")
            correcting.backspace()
            assertEquals("see teh$separator", field.all)
            correcting.backspace()
            assertEquals("see teh", field.all)
        }
        assertEquals(listOf("teh", "teh"), learner.learned)
    }

    @Test fun `a later backspace only deletes`() {
        correcting.enter("teh ")
        correcting.space(typist.now + 5000)
        correcting.backspace()
        correcting.backspace()
        assertEquals("the", field.all)
        assertTrue(learner.learned.isEmpty())
    }

    @Test fun `backspace does not touch text that the app has changed`() {
        correcting.enter("teh ")
        field.text = "@the, "
        correcting.backspace()
        assertEquals("@the,", field.all)
        assertTrue(learner.learned.isEmpty())
    }

    @Test fun `picking what was typed keeps and remembers it`() {
        correcting.enter("see teh")
        correcting.pick("teh")
        assertEquals("see teh ", field.all)
        assertEquals(listOf("teh"), learner.learned)
        correcting.backspace()
        assertEquals("see teh", field.all)
    }

    @Test fun `capitals that the sentence explains are not remembered`() {
        correcting.enter("Teh ")
        assertEquals("The ", field.all)
        correcting.backspace()
        assertEquals("Teh ", field.all)
        assertEquals(listOf("teh"), learner.learned)
        correcting.finish()
        field.text = ""
        correcting.enter("Ngozi met Eilidh, BRB. ")
        assertEquals(listOf("ngozi", "met", "Eilidh", "brb"), learner.noticed)
    }

    @Test fun `what looks like a slip is not remembered for being typed`() {
        correcting.enter("we recieve yeet ")
        assertEquals(listOf("we", "yeet"), learner.noticed)
    }

    @Test fun `parts of addresses and hashtags are left alone`() {
        for (text in listOf("#teh ", "@teh ", "www.teh ", "well-teh ", "/teh ", "teh@", "teh/", "teh-")) {
            field.text = ""
            correcting.enter(text)
            assertEquals(text, field.all)
            correcting.finish()
        }
        assertTrue(learner.noticed.none { it == "teh" })
    }

    @Test fun `sending or leaving keeps the word as it was typed`() {
        correcting.enter("teh")
        correcting.finish()
        assertEquals("teh", field.all)
    }

    @Test fun `the next word can settle the one before`() {
        correcting.enter("see you their soon")
        assertEquals("see you their soon", field.all)
        correcting.enter(".")
        assertEquals("see you there soon.", field.all)
        correcting.backspace()
        assertEquals("see you their soon.", field.all)
        assertTrue(learner.learned.isEmpty()) // it is listed, and can be a slip elsewhere
        correcting.backspace()
        assertEquals("see you their soon", field.all)
    }

    @Test fun `a word that later turns out to be a mistake is not remembered`() {
        val engine = FakeEngine("the", "soon", hindsight = mapOf("thwre soon" to "there"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true }, learner = learner)
        session.enter("yeet thwre ")
        assertEquals(listOf("yeet", "thwre"), learner.noticed)
        session.enter("soon ")
        assertEquals("yeet there soon ", field.all)
        assertEquals(listOf("yeet"), learner.noticed)
    }

    @Test fun `both words can change at once and come back one by one`() {
        correcting.enter("their sson ")
        assertEquals("there soon ", field.all)
        correcting.backspace()
        assertEquals("their soon ", field.all)
        correcting.backspace()
        assertEquals("their sson ", field.all)
        assertEquals(listOf("sson"), learner.learned)
        correcting.backspace()
        assertEquals("their sson", field.all)
    }

    @Test fun `a correction can change again with the next word`() {
        correcting.enter("teh you ")
        assertEquals("they you ", field.all)
        correcting.backspace()
        assertEquals("teh you ", field.all)
    }

    @Test fun `the next word can take back a correction`() {
        correcting.enter("sson see ")
        assertEquals("sson see ", field.all)
        correcting.backspace()
        assertEquals("sson see", field.all)
        assertTrue(learner.learned.isEmpty())
    }

    @Test fun `switching languages settles the word before`() {
        correcting.enter("their ")
        correcting.switchTo(smart, null)
        correcting.enter("soon ")
        assertEquals("their soon ", field.all)
    }

    @Test fun `a word the user has decided about is not reconsidered`() {
        correcting.enter("their")
        correcting.pick("their")
        correcting.enter("soon ")
        assertEquals("their soon ", field.all)
        correcting.enter("teh ")
        correcting.backspace()
        correcting.enter("you ")
        assertEquals("their soon teh you ", field.all)
    }

    @Test fun `words belong together across a comma but not across a period`() {
        correcting.enter("their, soon ")
        assertEquals("there, soon ", field.all)
        correcting.backspace()
        assertEquals("their, soon ", field.all)
        correcting.enter("their. soon ")
        assertTrue(field.all.endsWith("their. soon "))
        correcting.enter("their  soon ")
        assertTrue(field.all.endsWith("their  soon "))
    }

    @Test fun `a word can change after two more`() {
        val engine = FakeEngine("god", hindsight = mapOf("god * done" to "good", "jib done" to "job"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true }, learner = learner)
        session.enter("a god jib done ")
        assertEquals("a good job done ", field.all)
        session.backspace()
        assertEquals("a god job done ", field.all)
        session.backspace()
        assertEquals("a god jib done ", field.all)
        assertEquals(listOf("jib"), learner.learned) // "god" is listed, and can be a slip elsewhere
        session.enter("done ")
        assertEquals("a god jib done done ", field.all)
    }

    @Test fun `the end of a sentence settles its last word`() {
        val engine = FakeEngine("god", hindsight = mapOf("god ." to "good", "jib ." to "job"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true }, learner = learner)
        session.enter("so god.")
        assertEquals("so good.", field.all)
        session.backspace()
        assertEquals("so god.", field.all)
        session.enter(" a god!")
        assertEquals("so god. a good!", field.all)
    }

    @Test fun `a full stop after a space or two spaces settle the last word too`() {
        val engine = FakeEngine("god", hindsight = mapOf("god ." to "good"))
        val session = TypingSession(field, engine, suggests = true, corrects = { true }, learner = learner)
        session.enter("so god")
        session.space(100_000)
        assertEquals("so god ", field.all)
        session.space(100_200)
        assertEquals("so good. ", field.all)
        session.enter("a god ?")
        assertEquals("so good. a good ?", field.all)
        session.enter(" god")
        session.newLine()
        assertEquals("so good. a good ? good\n", field.all)
    }

    @Test fun `the end of a sentence leaves words alone without correction`() {
        val engine = FakeEngine("god", hindsight = mapOf("god ." to "good"))
        TypingSession(field, engine, suggests = true, corrects = { false }).enter("so god. god ? god ")
        assertEquals("so god. god ? god ", field.all)
    }

    @Test fun `a picked word settles the one before`() {
        correcting.enter("their so")
        correcting.pick("soon")
        assertEquals("there soon ", field.all)
        correcting.type(Touch(0f, 0f, 0, ','))
        assertEquals("there soon, ", field.all)
    }

    @Test fun `correction can be turned off`() {
        val session = TypingSession(field, smart, suggests = true, corrects = { false }, learner = learner)
        session.enter("teh their soon ")
        assertEquals("teh their soon ", field.all)
        assertEquals(null, session.correction)
    }

    @Test fun `remembers nothing without a learner`() {
        val session = TypingSession(field, smart, suggests = true, corrects = { true })
        session.enter("teh ")
        session.backspace()
        session.enter("xyzzy ")
        assertEquals("teh xyzzy ", field.all)
    }

    @Test fun `corrects in apps that keep their text to themselves`() {
        val field = FakeField(sharesText = false)
        val session = TypingSession(field, smart, suggests = true, corrects = { true }, learner = learner)
        session.enter("their soon teh ")
        assertEquals("their soon the ", field.all)
        session.backspace()
        assertEquals(1, field.backspacePresses)
    }

    private val slips = mapOf("ti me" to "time", "th ecat" to "the cat")

    @Test fun `joins a word that a space has split`() {
        val learner = FakeLearner()
        val engine = FakeEngine("me", "time", slips = slips)
        val session = TypingSession(field, engine, suggests = true, corrects = { true }, learner = learner)
        session.enter("no ti")
        session.space(typist.now, 40f, 50f)
        assertEquals(listOf("no", "ti"), learner.noticed)
        session.enter("me")
        assertEquals("no ti me", field.all)
        session.enter(", ok")
        assertEquals("no time, ok", field.all)
        assertEquals(Touch(40f, 50f, 5000, ' '), engine.spaces.last { it.x == 40f })
        assertEquals(listOf("no"), learner.noticed)
    }

    @Test fun `moves a space that came too early`() {
        val session = TypingSession(field, FakeEngine("the", "cat", slips = slips), suggests = true, corrects = { true })
        session.enter("see th ecat ")
        assertEquals("see the cat ", field.all)
    }

    @Test fun `backspace brings a wrong space back and it stays`() {
        val learner = FakeLearner()
        val engine = FakeEngine("me", "time", slips = slips)
        val session = TypingSession(field, engine, suggests = true, corrects = { true }, learner = learner)
        session.enter("ti me ")
        session.backspace()
        assertEquals("ti me ", field.all)
        assertEquals(listOf("ti"), learner.learned)
        session.enter("ok ")
        assertEquals("ti me ok ", field.all)
    }

    @Test fun `only looks at single spaces that were typed`() {
        val session = TypingSession(field, FakeEngine("time", slips = slips), suggests = true, corrects = { true })
        for (text in listOf("ti, me ", "ti  me ", "ti\nme ", "ti. me ")) {
            field.text = ""
            text.forEach { if (it == '\n') session.newLine() else session.enter(it.toString()) }
            assertEquals(text, field.all)
            session.newLine()
        }
        val careful = TypingSession(FakeField(), FakeEngine("time", slips = slips), suggests = true)
        careful.enter("ti me ")
        field.text = ""
        session.enter("t")
        session.pick("ti")
        session.enter("me ")
        assertEquals("ti me ", field.all)
    }
}
