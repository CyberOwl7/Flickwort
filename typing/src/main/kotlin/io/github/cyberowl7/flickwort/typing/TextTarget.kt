// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.math.abs

/** A key that moves the cursor. What the last two do depends on the app: most go to an end of the line. */
enum class Arrow { LEFT, RIGHT, UP, DOWN, HOME, END }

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

    /** Returns up to [length] characters after the cursor, or an empty string if the app doesn't say. */
    fun textAfter(length: Int): String

    fun hasSelection(): Boolean

    /** Returns the selected text, or an empty string if there is none or the app doesn't say. */
    fun selectedText(): String

    /** Where the cursor or the end of the selection is in the whole text, or null if the app doesn't say. */
    fun cursorPosition(): Int?

    /**
     * The same as far as it is known without asking the app. That takes no time and is already right while the app is
     * still busy with the latest edits.
     */
    fun expectedPosition(): Int?

    /** Selects the text between two positions, or puts the cursor there if they are the same. */
    fun select(start: Int, end: Int)

    /** Moves the cursor with arrow keys, to the left if [characters] is negative. For apps that don't say where it is. */
    fun pressArrows(characters: Int) = repeat(abs(characters)) { pressArrow(if (characters < 0) Arrow.LEFT else Arrow.RIGHT) }

    /** Sends one press of an arrow key. The app may only get to it later. */
    fun pressArrow(arrow: Arrow)

    /** Deletes [length] characters before the cursor. */
    fun deleteBefore(length: Int)

    /** Deletes [length] characters after the cursor. */
    fun deleteAfter(length: Int)

    /** Sends a backspace key press, for apps that don't share their text. */
    fun pressBackspace()

    /** Runs [edits] so that the app sees them as one change. */
    fun batch(edits: () -> Unit)
}

/** What is selected, or an empty string. */
internal fun TextTarget.selection() = if (hasSelection()) selectedText() else ""
