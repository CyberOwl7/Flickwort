// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling.typing

/** The text field being typed in. */
interface TextTarget {
    /** Inserts [text] at the cursor, replacing the composing text or the selection if there is one. */
    fun commit(text: String)

    /** Shows [text] as the word being typed, replacing the last text that was passed here. */
    fun compose(text: String)

    /** Keeps the composing text as it is. */
    fun finishComposing()

    /**
     * Returns up to [length] characters before the cursor, or an empty string if the app doesn't say.
     *
     * Ask before making edits in a [batch]: some apps answer with the text from before the batch until it ends.
     */
    fun textBefore(length: Int): String

    fun hasSelection(): Boolean

    /** Deletes [length] characters before the cursor. */
    fun deleteBefore(length: Int)

    /** Sends a backspace key press, for apps that don't share their text. */
    fun pressBackspace()

    /** Runs [edits] so that the app sees them as one change. */
    fun batch(edits: () -> Unit)
}
