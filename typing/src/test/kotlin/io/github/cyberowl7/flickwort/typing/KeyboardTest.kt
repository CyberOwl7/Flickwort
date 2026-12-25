// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KeyboardLayoutTest {
    @Test fun `every key is found at its center and inside the keyboard`() {
        for (page in Page.entries) {
            val layout = KeyboardLayout(page, 1080f, 800f)
            for (key in layout.keys) {
                assertEquals(key, layout.keyAt(key.centerX, key.centerY), "$page")
                assertTrue(key.left >= -0.01f && key.right <= 1080.01f && key.bottom <= 800.01f, "$page $key")
            }
        }
    }

    @Test fun `every page can delete, go on and has no key twice`() {
        for (page in Page.entries) {
            val actions = KeyboardLayout(page, 1080f, 800f).keys.map { it.action }
            assertTrue(KeyAction.Backspace in actions && KeyAction.Enter in actions, "$page")
            assertEquals(actions.size, actions.toSet().size, "$page")
        }
    }

    @Test fun `taps beside a short row or outside the keyboard go to the closest key`() {
        val layout = KeyboardLayout(Page.LETTERS, 1000f, 800f)
        fun typed(x: Float, y: Float) = layout.keyAt(x, y).letter
        assertEquals('a', typed(1f, 300f))
        assertEquals('l', typed(999f, 300f))
        assertEquals('q', typed(-5f, -5f))
        assertEquals(KeyAction.Enter, layout.keyAt(2000f, 2000f).action)
    }

    @Test fun `every language fills the keyboard, with and without a key to switch`() {
        for (language in Language.entries) for (page in Page.entries) for (hasLanguageKey in listOf(false, true)) {
            val layout = KeyboardLayout(page, 1080f, 800f, language = language, hasLanguageKey = hasLanguageKey)
            val lastRow = layout.keys.filter { it.top == layout.rowHeight * 3 }
            assertEquals(0f, lastRow.first().left, 0.01f, "$language $page")
            assertEquals(1080f, lastRow.last().right, 0.01f, "$language $page")
            for (key in layout.keys) {
                assertEquals(key, layout.keyAt(key.centerX, key.centerY), "$language $page")
                assertTrue(key.left >= -0.01f && key.right <= 1080.01f, "$language $page $key")
            }
            assertEquals(layout.keys.size, layout.keys.map { it.action }.toSet().size, "$language $page")
            val canSwitch = layout.keys.any { it.action == KeyAction.NextLanguage }
            assertEquals(hasLanguageKey && page in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS), canSwitch)
        }
    }

    @Test fun `panels only have the last row, and keys to switch if there is something to switch to`() {
        fun actions(vararg panels: Page) = KeyboardLayout(Page.CLIPBOARD, 1000f, 800f, panels = panels.toList()).keys.map { it.action }
        val common = listOf(KeyAction.Space, KeyAction.Backspace, KeyAction.Enter)
        assertEquals(listOf(KeyAction.Back) + common, actions(Page.CLIPBOARD))
        val both = listOf(KeyAction.GoTo(Page.EMOJIS), KeyAction.GoTo(Page.CLIPBOARD))
        assertEquals(listOf(KeyAction.Back) + both + common, actions(Page.EMOJIS, Page.CLIPBOARD))
        val layout = KeyboardLayout(Page.EMOJIS, 1000f, 800f)
        assertEquals(KeyAction.Back, layout.keyAt(1f, 1f).action)
    }

    @Test fun `German has its own letters and order`() {
        val layout = KeyboardLayout(Page.LETTERS, 1100f, 800f, language = Language.GERMAN)
        assertEquals("qwertzuiopüasdfghjklöäyxcvbnmß", layout.keys.mapNotNull { it.letter }.joinToString(""))
    }

    @Test fun `a number row is above all letters and symbols, and the other keys fill the rest`() {
        for (language in Language.entries) for (page in Page.entries) {
            val layout = KeyboardLayout(page, 1080f, 960f, language = language, hasNumberRow = true)
            for (key in layout.keys) {
                assertEquals(key, layout.keyAt(key.centerX, key.centerY), "$language $page")
                assertTrue(key.left >= -0.01f && key.right <= 1080.01f && key.top >= -0.01f && key.bottom <= 960.01f, "$page $key")
            }
            assertEquals(layout.keys.size, layout.keys.map { it.action }.toSet().size, "$language $page")
            assertEquals(960f, layout.keys.last().bottom, 0.01f, "$language $page")
            assertEquals(layout.lastRowTop, layout.keys.last().top, 0.01f, "$language $page")
            if (page !in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS)) continue
            val digits = layout.keys.take(10)
            assertEquals("1234567890", digits.map { (it.action as KeyAction.Type).char }.joinToString(""), "$language $page")
            assertEquals(0f, digits.first().left, 0.01f, "$language $page")
            assertEquals(1080f, digits.last().right, 0.01f, "$language $page")
            assertTrue(digits.all { it.bottom < layout.rowHeight }, "$language $page")
        }
    }

    @Test fun `the last row stays where it is on every page with a number row`() {
        val tops = Page.entries.filter { it.isPanel || it in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS) }
            .map { KeyboardLayout(it, 1080f, 960f, hasNumberRow = true).lastRowTop }
        assertEquals(1, tops.toSet().size)
    }

    @Test fun `letters hold no digits below a number row, and nothing twice`() {
        for (language in Language.entries) {
            val letters = KeyboardLayout(Page.LETTERS, 1000f, 800f, language = language, hasNumberRow = true).keys.filter { it.letter != null }
            val held = letters.map { assertNotNull(it.held, "$language $it") }
            assertTrue(held.none { it.isDigit() }, "$language")
            assertEquals(held.size, held.toSet().size, "$language")
        }
    }

    @Test fun `the number pad is behind the key for symbols, and leads back`() {
        for (page in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS)) {
            val opening = KeyboardLayout(page, 1000f, 800f).keys.single { it.heldPage != null }
            assertEquals(Page.NUMBER_PAD, opening.heldPage)
            assertEquals(0f, opening.left)
        }
        val pad = KeyboardLayout(Page.NUMBER_PAD, 1000f, 800f)
        assertEquals(KeyAction.Back, pad.keyAt(1f, 799f).action)
        val types = pad.keys.mapNotNull { (it.action as? KeyAction.Type)?.char }
        assertTrue(types.containsAll("0123456789,.+-".toList()))
    }

    @Test fun `every letter has a capital`() {
        assertEquals("AZÄÖÜẞ", "azäöüß".map { it.toCapital() }.joinToString(""))
        assertEquals('ẞ', 'ẞ'.toCapital())
    }

    @Test fun `the key left of space can change`() {
        val layout = KeyboardLayout(Page.LETTERS, 1000f, 800f, leftOfSpace = '@')
        assertTrue(layout.keys.any { it.action == KeyAction.Type('@') })
    }
}

