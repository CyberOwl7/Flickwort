// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class TipsTest {
    @Test
    fun `every tip has a picture`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        for (tips in Tips.entries) {
            val name = "tips_" + tips.name.lowercase()
            val texts = Regex("<string-array name=\"$name\">(.*?)</string-array>", RegexOption.DOT_MATCHES_ALL).find(strings)!!.groupValues[1]
            assertEquals(Regex("<item>").findAll(texts).count(), 2 * tips.pictures.size, name)
        }
    }
}
