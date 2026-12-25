// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.github.cyberowl7.flickwort.typing.Page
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
            assertFalse(rules.corrects)
        }
    }

    @Test fun `leaves addresses and opted out fields alone`() {
        assertEquals('@', FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).leftOfSpace)
        assertEquals('/', FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_URI).leftOfSpace)
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_VARIATION_URI).suggests)
        assertFalse(FieldRules.of(text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).suggests)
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
        assertTrue(FieldRules.of(InputType.TYPE_NULL).wantsKeyPresses)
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
}
