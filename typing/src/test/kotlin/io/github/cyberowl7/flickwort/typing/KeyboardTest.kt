// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KeyboardLayoutTest {
    /** The text editing draws its own. */
    private val pagesWithKeys = Page.entries - Page.EDIT

    @Test fun `every key is found at its center and inside the keyboard`() {
        for (page in pagesWithKeys) {
            val layout = KeyboardLayout(page, 1080f, 800f)
            for (key in layout.keys) {
                assertEquals(key, layout.keyAt(key.centerX, key.centerY), "$page")
                assertTrue(key.left >= -0.01f && key.right <= 1080.01f && key.bottom <= 800.01f, "$page $key")
            }
        }
    }

    @Test fun `every page can delete, go on and has no key twice`() {
        for (page in pagesWithKeys) {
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
        for (language in Language.entries) for (page in pagesWithKeys) for (hasLanguageKey in listOf(false, true)) {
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

    @Test fun `the text check and the translation lead to each other`() {
        for (page in listOf(Page.CHECK, Page.TRANSLATE)) {
            val actions = KeyboardLayout(page, 1000f, 800f).keys.map { it.action }
            assertEquals(listOf(KeyAction.Back, KeyAction.GoTo(Page.CHECK), KeyAction.GoTo(Page.TRANSLATE), KeyAction.Space), actions.take(4))
        }
    }

    @Test fun `the text editing has the whole place of the keys`() {
        val layout = KeyboardLayout(Page.EDIT, 1000f, 800f)
        assertTrue(layout.keys.isEmpty())
        assertEquals(800f, layout.lastRowTop)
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
        for (language in Language.entries) for (page in pagesWithKeys) {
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
        val tops = pagesWithKeys.filter { it.isPanel || it in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS) }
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

    @Test fun `every pad has a period, a comma and all digits, and leads to the letters`() {
        for (page in Page.entries.filter { it.isPad }) {
            val layout = KeyboardLayout(page, 1000f, 800f)
            val types = layout.keys.mapNotNull { (it.action as? KeyAction.Type)?.char }
            assertTrue(types.containsAll("0123456789.,".toList()), "$page")
            val leave = if (page == Page.NUMBER_PAD) KeyAction.Back else KeyAction.GoTo(Page.LETTERS)
            assertEquals(leave, layout.keyAt(1f, 799f).action, "$page")
            val chars = types + layout.keys.mapNotNull { it.held }
            assertEquals(chars.size, chars.toSet().size, "$page")
            assertEquals(4, layout.keys.map { it.top }.toSet().size, "$page")
        }
    }

    @Test fun `every letter has a capital`() {
        assertEquals("AZÄÖÜẞ", "azäöüß".map { it.toCapital() }.joinToString(""))
        assertEquals('ẞ', 'ẞ'.toCapital())
    }

    @Test fun `accents are only offered if they have no key`() {
        fun accents(language: Language, letter: Char) =
            KeyboardLayout(Page.LETTERS, 1000f, 580f, language = language).keys.single { it.letter == letter }.accents
        assertTrue(accents(Language.ENGLISH, 'e').startsWith("é"))
        assertTrue('ä' in accents(Language.ENGLISH, 'a') && 'ß' in accents(Language.ENGLISH, 's'))
        assertTrue('ä' !in accents(Language.GERMAN, 'a') && 'ß' !in accents(Language.GERMAN, 's'))
        assertTrue('ñ' in accents(Language.ENGLISH, 'n') && 'ñ' !in accents(Language.SPANISH, 'n'))
        assertTrue(accents(Language.SPANISH, 'a').startsWith("á"))
        assertTrue(accents(Language.AFRIKAANS, 'e').startsWith("êë") && accents(Language.AFRIKAANS, 'o').startsWith("ôö"))
        assertEquals("ё", accents(Language.RUSSIAN, 'е'))
        assertEquals("ъ", accents(Language.RUSSIAN, 'ь'))
        assertTrue(KeyboardLayout(Page.NUMBER_PAD, 1000f, 580f).keys.all { it.accents.isEmpty() })
    }

    @Test fun `languages share keys if none of their letters gets lost`() {
        // "ä" can be typed as "a", and both have all other letters
        for (language in Language.entries) assertTrue(language.fitsOn(language), "$language")
        assertTrue(Language.GERMAN.fitsOn(Language.ENGLISH) && Language.ENGLISH.fitsOn(Language.GERMAN))
        assertTrue(Language.ENGLISH in Language.withOwnKeys && Language.DUTCH !in Language.withOwnKeys)
        assertEquals("QWERTY", Language.ENGLISH.keysName)
        assertEquals("QWERTZ", Language.GERMAN.keysName)
    }

    @Test fun `Spanish questions can start`() {
        // English keys can stay for Spanish
        fun layouts(page: Page) = listOf(
            KeyboardLayout(page, 1000f, 580f, language = Language.SPANISH),
            KeyboardLayout(page, 1000f, 580f, hasOpeningMarks = true),
        )
        for (page in listOf(Page.LETTERS, Page.SYMBOLS)) for (layout in layouts(page)) {
            for ((mark, opening) in listOf('?' to '¿', '!' to '¡')) {
                val key = layout.keys.single { it.held == mark || it.action == KeyAction.Type(mark) }
                assertTrue(opening in key.accents, "$page ${layout.language} $mark")
            }
        }
        assertTrue(KeyboardLayout(Page.LETTERS, 1000f, 580f).keys.none { '¿' in it.accents })
    }

    @Test fun `every Russian letter can be typed`() {
        val keys = KeyboardLayout(Page.LETTERS, 1000f, 580f, language = Language.RUSSIAN).keys.filter { it.letter != null }
        assertEquals(('а'..'я').toSet() + 'ё', keys.flatMap { it.accents.toList() + it.letter!! }.toSet())
        assertEquals("ЁЪЙЯ", "ёъйя".map { it.toCapital() }.joinToString(""))
    }

    @Test fun `only languages with the same letters are typed together`() {
        assertEquals(listOf(Language.RUSSIAN), Language.entries.filter { it.sharesLettersWith(Language.RUSSIAN) })
        assertEquals(Language.entries - setOf(Language.RUSSIAN, Language.PIRATE, Language.UWU), Language.entries.filter { it.sharesLettersWith(Language.SPANISH) })
    }

    @Test fun `the key left of space can change`() {
        val layout = KeyboardLayout(Page.LETTERS, 1000f, 800f, leftOfSpace = '@')
        assertTrue(layout.keys.any { it.action == KeyAction.Type('@') })
    }
}

class HeldChoicesTest {
    /** Calls [check] with every key that has accents, on all kinds of keyboards. */
    private fun forAll(check: (KeyboardLayout, Key, HeldChoices) -> Unit) {
        for (language in Language.entries) for (hasNumberRow in listOf(false, true)) for (width in listOf(1000f, 2400f)) {
            val layout = KeyboardLayout(Page.LETTERS, width, 580f, language = language, hasNumberRow = hasNumberRow)
            for (key in layout.keys) check(layout, key, HeldChoices.of(layout, key, isCapital = false) ?: continue)
        }
    }

    @Test fun `every choice is on the keyboard and wide enough for a finger`() = forAll { layout, key, choices ->
        for (index in choices.chars.indices) {
            val center = choices.centerOf(index)
            assertTrue(center - choices.width / 2 >= -0.01f && center + choices.width / 2 <= layout.width + 0.01f, "$key $index")
            assertEquals(index, choices.indexAt(center - key.centerX), "$key")
        }
        assertTrue(choices.width >= layout.width * 0.065f || choices.width >= layout.rowHeight / 2, "${key.letter} ${choices.width}")
    }

    @Test fun `a finger that stays gets what the key shows, and one that goes too far the last choice`() = forAll { _, key, choices ->
        assertEquals(key.held, choices.chars[choices.indexAt(0f)])
        assertEquals(key.held, choices.chars[choices.indexAt(choices.width * 0.4f)])
        assertEquals(key.held, choices.chars[choices.indexAt(-choices.width * 0.4f)])
        val far = (choices.centerOf(1) - key.centerX) * 50
        assertEquals(choices.chars.last(), choices.chars[choices.indexAt(far)])
        assertEquals(key.held, choices.chars[choices.indexAt(-far)])
    }

    @Test fun `capitals come with shift`() {
        val layout = KeyboardLayout(Page.LETTERS, 1000f, 580f)
        fun choices(letter: Char) = HeldChoices.of(layout, layout.keys.single { it.letter == letter }, isCapital = true)?.chars
        assertEquals(listOf('3', 'É', 'È'), choices('e')?.take(3))
        assertTrue(choices('i')!!.containsAll(listOf('İ', 'Í')) && 'I' !in choices('i')!!)
        assertTrue('ẞ' in choices('s')!!)
        assertEquals(null, choices('q'))
    }

    @Test fun `nothing is offered twice`() = forAll { _, key, choices ->
        assertEquals(choices.chars.size, choices.chars.toSet().size, "$key")
        val capitals = choices.chars.map { it.toCapital() }
        assertEquals(capitals.size, capitals.toSet().size, "$key")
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

    @Test fun `knows whether the user wanted it`() {
        shift.follow(true)
        assertFalse(shift.isChosen)
        shift.onTyped()
        shift.follow(false)
        shift.tap(1000)
        assertTrue(shift.isChosen)
        shift.tap(1200)
        assertTrue(shift.isChosen)
        shift.tap(5000)
        assertFalse(shift.isChosen)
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
