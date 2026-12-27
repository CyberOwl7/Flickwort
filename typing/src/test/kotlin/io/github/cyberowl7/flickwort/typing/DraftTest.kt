// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Reads a word for every ten points, and is sure of all but the last two. */
private class CountingEngine : SuggestionEngine {
    val asked = ArrayList<Pair<Int, String>>()

    /** How many points the finger moves before the first letter. */
    var late = 0

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) = Suggestions()
    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.map { null }
    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) =
        listOf(name(path.first(), capitals), "other")
    override fun knows(word: String) = true

    override fun glideSentence(path: List<PathPoint>, capitals: Capitals, before: String): StrokeSentence {
        asked += path.size to before
        val words = path.indices.chunked(10).mapIndexed { index, part ->
            StrokeWord(name(path[part.first()], if (index == 0) capitals else Capitals.NONE), part.first() + late, part.last())
        }
        return StrokeSentence(words, settled = (words.size - 2).coerceAtLeast(0))
    }

    /** Which word is wrong, and what is right. */
    var wrong: Pair<String, String>? = null
    val mended = ArrayList<String>()

    override fun mend(text: String, ends: Boolean): List<TextChange> {
        mended += text
        val (old, new) = wrong ?: return emptyList()
        return Regex("\\b$old\\b(?=.* )").findAll(text).map { TextChange(it.range.first, it.range.last + 1, new) }.toList()
    }

    private fun name(start: PathPoint, capitals: Capitals) =
        "word" + ('a' + start.x.toInt() / 10) .let { if (capitals == Capitals.FIRST) "$it".uppercase() else "$it" }
}

/** Works whenever the test says so. */
private class SlowBackground : Background {
    private val waiting = ArrayDeque<Pair<Runnable, () -> Unit>>()
    var drafts = 0

    override fun run(work: Runnable, then: () -> Unit) {
        waiting += work to then
    }

    override fun onSuggestions() = Unit
    override fun onTyped() = Unit

    override fun onDraft() {
        drafts++
    }

    fun work() {
        while (true) {
            val (work, then) = waiting.removeFirstOrNull() ?: return
            work.run()
            then()
        }
    }
}

class DraftTest {
    private val engine = CountingEngine()
    private val background = SlowBackground()
    private val field = CursorField("")
    private var commas: (String) -> List<Int> = { emptyList() }
    private val session = TypingSession(
        field, engine, suggests = true, corrects = { true }, background = background, missingCommas = { commas(it) },
        mends = { true }, wantsCapital = { it.isEmpty() },
    )
    private val path = ArrayList<PathPoint>()

    private fun moveTo(points: Int, capitals: Capitals = Capitals.NONE) {
        while (path.size < points) path += PathPoint(path.size.toFloat(), 0f, path.size * 8L)
        session.draw(path, capitals)
    }

    private fun lift(capitals: Capitals = Capitals.NONE) {
        session.glide(path, capitals)
        background.work()
        path.clear()
    }

    @Test fun `reads all of the path until a word is certain`() {
        engine.late = 3
        for (points in listOf(8, 14, 20)) {
            moveTo(points)
            background.work()
        }
        assertEquals(listOf(8, 14, 20), engine.asked.map { it.first })
    }

    @Test fun `shows the words while the finger moves, and writes them when it lifts`() {
        moveTo(25)
        background.work()
        assertEquals("worda wordb wordc" to 5, session.draftText)
        assertEquals("", field.text)
        moveTo(40)
        background.work()
        assertEquals("worda wordb wordc wordd" to 11, session.draftText)
        lift()
        assertEquals("worda wordb wordc wordd", field.text)
        assertEquals("", session.draftText.first)
        assertEquals(listOf("wordd", "other"), session.suggestions)
    }

    @Test fun `reads only what is not certain yet`() {
        moveTo(50)
        background.work()
        moveTo(60)
        background.work()
        lift()
        assertEquals(listOf(50 to "", 30 to "worda wordb wordc ", 20 to "worda wordb wordc wordd "), engine.asked)
        assertEquals("worda wordb wordc wordd worde wordf", field.text)
    }

    @Test fun `does not ask again while the engine is busy`() {
        moveTo(20)
        moveTo(30)
        moveTo(40)
        assertEquals("" to 0, session.draftText)
        background.work()
        assertEquals(2, engine.asked.size)
        assertEquals("worda wordb wordc wordd", session.draftText.first)
    }

    @Test fun `one word is a glide like any other`() {
        moveTo(8)
        lift()
        assertEquals("worda", field.text)
        assertEquals(listOf("worda", "other"), session.suggestions)
    }

    @Test fun `goes on after the text that is there`() {
        moveTo(20, Capitals.FIRST)
        lift(Capitals.FIRST)
        assertEquals("wordA wordb", field.text)
        moveTo(20)
        lift()
        assertEquals("wordA wordb worda wordb", field.text)
    }

    @Test fun `commas come with the words`() {
        commas = { text -> if (text.startsWith("worda wordb")) listOf(5) else emptyList() }
        moveTo(30)
        background.work()
        assertEquals("worda, wordb wordc", session.draftText.first)
        lift()
        assertEquals("worda, wordb wordc", field.text)
    }

    @Test fun `shows and writes the words with the right grammar`() {
        engine.wrong = "wordb" to "words"
        moveTo(40)
        background.work()
        assertEquals("worda words wordc wordd" to 11, session.draftText)
        lift()
        assertEquals("worda words wordc wordd", field.text)
        assertEquals(listOf("wordd", "other"), session.suggestions)
        session.undo()
        assertEquals("worda wordb wordc wordd", field.text)
        session.undo()
        assertEquals("", field.text)
    }

    @Test fun `a longer word moves the end of what is certain`() {
        engine.wrong = "worda" to "one more"
        moveTo(40)
        background.work()
        assertEquals("one more wordb wordc wordd" to 14, session.draftText)
    }

    @Test fun `the engine is only asked about the grammar in the background`() {
        moveTo(30)
        background.work()
        engine.mended.clear()
        session.glide(path, Capitals.NONE)
        background.work()
        assertEquals(1, engine.mended.count { it == "worda wordb wordc" })
    }

    @Test fun `undo takes back the whole stroke`() {
        moveTo(20)
        lift()
        moveTo(30)
        lift()
        assertTrue(session.canUndo)
        session.undo()
        assertEquals("worda wordb", field.text)
        session.undo()
        assertEquals("", field.text)
    }

    @Test fun `backspace takes back the last word`() {
        moveTo(30)
        lift()
        session.backspace()
        assertEquals("worda wordb ", field.text)
    }

    @Test fun `a stroke that was none leaves nothing behind`() {
        moveTo(20)
        background.work()
        session.dropDraft()
        assertEquals("", session.draftText.first)
        background.work()
        assertEquals("", field.text)
        assertFalse(session.canUndo)
    }

    @Test fun `a key right after the stroke waits for it`() {
        moveTo(20)
        session.glide(path, Capitals.NONE)
        session.space(0)
        background.work()
        assertEquals("worda wordb ", field.text)
        assertEquals("", session.draftText.first)
    }

    @Test fun `a glide inside a word takes its place`() {
        val field = CursorField("one twoo three")
        field.select(6, 6)
        val session = TypingSession(field, engine, suggests = true, background = background)
        repeat(20) { path += PathPoint(it.toFloat(), 0f, 0) }
        session.draw(path, Capitals.NONE)
        session.glide(path, Capitals.NONE)
        background.work()
        assertEquals("one worda wordb three", field.text)
    }
}
