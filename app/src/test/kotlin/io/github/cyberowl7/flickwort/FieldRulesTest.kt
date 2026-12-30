// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.Spacing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FieldRulesTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun `suggests words in ordinary text`() {
        val rules = FieldRules.of(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        assertTrue(rules.suggests)
        assertTrue(rules.corrects)
        assertTrue(rules.isMultiLine)
        assertFalse(rules.isPassword)
    }

    @Test fun `never suggests in any kind of password`() {
        val passwords = listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        for (inputType in passwords) {
            val rules = FieldRules.of(inputType)
            assertTrue(rules.isPassword)
            assertFalse(rules.suggests)
            assertFalse(rules.glides)
            assertFalse(rules.corrects)
            assertFalse(rules.isProse)
        }
    }

    @Test fun `leaves addresses and opted out fields alone`() {
        assertEquals('@', FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).leftOfSpace)
        assertEquals('/', FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_URI).leftOfSpace)
        assertEquals(Spacing.NONE, FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS).spacing)
        val optedOut = listOf(
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE,
        )
        for (type in optedOut) {
            val rules = FieldRules.of(text or type)
            assertFalse(rules.corrects)
            assertFalse(rules.isProse)
            assertTrue(rules.glides) // that is only another way to type
            assertTrue(rules.suggests)
        }
    }

    @Test fun `corrects where a website only turned autofill off, or an app suggests names`() {
        for (flag in listOf(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)) {
            val rules = FieldRules.of(text or flag or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
            assertTrue(rules.corrects)
            assertEquals(Spacing.SENTENCES, rules.spacing)
        }
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT).corrects)
    }

    @Test fun `corrects chat messages, also if the app suggests names or emotes itself`() {
        for (flag in listOf(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)) {
            assertTrue(FieldRules.of(text or flag, EditorInfo.IME_ACTION_SEND).corrects)
            assertTrue(FieldRules.of(text or flag or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).corrects)
            assertTrue(FieldRules.of(text or flag or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE).corrects)
            assertFalse(FieldRules.of(text or flag, EditorInfo.IME_ACTION_DONE).corrects)
        }
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, EditorInfo.IME_ACTION_SEND).corrects)
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, EditorInfo.IME_ACTION_SEND).suggests)
    }

    @Test fun `suggests but does not correct where people write names or search`() {
        val names = listOf(
            InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER,
        )
        for (variation in names) {
            val rules = FieldRules.of(text or variation)
            assertTrue(rules.suggests)
            assertFalse(rules.corrects)
        }
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS).corrects)
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_URI).corrects)
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).corrects)
    }

    @Test fun `opens the right page`() {
        assertEquals(Page.PHONE, FieldRules.of(InputType.TYPE_CLASS_PHONE).page)
        assertEquals(Page.NUMBER, FieldRules.of(InputType.TYPE_CLASS_NUMBER).page)
        assertEquals(Page.DATE_TIME, FieldRules.of(InputType.TYPE_CLASS_DATETIME).page)
        assertEquals(Page.PIN, FieldRules.of(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD).page)
        assertTrue(FieldRules.of(InputType.TYPE_NULL).wantsKeyPresses)
        assertTrue(FieldRules.of(InputType.TYPE_NULL).glides)
    }

    @Test fun `words can be glided on the letters of number fields, but nothing is suggested or learned`() {
        for (type in listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)) {
            val rules = FieldRules.of(type)
            assertTrue(rules.glides)
            assertFalse(rules.suggests || rules.corrects || rules.isProse)
        }
    }

    @Test fun `enter follows the text field`() {
        assertEquals(EnterAction.SEARCH, EnterAction.of(EditorInfo.IME_ACTION_SEARCH, isMultiLine = false))
        assertEquals(EnterAction.KEY_PRESS, EnterAction.of(EditorInfo.IME_ACTION_UNSPECIFIED, isMultiLine = false))
        val chat = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        assertEquals(EnterAction.NEW_LINE, EnterAction.of(chat, isMultiLine = true))
    }

    @Test fun `spelling can be checked where the app wants no suggestions, but never in passwords or addresses`() {
        assertTrue(FieldRules.of(text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).checksSpelling)
        assertTrue(FieldRules.of(text or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE).checksSpelling)
        val others = listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            text or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_NULL,
        )
        for (inputType in others) assertFalse(FieldRules.of(inputType).checksSpelling)
    }

    @Test fun `emojis are offered where people write, not in passwords and numbers`() {
        assertTrue(FieldRules.of(text).takesEmojis)
        assertTrue(FieldRules.of(InputType.TYPE_NULL).takesEmojis)
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_PASSWORD).takesEmojis)
        assertFalse(FieldRules.of(InputType.TYPE_CLASS_NUMBER).takesEmojis)
    }
}
