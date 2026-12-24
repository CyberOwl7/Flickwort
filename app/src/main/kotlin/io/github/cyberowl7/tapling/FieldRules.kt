// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.github.cyberowl7.tapling.typing.Page

/** What kind of typing a text field needs. */
data class FieldRules(
    val page: Page,
    /** The key left of the space bar, for a character the field needs often. */
    val leftOfSpace: Char = ',',
    /** Whether to suggest words. Never true for passwords. */
    val suggests: Boolean = false,
    val isPassword: Boolean = false,
    /** The app handles key presses itself, like a terminal or a game. */
    val wantsKeyPresses: Boolean = false,
    val isMultiLine: Boolean = false,
) {
    companion object {
        /** Reads the rules from an [EditorInfo.inputType]. */
        fun of(inputType: Int): FieldRules {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_NUMBER -> FieldRules(
                    Page.NUMBER, isPassword = variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                )
                InputType.TYPE_CLASS_PHONE -> FieldRules(Page.PHONE)
                InputType.TYPE_CLASS_DATETIME -> FieldRules(Page.DATE_TIME)
                InputType.TYPE_CLASS_TEXT -> ofText(inputType, variation)
                // TYPE_NULL and anything Android may add
                else -> FieldRules(Page.LETTERS, wantsKeyPresses = true)
            }
        }

        private fun ofText(inputType: Int, variation: Int): FieldRules {
            val isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            val isEmail = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            val isAddress = variation == InputType.TYPE_TEXT_VARIATION_URI
            val suggestsItself = inputType and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE != 0
            val wantsNone = inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
            return FieldRules(
                page = Page.LETTERS,
                leftOfSpace = if (isEmail) '@' else if (isAddress) '/' else ',',
                suggests = !isPassword && !isEmail && !isAddress && !suggestsItself && !wantsNone,
                isPassword = isPassword,
                isMultiLine = inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0,
            )
        }
    }
}

/** What the enter key does in a text field. */
enum class EnterAction(val icon: Int, val editorAction: Int? = null) {
    NEW_LINE(R.drawable.ic_enter),
    KEY_PRESS(R.drawable.ic_enter),
    GO(R.drawable.ic_next, EditorInfo.IME_ACTION_GO),
    SEARCH(R.drawable.ic_search, EditorInfo.IME_ACTION_SEARCH),
    SEND(R.drawable.ic_send, EditorInfo.IME_ACTION_SEND),
    NEXT(R.drawable.ic_next, EditorInfo.IME_ACTION_NEXT),
    PREVIOUS(R.drawable.ic_previous, EditorInfo.IME_ACTION_PREVIOUS),
    DONE(R.drawable.ic_done, EditorInfo.IME_ACTION_DONE);

    companion object {
        /** Reads the action from [EditorInfo.imeOptions]. */
        fun of(imeOptions: Int, isMultiLine: Boolean): EnterAction {
            val action = imeOptions and EditorInfo.IME_MASK_ACTION
            val isAllowed = imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0
            return entries.find { isAllowed && it.editorAction == action }
                ?: if (isMultiLine) NEW_LINE else KEY_PRESS
        }
    }
}
