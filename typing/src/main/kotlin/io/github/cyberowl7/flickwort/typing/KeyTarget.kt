// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

import kotlin.math.abs

/**
 * An app that takes key presses instead of text, like a terminal. It can't show a word being typed or say what was
 * typed before, so this remembers that, and changes words by deleting them one character at a time.
 *
 * @param write types text
 * @param pressBackspace deletes one character
 * @param pressArrow moves the cursor one character, to the left or to the right
 */
class KeyTarget(
    private val write: (String) -> Unit,
    private val pressBackspace: () -> Unit,
    private val pressArrow: (isLeft: Boolean) -> Unit,
) : TextTarget {
    /** What was typed on this line, as far as it is certain to be right before the cursor. */
    private val line = StringBuilder()
    private var composingLength = 0

    /** Something other than typing may have changed the line, like the enter key. */
    fun forget() {
        line.clear()
        composingLength = 0
    }

    override fun commit(text: String) {
        compose(text)
        composingLength = 0
    }

    override fun compose(text: String) {
        // only what differs, because every key press can be seen
        val old = line.takeLast(composingLength).toString()
        val same = old.commonPrefixWith(text)
        deleteBefore(old.length - same.length)
        val new = text.drop(same.length)
        if (new.isNotEmpty()) write(new)
        line.append(new)
        if ('\n' in new) line.delete(0, line.lastIndexOf("\n") + 1)
        if (line.length > LONGEST) line.delete(0, line.length - LONGEST)
        composingLength = text.length
    }

    override fun finishComposing() {
        composingLength = 0
    }

    override fun textBefore(length: Int) = line.takeLast(length).toString()

    override fun textAfter(length: Int) = ""

    override fun hasSelection() = false

    override fun selectedText() = ""

    override fun cursorPosition(): Int? = null

    override fun expectedPosition(): Int? = null

    override fun select(start: Int, end: Int) = Unit

    override fun pressArrows(characters: Int) {
        forget()
        repeat(abs(characters)) { pressArrow(characters < 0) }
    }

    override fun deleteBefore(length: Int) {
        val deleted = line.takeLast(length)
        repeat(deleted.codePoints().count().toInt()) { pressBackspace() }
        line.setLength(line.length - deleted.length)
    }

    override fun deleteAfter(length: Int) = Unit

    override fun pressBackspace() = pressBackspace.invoke()

    override fun batch(edits: () -> Unit) = edits()

    private companion object {
        const val LONGEST = 1000
    }
}
