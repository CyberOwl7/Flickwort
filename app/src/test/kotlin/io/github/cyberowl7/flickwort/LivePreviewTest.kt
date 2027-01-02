// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import io.github.cyberowl7.flickwort.typing.Speech
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LivePreviewTest {
    /** Translates from the [language], if it [can]. */
    private class Fake(private val language: String, private val can: Boolean = true) : TranslationService {
        var asked = 0
        override val title = "Fake"
        override val languages = listOf("en", "de")
        override fun languageOf(text: String) = language
        override fun translate(text: String, from: String?, to: String, cancelled: AtomicBoolean): Translation? {
            asked++
            if (!can) throw TranslationException(TranslationProblem.MISSING)
            return if (cancelled.get()) null else Translation("Hello my friend", language)
        }
    }

    private val pirate = PreviewChoice(null, setOf(Speech.PIRATE))

    private fun turn(choice: PreviewChoice, service: Fake, text: String, cancelled: Boolean = false) =
        turnInto(choice, service, text, AtomicBoolean(cancelled))?.translation?.text

    @Test
    fun `translates what is not in that language yet`() {
        assertEquals("Hello my friend ", turn(PreviewChoice("en"), Fake("de"), "Hallo mein Freund "))
        val service = Fake("en")
        assertEquals("Hi", turn(PreviewChoice("en"), service, "Hi"))
        assertEquals(0, service.asked)
    }

    @Test
    fun `turns other languages into English before it gets funny`() {
        val said = Speech.PIRATE.say("Hello my friend")
        assertEquals(said, turn(pirate, Fake("en"), "Hello my friend"))
        assertEquals(said, turn(pirate, Fake("de"), "Hallo mein Freund"))
    }

    @Test
    fun `is still funny without a translation`() {
        assertEquals(Speech.PIRATE.say("Hallo my Freund"), turn(pirate, Fake("de", can = false), "Hallo my Freund"))
        assertFailsWith<TranslationException> { turn(PreviewChoice("en"), Fake("de", can = false), "Hallo") }
    }

    @Test
    fun `stops when nobody waits`() = assertNull(turn(pirate, Fake("de"), "Hallo", cancelled = true))

    @Test
    fun `remembers what was chosen`() {
        for (choice in listOf(PreviewChoice("de"), pirate, pirate.toggle(Speech.UWU))) assertEquals(choice, PreviewChoice.of(choice.toString()))
    }

    @Test
    fun `mixes, but one always stays`() {
        val both = pirate.toggle(Speech.UWU)
        assertEquals(Speech.PIRATE_UWU, both.speech)
        assertEquals(Speech.UWU, both.toggle(Speech.PIRATE).speech)
        assertEquals(pirate, pirate.toggle(Speech.PIRATE))
        assertEquals(pirate, PreviewChoice("de").toggle(Speech.PIRATE))
    }
}
