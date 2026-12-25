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
}
