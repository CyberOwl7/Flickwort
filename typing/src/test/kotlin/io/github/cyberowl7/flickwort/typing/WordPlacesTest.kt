// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordPlacesTest {
    private fun place(vararg widths: Float, room: Float = 210f) = WordPlaces.of(widths.toList(), best = 1, room, margin = 12f, least = 40f)

    private fun WordPlaces.widths() = edges.zipWithNext { from, to -> to - from }

    @Test
    fun `short words share the room equally, also if some are missing`() {
        for (places in listOf(place(20f, 50f, 30f), place(0f, 50f, 0f), place(0f, 0f, 0f))) {
            assertNotNull(places).widths().forEach { assertEquals(70f, it, 0.01f) }
            assertEquals(listOf(1f, 1f, 1f), places.scales)
        }
    }

    @Test
    fun `a long word takes what short ones leave`() {
        val places = assertNotNull(place(75f, 25f, 25f))
        assertEquals(87f, places.widths()[0], 0.01f)
        assertEquals(places.widths()[1], places.widths()[2], 0.01f)
        assertEquals(1f, places.scales[0])
    }

    @Test
    fun `three long words get smaller together, the best one less`() {
        val widths = floatArrayOf(80f, 78f, 82f)
        val places = assertNotNull(place(*widths, room = 220f))
        assertTrue(places.scales[0] < 1 && places.scales[0] == places.scales[2])
        assertTrue(places.scales[1] >= WordPlaces.SMALLEST_BEST)
        for (index in widths.indices) assertTrue(places.widths()[index] >= widths[index] * places.scales[index] + 11.99f)
        assertEquals(220f, places.edges.last(), 0.01f)
    }

    @Test
    fun `words that no size makes fit have no places`() = assertNull(place(140f, 140f, 140f))

    @Test
    fun `the best word is in the middle of the room, whatever is next to it`() {
        for (places in listOf(place(300f, 30f, 0f), place(0f, 30f, 300f), place(300f, 30f))) {
            val edges = assertNotNull(places).edges
            assertTrue(edges[1] < 105 && edges[2] > 105)
        }
    }

    @Test
    fun `no place is too small for a finger`() = assertTrue(assertNotNull(place(90f, 8f, 90f)).widths()[1] >= 40)
}
