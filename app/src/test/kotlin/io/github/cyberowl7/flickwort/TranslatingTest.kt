// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TranslatingTest {
    /** Says what it was asked for. The text is in the [language], which [tells] before it translates or only after that. */
    private class Fake(private val language: String, private val tells: Boolean) : TranslationService {
        val asked = ArrayList<Pair<String?, String>>()
        override val title = "Fake"
        override val languages = listOf("en", "de", "nl")
        override fun languageOf(text: String) = language.takeIf { tells }
        override fun translate(text: String, from: String?, to: String, cancelled: AtomicBoolean): Translation? {
            asked += from to to
            return if (cancelled.get()) null else Translation("[$text]", from ?: language)
        }
    }

    private fun translate(service: Fake, text: String = "Hallo", from: String? = null, cancelled: Boolean = false) =
        translateInto(service.languages, service, text, from, AtomicBoolean(cancelled))

    @Test
    fun `translates into the first language that the text is not in`() {
        val phone = Fake("en", tells = true)
        assertEquals("de", translate(phone)?.to)
        assertEquals(listOf<Pair<String?, String>>("en" to "de"), phone.asked)
    }

    @Test
    fun `asks again if a service finds out that the text was in that language`() {
        val service = Fake("en", tells = false)
        assertEquals(TranslationState.Done(Translation("[Hallo]", "en"), "de"), translate(service))
        assertEquals(listOf<Pair<String?, String>>(null to "en", null to "de"), service.asked)
    }

    @Test
    fun `believes what the user says about the language`() {
        val phone = Fake("en", tells = true)
        assertEquals(TranslationState.Done(Translation("[Hallo]", "nl"), "en"), translate(phone, from = "nl"))
    }

    @Test
    fun `keeps the space around the text`() = assertEquals("\n [Hallo]  ", translate(Fake("de", tells = true), "\n Hallo  ")?.translation?.text)

    @Test
    fun `stops when nobody waits`() = assertNull(translate(Fake("de", tells = true), cancelled = true))

    @Test
    fun `needs another language`() {
        val error = assertFailsWith<TranslationException> { translateInto(listOf("de"), Fake("de", tells = true), "Hallo", null, AtomicBoolean()) }
        assertEquals(TranslationProblem.MISSING, error.problem)
    }

    @Test
    fun `goes by way of English`() {
        assertEquals(listOf("de" to "en"), PhoneTranslator.steps("de", "en"))
        assertEquals(listOf("en" to "nl"), PhoneTranslator.steps("en", "nl"))
        assertEquals(listOf("de" to "en", "en" to "nl"), PhoneTranslator.steps("de", "nl"))
    }
}
