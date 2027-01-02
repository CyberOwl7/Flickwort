// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LookTest {
    private val rest = 52f

    @Test fun `on usual screens rows are as high as the user wants`() {
        for (rowHeight in Look.ROW_HEIGHTS) assertEquals(rowHeight.toFloat(), fitting(rowHeight, screen = 832f))
    }

    @Test fun `on low screens a third is left to the app`() {
        for (rowHeight in Look.ROW_HEIGHTS) for (hasNumberRow in listOf(true, false)) {
            val height = fitting(rowHeight, screen = 320f, hasNumberRow) * KeyboardLayout.rows(hasNumberRow) + rest
            assertTrue(height < 320 * 2 / 3f, "$rowHeight takes $height")
        }
    }

    @Test fun `rows are never less than nothing`() = assertEquals(0f, fitting(58, screen = 50f))

    @Test fun `every quick choice can also be made with the sliders`() {
        for (fit in Fit.entries) fit.on(Look()).let { look ->
            assertTrue(look.rowHeight in Look.ROW_HEIGHTS && look.keyGap in Look.KEY_GAPS && look.rowGap in Look.ROW_GAPS, fit.name)
            assertTrue(look.edge in Look.EDGES && look.lift in Look.LIFTS, fit.name)
        }
    }

    @Test fun `a quick choice changes nothing but the spacing`() {
        val look = Look(shape = KeyShape.ROUND, showsNumberRow = true)
        assertEquals(Fit.ORIGINAL, Fit.of(look))
        assertEquals(look, Fit.ORIGINAL.on(Fit.INWARD.on(look)))
        assertEquals(null, Fit.of(look.copy(edge = 8)))
    }

    @Test fun `text follows the phone unless the user chose a size`() {
        assertEquals(1.3f, TextSize.PHONE.scale(1.3f))
        assertEquals(1f, TextSize.PHONE.scale(0.85f))
        assertEquals(1.5f, TextSize.PHONE.scale(2f), "keys have no room for more")
        assertEquals(1f, TextSize.NORMAL.scale(2f))
        assertEquals(1.5f, TextSize.LARGEST.scale(1f))
    }

    private fun fitting(rowHeight: Int, screen: Float, hasNumberRow: Boolean = false) =
        Look.fittingRow(rowHeight.toFloat(), KeyboardLayout.rows(hasNumberRow), rest, screen)
}
