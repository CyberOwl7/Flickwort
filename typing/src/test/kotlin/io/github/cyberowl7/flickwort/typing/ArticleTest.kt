// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArticleTest {
    @Test fun `finds the Afrikaans article`() {
        assertEquals("", beforeArticle("'n "))
        assertEquals("Ja. ", beforeArticle("Ja. ’n "))
        assertEquals("dit is ", beforeArticle("dit is 'n"))
        for (other in listOf("", "n ", "'", "dit is ", "ma'n ", "'s ")) assertNull(beforeArticle(other), other)
    }

    @Test fun `knows an apostrophe that a word starts with`() {
        for (text in listOf("'", "dit is '", "ja\n’")) assertTrue(startsWithApostrophe(text), text)
        for (text in listOf("", "foto'", "'n", "' ")) assertFalse(startsWithApostrophe(text), text)
    }
}
