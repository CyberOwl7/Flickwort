// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProofreaderTest {
    @Test fun `checks short texts at once`() {
        assertEquals(listOf(0 until 5), partsOf("hello"))
        assertEquals(emptyList(), partsOf(""))
    }

    @Test fun `splits long texts between words without losing any`() {
        val sentence = "This is a sentence with several words. "
        val texts = listOf(sentence.repeat(50), "word ".repeat(400), "x".repeat(2000), "line\n".repeat(300) + "y".repeat(700))
        for (text in texts) {
            val parts = partsOf(text)
            assertEquals(text, parts.joinToString("") { text.substring(it) })
            assertTrue(parts.all { !it.isEmpty() && it.last - it.first < 601 })
        }
        assertTrue(partsOf(texts[0]).dropLast(1).all { texts[0].substring(it).endsWith(". ") })
        assertTrue(partsOf(texts[1]).all { texts[1].substring(it).endsWith("word ") })
    }

    @Test fun `replaces what would move the places of all words behind it`() {
        val text = "x" + "😀".repeat(300) + " hello"
        val rest = text.substring(partsOf(text)[1])
        assertEquals("\uDE00 hello", rest)
        assertEquals("\uFFFD hello", rest.wellFormed())
        assertEquals("a\uFFFDb\uFFFD", "a\u0000b\uD83D".wellFormed())
        assertEquals("\uFFFD😀\uFFFD", "\uD83D😀\uDE00".wellFormed())
        assertEquals("fine 😀 text", "fine 😀 text".wellFormed())
    }

    @Test fun `offers no learned words while the phone is locked`() {
        assertEquals(listOf("bad"), unofferedWords(listOf("Kaelyn"), listOf("bad"), isLocked = false))
        assertEquals(listOf("bad", "Kaelyn"), unofferedWords(listOf("Kaelyn"), listOf("bad"), isLocked = true))
    }
}
