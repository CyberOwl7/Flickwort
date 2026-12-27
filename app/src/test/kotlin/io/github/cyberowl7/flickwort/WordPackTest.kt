// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import io.github.cyberowl7.flickwort.typing.Language
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class WordPackTest {
    @Test
    fun `every language has every pack, with the words that the settings show`() {
        for (language in Language.entries) for (pack in WordPack.entries) {
            val words = File("src/main/assets", pack.file(language)).readLines().map { it.substringBefore('\t') }
            val examples = pack.examples(language).split(", ")
            assertTrue(words.containsAll(examples), "${pack.file(language)} has no ${examples - words.toSet()}")
        }
    }
}