class ShiftTest {
    private val shift = Shift()

    @Test fun `one tap is for one letter`() {
        shift.tap(1000)
        assertTrue(shift.isOn)
        shift.onTyped()
        assertFalse(shift.isOn)
    }

    @Test fun `two quick taps lock until the next tap`() {
        shift.tap(1000)
        shift.tap(1200)
        shift.onTyped()
        assertEquals(Shift.State.LOCKED, shift.state)
        shift.follow(false)
        assertEquals(Shift.State.LOCKED, shift.state)
        shift.tap(1300)
        assertFalse(shift.isOn)
    }

    @Test fun `two slow taps cancel each other`() {
        shift.tap(1000)
        shift.tap(5000)
        assertFalse(shift.isOn)
    }

    @Test fun `follows the text field until the user chooses`() {
        shift.follow(true)
        assertTrue(shift.isOn)
        shift.tap(1000)
        shift.follow(true)
        assertFalse(shift.isOn)
        shift.onTyped()
        shift.follow(true)
        assertTrue(shift.isOn)
    }

    @Test fun `can lock when it is already on`() {
        shift.follow(true)
        shift.tap(1000)
        shift.tap(1200)
        assertEquals(Shift.State.LOCKED, shift.state)
    }
}

class CursorTrackerTest {
    private val cursor = CursorTracker().apply { start(10) }

    @Test fun `ignores reports about its own typing, even late ones`() {
        repeat(3) { cursor.moveBy(1) }
        assertFalse(cursor.onReport(10, 10, 11, 11))
        assertFalse(cursor.onReport(11, 11, 12, 12))
        assertFalse(cursor.onReport(12, 12, 13, 13))
        cursor.moveBy(-2)
        assertFalse(cursor.onReport(13, 13, 12, 12))
        assertFalse(cursor.onReport(12, 12, 11, 11))
    }

    @Test fun `notices moves and selections`() {
        assertTrue(cursor.onReport(10, 10, 4, 4))
        cursor.moveBy(1)
        assertFalse(cursor.onReport(4, 4, 5, 5))
        assertTrue(cursor.onReport(5, 5, 0, 5))
    }

    @Test fun `learns the position from the first report if the app did not say`() {
        val cursor = CursorTracker().apply { start(-1) }
        cursor.moveBy(1)
        assertTrue(cursor.onReport(0, 0, 1, 1))
        cursor.moveBy(1)
        assertFalse(cursor.onReport(1, 1, 2, 2))
    }
}
