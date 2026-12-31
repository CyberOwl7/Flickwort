// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Holds every theme to the contrasts that WCAG 2 asks for: 4.5 for text, and here 7 for the letters. */
class KeyboardThemeTest {
    @Test fun `letters stand out on keys and on the background`() = check(7.0) {
        // some key designs put the letters straight on the background
        listOf(text to key, text to background, text to backgroundEnd)
    }

    @Test fun `all other text is readable`() = check(4.5) {
        listOf(
            text to pressed, text to popup, functionText to functionKey, onAccent to accent,
            faint to key, faint to background, faint to backgroundEnd,
            accentText to key, accentText to background,
        )
    }

    @Test fun `with high contrast even faint text is easy to read`() = check(9.0, listOf(KeyboardTheme.CONTRAST)) {
        listOf(text to key, text to functionKey, text to background, faint to key, faint to background, onAccent to accent)
    }

    @Test fun `each brightness has a light or a dark background`() {
        for (theme in KeyboardTheme.entries) {
            assertTrue(luminance(theme.light.background) > 0.5, "$theme light")
            assertTrue(luminance(theme.dark.background) < 0.05, "$theme dark")
            assertTrue(theme.dark.isGradient || luminance(theme.dark.onBlack().background) == 0.0, "$theme black")
            for (palette in listOf(theme.light, theme.dark)) {
                assertTrue(palette.pressed != palette.key && palette.pressed != palette.functionKey, "$theme shows presses")
            }
        }
    }

    @Test fun `the original height is one of the choices`() = assertTrue(Look().rowHeight in Look.ROW_HEIGHTS)

    @Test fun `contrast is measured like WCAG does`() {
        assertEquals(21.0, contrast(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 0.01)
        assertEquals(4.54, contrast(0xFF767676.toInt(), 0xFFFFFFFF.toInt()), 0.01)
    }

    private fun check(needed: Double, themes: List<KeyboardTheme> = KeyboardTheme.entries, pairs: Palette.() -> List<Pair<Int, Int>>) {
        val failures = themes.flatMap { theme ->
            listOf("light" to theme.light, "dark" to theme.dark, "black" to theme.dark.onBlack()).flatMap { (side, palette) ->
                palette.pairs().mapIndexedNotNull { index, (front, back) ->
                    contrast(front, back).takeIf { it < needed }?.let { "$theme $side, pair $index: %.2f".format(it) }
                }
            }
        }
        assertEquals(emptyList(), failures)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (first, second) = luminance(a) to luminance(b)
        return (max(first, second) + 0.05) / (min(first, second) + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color shr shift and 0xFF) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
