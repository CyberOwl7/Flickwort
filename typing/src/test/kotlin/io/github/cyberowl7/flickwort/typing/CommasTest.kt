// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals

/** Knows every word but "dsas", which becomes "dass", and glides "dass". Changes "das" before "er" into "dass". */
private object DassEngine : SuggestionEngine {
    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) = Unit
    override fun suggest(touches: List<Touch>, before: String, limit: Int) =
        if (touches.joinToString("") { it.typed.toString() } == "dsas") Suggestions(listOf("dass"), "dass") else Suggestions(listOf("dass"))

    override fun revise(words: List<FinishedWord>, before: String, ends: Boolean) = words.mapIndexed { index, word ->
        "dass".takeIf { word.shown == "das" && words.getOrNull(index + 1)?.shown == "er" }
    }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int) = listOf("dass", "das")
    override fun knows(word: String) = word != "dsas"
}

class CommasTest {
    private val field = CursorField("")

    /** A comma belongs before each "dass", and before "der" once the word behind it is there. */
    private val session = TypingSession(
        field, DassEngine, suggests = true, corrects = { true },
        isQuestion = { it.startsWith("weißt du") },
        missingCommas = { text -> Regex("(?<=\\w) (?=dass$|dass |der \\w+$)").findAll(text).map { it.range.first }.toList() },
    )
    private val path = listOf(PathPoint(0f, 0f, 0))
    private var now = 0L

    private fun type(text: String) {
        for (char in text) {
            now += 1000
            when (char) {
                ' ' -> session.space(now)
                '\n' -> session.newLine()
                '<' -> session.backspace()
                else -> session.type(Touch(0f, 0f, now, char))
            }
        }
    }

    private fun assertTypes(expected: String, keys: String) {
        type(keys)
        assertEquals(expected, field.text)
    }

    /** The app empties the field. */
    private fun send() {
        session.finish()
        field.select(0, field.text.length)
        field.commit("")
        session.finish()
    }

    @Test fun `a comma comes with the word that needs it`() {
        assertTypes("ich glaube dass", "ich glaube dass")
        assertTypes("ich glaube, dass ", " ")
        assertTypes("ich glaube, dass er kommt.", "er kommt.")
    }

    @Test fun `or with the word after that`() {
        assertTypes("der Mann der ", "der Mann der ")
        assertTypes("der Mann der da", "da")
        assertTypes("der Mann, der da ", " ")
    }

    @Test fun `a period or a line can also finish the word`() {
        assertTypes("er sagt, dass.", "er sagt dass.")
        assertTypes("er sagt, dass. er sagt, dass\n", " er sagt dass\n")
    }

    @Test fun `commas that are there stay the only ones`() {
        assertTypes("ich glaube, dass er ", "ich glaube, dass er ")
    }

    @Test fun `backspace takes the comma back for good`() {
        assertTypes("ich glaube dass ", "ich glaube dass <")
        assertTypes("ich glaube dass er kommt ", "er kommt ")
        assertTypes("ich glaube dass er kommt. ich glaube, dass ", "<. ich glaube dass ")
    }

    @Test fun `a comma that was deleted by hand does not come back`() {
        assertTypes("ich glaube, dass", "ich glaube dass x<<")
        assertTypes("ich glaube dass er ", "<<<<<< dass er ")
    }

    @Test fun `the same message gets it again`() {
        assertTypes("ich glaube, dass ", "ich glaube dass ")
        send()
        assertTypes("ich glaube, dass ", "ich glaube dass ")
    }

    @Test fun `undo takes back the comma first`() {
        type("ich glaube dass ")
        session.undo()
        assertEquals("ich glaube dass ", field.text)
        type("er ")
        assertEquals("ich glaube dass er ", field.text)
        session.undo()
        session.undo()
        assertEquals("ich glaube ", field.text)
    }

    @Test fun `works together with corrections`() {
        assertTypes("ich glaube, dass ", "ich glaube dsas ")
        assertTypes("ich glaube dass ", "<")
        assertTypes("ich glaube dsas ", "<")
        assertTypes("ich glaube dsas. er sagt, dass er ", "<. er sagt das er ")
    }

    @Test fun `works together with question marks`() {
        assertTypes("weißt du, dass?", "weißt du dass.")
        assertTypes("weißt du, dass.", "<")
        assertTypes("weißt du dass.", "<")
        assertTypes("weißt du dass", "<")
    }

    @Test fun `a period behind the space leaves the comma alone`() {
        assertTypes("er sagt, dass .", "er sagt dass .")
    }

    @Test fun `glided words get it when they are finished`() {
        type("er sagt ")
        session.glide(path, Capitals.NONE)
        assertEquals("er sagt dass", field.text)
        session.pick("das")
        assertEquals("er sagt das ", field.text)
        session.backspace()
        type("<<<")
        session.glide(path, Capitals.NONE)
        session.glide(path, Capitals.NONE)
        assertEquals("er sagt, dass dass", field.text)
        type(".")
        assertEquals("er sagt, dass, dass.", field.text)
    }

    @Test fun `undo takes back a comma without the word that came with it`() {
        type("er sagt ")
        session.glide(path, Capitals.NONE)
        session.glide(path, Capitals.NONE)
        assertEquals("er sagt, dass dass", field.text)
        session.undo()
        assertEquals("er sagt, dass ", field.text)
        session.undo()
        assertEquals("er sagt dass ", field.text)
    }

    @Test fun `also before a typed word, a space or a picked word`() {
        for (next in listOf("er", " ")) {
            type("er sagt ")
            session.glide(path, Capitals.NONE)
            type(next)
            assertEquals("er sagt, dass $next".trimEnd(), field.text.trimEnd())
            send()
        }
        type("er sagt d")
        session.pick("dass")
        assertEquals("er sagt, dass ", field.text)
        type("er ")
        assertEquals("er sagt, dass er ", field.text)
    }

    @Test fun `text that was there before stays as it is`() {
        type("er sagt dass<")
        session.insert("er sagt dass er")
        val before = field.text
        type(" kommt ")
        assertEquals("$before kommt ", field.text)
    }
}
