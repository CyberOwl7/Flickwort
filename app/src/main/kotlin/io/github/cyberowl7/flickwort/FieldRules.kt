// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.Spacing

/** What kind of typing a text field needs. */
data class FieldRules(
    /** The first page. From each of them, there is a way to the letters. */
    val page: Page,
    /** The key left of the space bar, for a character the field needs often. */
    val leftOfSpace: Char = ',',
    /** Whether to suggest words. Never true for passwords. */
    val suggests: Boolean = false,
    /** Whether words can be glided. Never true for passwords. */
    val glides: Boolean = suggests,
    /** Whether people write sentences here, so that new words are worth learning and two spaces make a period. */
    val isProse: Boolean = false,
    val spacing: Spacing = if (isProse) Spacing.SENTENCES else Spacing.WORDS,
    /** Whether words may be corrected. Not where people write names or look things up. */
    val corrects: Boolean = false,
    /**
     * Whether the keyboard may check the spelling if the user wants that everywhere, also where the app asks for no
     * suggestions. Never true for passwords and addresses.
     */
    val checksSpelling: Boolean = false,
    val isPassword: Boolean = false,
    /** The app handles key presses itself, like a terminal or a game. */
    val wantsKeyPresses: Boolean = false,
    val isMultiLine: Boolean = false,
) {
    /** Whether emojis make sense here. */
    val takesEmojis get() = page == Page.LETTERS && !isPassword

    companion object {
        private val UNCORRECTED = setOf(
            InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER,
            InputType.TYPE_TEXT_VARIATION_PHONETIC,
        )

        /** The kinds of text fields that are only for messages. */
        private val MESSAGES = setOf(InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE)

        /** Reads the rules from an [EditorInfo.inputType] and [EditorInfo.imeOptions]. */
        fun of(inputType: Int, imeOptions: Int = 0): FieldRules {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_NUMBER -> if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
                    FieldRules(Page.PIN, isPassword = true)
                } else {
                    FieldRules(Page.NUMBER, glides = true) // on the letters, which are one tap away
                }
                InputType.TYPE_CLASS_PHONE -> FieldRules(Page.PHONE, glides = true)
                InputType.TYPE_CLASS_DATETIME -> FieldRules(Page.DATE_TIME, glides = true)
                InputType.TYPE_CLASS_TEXT -> ofText(inputType, variation, sends = imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEND)
                // TYPE_NULL and anything Android may add
                else -> FieldRules(Page.LETTERS, glides = true, wantsKeyPresses = true)
            }
        }

        private fun ofText(inputType: Int, variation: Int, sends: Boolean): FieldRules {
            val isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            val isEmail = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            val isAddress = variation == InputType.TYPE_TEXT_VARIATION_URI
            // Browsers ask for no suggestions wherever a website has turned autofill off, even in a chat, and chat apps
            // suggest names or emotes themselves. If they still ask for corrections or capitals, or if enter sends what is
            // written, it is text like any other.
            val optsOut = inputType and (InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
            val sentences = InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            val isMessage = inputType and sentences != 0 || variation in MESSAGES || sends
            val isProse = !isPassword && !isEmail && !isAddress && (!optsOut || isMessage)
            return FieldRules(
                page = Page.LETTERS,
                leftOfSpace = if (isEmail) '@' else if (isAddress) '/' else ',',
                suggests = !isPassword,
                isProse = isProse,
                spacing = if (isEmail) Spacing.NONE else if (isProse) Spacing.SENTENCES else Spacing.WORDS,
                corrects = isProse && variation !in UNCORRECTED,
                checksSpelling = !isPassword && !isEmail && !isAddress,
                isPassword = isPassword,
                isMultiLine = inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0,
            )
        }
    }
}

/** What the enter key does in a text field. */
enum class EnterAction(val icon: Int, @param:StringRes val title: Int, val editorAction: Int? = null) {
    NEW_LINE(R.drawable.ic_enter, R.string.say_enter),
    KEY_PRESS(R.drawable.ic_enter, R.string.say_enter),
    GO(R.drawable.ic_next, R.string.say_go, EditorInfo.IME_ACTION_GO),
    SEARCH(R.drawable.ic_search, R.string.say_search, EditorInfo.IME_ACTION_SEARCH),
    SEND(R.drawable.ic_send, R.string.say_send, EditorInfo.IME_ACTION_SEND),
    NEXT(R.drawable.ic_next, R.string.say_next, EditorInfo.IME_ACTION_NEXT),
    PREVIOUS(R.drawable.ic_previous, R.string.say_previous, EditorInfo.IME_ACTION_PREVIOUS),
    DONE(R.drawable.ic_done, R.string.say_done, EditorInfo.IME_ACTION_DONE);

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
