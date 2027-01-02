// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsSearchTest {
    private val settings = listOf(
        Setting(Screen.TOUCH, "Hold time", "How long to hold a key for its number."),
        Setting(Screen.APPEARANCE, "Always show the number row"),
        Setting(Screen.LANGUAGES, "Español", "Spanish"),
        Setting(Screen.ABOUT, "Mit Maßen"),
        Setting(Screen.APPEARANCE, "Renumber"),
    )

    private fun find(query: String) = SettingsSearch.find(query, settings).map { it.title }

    @Test
    fun `titles come before what is said about a setting, and whole words before parts`() =
        assertEquals(listOf("Always show the number row", "Renumber", "Hold time"), find("number"))

    @Test
    fun `all words have to be there, in any order`() {
        assertEquals(listOf("Always show the number row"), find("row  num"))
        assertEquals(emptyList(), find("number vibrate"))
    }

    @Test
    fun `accents and capitals don't matter`() {
        assertEquals(listOf("Español"), find("ESPANOL"))
        assertEquals(listOf("Español"), find("spanish"))
        assertEquals(listOf("Mit Maßen"), find("massen"))
    }

    @Test
    fun `nothing is found for nothing`() = assertEquals(emptyList(), find("  "))
}
