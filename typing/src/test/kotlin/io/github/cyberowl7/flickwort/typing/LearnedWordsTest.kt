// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HiddenWordsTest {
    private val hidden = HiddenWords()

    @Test fun `hides a word with and without a capital until it is shown again`() {
        assertTrue(hidden.hide("Morgen"))
        assertFalse(hidden.hide("morgen"))
        assertTrue("morgen" in hidden && "MORGEN" in hidden)
        assertEquals(listOf("Morgen"), hidden.words)
        assertTrue(hidden.show("morgen"))
        assertFalse(hidden.show("morgen"))
        assertEquals("", hidden.toString())
    }

    @Test fun `survives being stored`() {
        listOf("zebra", "Äpfel", "can't").forEach(hidden::hide)
        val restored = HiddenWords(hidden.toString())
        assertEquals(hidden.words, restored.words)
        assertEquals(setOf("zebra", "Äpfel", "can't"), restored.words.toSet())
        assertFalse(HiddenWords().hide(""))
        assertFalse(HiddenWords().hide("a\nb"))
    }
}

class LearnedWordsTest {
    private val learned = LearnedWords()

    @Test fun `learns a word that was put back at once`() {
        assertTrue(learned.learn("yeet"))
        assertFalse(learned.learn("yeet"))
        assertEquals(listOf("yeet"), learned.words)
    }

    @Test fun `learns an unknown word after seeing it three times`() {
        assertFalse(learned.notice("Eilidh"))
        assertFalse(learned.notice("Eilidh"))
        assertTrue(learned.words.isEmpty())
        assertTrue(learned.notice("Eilidh"))
        assertEquals(listOf("Eilidh"), learned.words)
    }

    @Test fun `the last way to write a word counts`() {
        learned.learn("eilidh")
        assertTrue(learned.learn("Eilidh"))
        assertEquals(listOf("Eilidh"), learned.words)
    }

    @Test fun `stores nothing that could be a secret`() {
        for (text in listOf("", "'", "hunter2", "4111", "a b", "a\tb", "x@y", "a".repeat(41))) assertFalse(learned.learn(text))
        assertEquals("", learned.toString())
    }

    @Test fun `survives being stored`() {
        learned.learn("Straßenfest")
        learned.learn("y'all")
        repeat(2) { learned.notice("yeet") }
        val restored = LearnedWords(learned.toString())
        assertEquals(listOf("Straßenfest", "y'all"), restored.words)
        assertTrue(restored.notice("yeet"))
        assertEquals(emptyList(), LearnedWords("broken\n\t3\nx\ty\n").words)
    }

    @Test fun `parts of words that were noticed do not count`() {
        repeat(5) {
            learned.notice("tomo")
            learned.unnotice("tomo")
        }
        assertEquals("", learned.toString())
        learned.learn("yeet")
        learned.unnotice("yeet")
        assertEquals(listOf("yeet"), learned.words)
    }

    @Test fun `forgets`() {
        learned.learn("yeet")
        learned.learn("bougie")
        learned.forget("yeet")
        assertEquals(listOf("bougie"), learned.words)
        learned.forgetAll()
        assertEquals("", learned.toString())
    }

    @Test fun `makes room by dropping words that are not learned yet`() {
        fun word(index: Int) = "w" + index.toString().map { 'a' + (it - '0') }.joinToString("")
        learned.learn("yeet")
        learned.notice("once")
        repeat(4999) { learned.learn(word(it)) }
        assertEquals(5000, learned.words.size)
        assertTrue("yeet" in learned.words)
        learned.learn("new")
        assertEquals(5000, learned.words.size)
        assertFalse("yeet" in learned.words)
    }
}
