// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SplitTest {
    private val split = Split(widestColumn = 52f, leastGap = 90f)
    private val pages = Page.entries.filter { it.canBeSplit }

    private fun layout(width: Float = 1280f, page: Page = Page.LETTERS, language: Language = Language.ENGLISH, hasNumberRow: Boolean = false) =
        KeyboardLayout(page, width, 232f, language = language, hasLanguageKey = true, hasNumberRow = hasNumberRow, split = split)

    private fun KeyboardLayout.places(letter: Char) = keys.filter { it.letter == letter }
    private fun KeyboardLayout.repeated() = keys.groupBy { it.action }.filterValues { it.size > 1 }.keys

    @Test fun `letters in the middle and the space bar are on both halves`() {
        val space = KeyAction.Space
        assertEquals(setOf(KeyAction.Type('g'), KeyAction.Type('v'), space), layout().repeated())
        assertEquals(setOf(KeyAction.Type('z'), KeyAction.Type('h'), space), layout(language = Language.GERMAN).repeated())
    }

    @Test fun `every key is inside its half, next to the one before, and found at its center`() {
        for (width in listOf(560f, 673f, 1280f)) for (language in Language.entries) for (page in pages) for (hasNumberRow in listOf(false, true)) {
            val layout = layout(width, page, language, hasNumberRow)
            val name = "$width $language $page $hasNumberRow"
            assertTrue(width - 2 * layout.halfWidth >= 89.9f, name)
            for (key in layout.keys) {
                assertEquals(key, layout.keyAt(key.centerX, key.centerY), name)
                val half = if (key.centerX < width / 2) 0f..layout.halfWidth else width - layout.halfWidth..width
                assertTrue(key.left >= half.start - 0.01f && key.right <= half.endInclusive + 0.01f, "$name $key")
            }
            for (row in layout.keys.groupBy { it.top }.values) {
                assertEquals(1, row.zipWithNext().count { (a, b) -> b.left - a.right > 1 }, name)
            }
        }
    }

    @Test fun `without the gap, all keys are where they are on a keyboard that is not split`() {
        for (language in Language.entries) for (page in pages) {
            val layout = layout(page = page, language = language)
            val joined = layout.joined
            assertFalse(joined.isSplit)
            assertEquals(layout.columnWidth, joined.columnWidth, 0.001f)
            for (key in layout.keys) {
                val place = layout.join(key)
                // the space bar has a part on each side, everything else is there as a whole
                val x = layout.join(key.centerX, key.centerY)
                if (key.action == KeyAction.Space) assertTrue(x in place.left..place.right) else assertEquals(place.centerX, x, 0.01f, "$language $key")
            }
        }
    }

    @Test fun `only a tap a little beside a half counts, as one on its edge`() {
        val layout = layout()
        val t = layout.places('t').single()
        assertFalse(layout.isInGap(t.right + 20, t.centerY))
        assertEquals('t', layout.keyAt(t.right + 20, t.centerY).letter)
        assertEquals(t.right, layout.join(t.right + 20, t.centerY))
        val y = layout.places('y').single()
        assertFalse(layout.isInGap(y.left - 20, y.centerY))
        assertEquals('y', layout.keyAt(y.left - 20, y.centerY).letter)
        assertEquals(layout.join(y).left, layout.join(y.left - 20, y.centerY), 0.01f)
        assertTrue(layout.isInGap(640f, t.centerY))
        assertTrue(layout.isInGap(t.right + 30, t.centerY) && layout.isInGap(y.left - 30, y.centerY))
        assertFalse(layout.isInGap(0f, layout.places('a').single().centerY))
    }

    @Test fun `pads and panels stay whole, and so does everything without a split`() {
        for (page in Page.entries - pages.toSet()) {
            val whole = KeyboardLayout(page, 1280f, 232f).keys
            assertEquals(whole, KeyboardLayout(page, 1280f, 232f, split = split).keys, "$page")
        }
        val layout = KeyboardLayout(Page.LETTERS, 1000f, 580f)
        assertSame(layout, layout.joined)
        assertFalse(layout.isInGap(500f, 100f))
        assertEquals(500f, layout.join(500f, 100f))
    }

    @Test fun `a glide loses the way between the halves and the time that took`() {
        val layout = layout()
        val (from, to) = layout.places('t').single() to layout.places('y').single()
        val stroke = Stroke(layout, from, Gestures(glides = true), PathPoint(from.centerX, from.centerY, 0))
        val steps = 100
        for (step in 1..steps) stroke.moveTo(PathPoint(from.centerX + (to.centerX - from.centerX) * step / steps, from.centerY, step * 10L))
        assertEquals(Stroke.Kind.GLIDE, stroke.kindAt(1000))
        val path = stroke.joinedPath
        assertEquals(from.centerX, path.first().x)
        assertEquals(layout.join(to).centerX, path.last().x, 0.01f)
        assertTrue(path.zipWithNext().all { (a, b) -> b.x >= a.x && b.timeMs >= a.timeMs })
        assertTrue(path.zipWithNext().all { (a, b) -> b.x - a.x < 10 }, "it must not jump")
        assertTrue(path.last().timeMs < 300, "${path.last().timeMs} ms")
        assertEquals(1000, stroke.path.last().timeMs)
    }

    @Test fun `on one half, a letter in the middle is glided where it always was`() {
        val layout = layout()
        for (key in layout.places('g')) {
            val stroke = Stroke(layout, key, Gestures(glides = true), PathPoint(key.centerX, key.centerY, 0))
            assertEquals(layout.join(key).centerX, stroke.joinedPath.single().x, 0.01f)
        }
    }

    @Test fun `a glide over both copies of a letter does not jump back`() {
        val layout = layout()
        val (from, to) = layout.places('l').single() to layout.places('a').single()
        for ((start, end) in listOf(from to to, to to from)) {
            val stroke = Stroke(layout, start, Gestures(glides = true), PathPoint(start.centerX, start.centerY, 0))
            for (step in 1..200) stroke.moveTo(PathPoint(start.centerX + (end.centerX - start.centerX) * step / 200, start.centerY, step * 5L))
            val path = stroke.joinedPath.map { it.x }
            assertEquals(if (start == from) path.sortedDescending() else path.sorted(), path)
            assertEquals(layout.join(end).centerX, path.last(), 0.01f)
        }
    }

    @Test fun `without a split, there is only one path`() {
        val layout = KeyboardLayout(Page.LETTERS, 1000f, 580f)
        val stroke = Stroke(layout, layout.keys.first(), Gestures(glides = true), PathPoint(10f, 10f, 0))
        stroke.moveTo(PathPoint(500f, 10f, 100))
        assertSame(stroke.path, stroke.joinedPath)
    }
}
