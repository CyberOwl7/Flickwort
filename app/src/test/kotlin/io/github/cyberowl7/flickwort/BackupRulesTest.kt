// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class BackupRulesTest {
    @Test
    fun `only these files are ever copied`() {
        val copied = setOf("learned_words.txt", "hidden_words.txt", "shortcuts.txt", "settings.xml")
        for (rules in listOf("backup_rules", "data_extraction_rules")) {
            val text = File("src/main/res/xml/$rules.xml").readText()
            assertEquals(copied, Regex("<include .*path=\"(.*)\"").findAll(text).map { it.groupValues[1] }.toSet(), rules)
        }
    }
}
