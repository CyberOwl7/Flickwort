// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import io.github.cyberowl7.flickwort.typing.Arrow
import io.github.cyberowl7.flickwort.typing.CursorTracker
import io.github.cyberowl7.flickwort.typing.TextTarget
import kotlin.math.max
import kotlin.math.min

val Arrow.keyCode
    get() = when (this) {
        Arrow.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
        Arrow.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
        Arrow.UP -> KeyEvent.KEYCODE_DPAD_UP
        Arrow.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
        Arrow.HOME -> KeyEvent.KEYCODE_MOVE_HOME
        Arrow.END -> KeyEvent.KEYCODE_MOVE_END
    }

/** The text field of another app, reached through Android's [InputConnection]. */
class ConnectionTarget(
    info: EditorInfo,
    private val connection: () -> InputConnection?,
    private val pressKey: (Int) -> Unit,
) : TextTarget {
    private val cursor = CursorTracker()
    private var composingLength = 0
    private var selectedLength = max(info.initialSelStart, info.initialSelEnd) - min(info.initialSelStart, info.initialSelEnd)

    init {
        cursor.start(max(info.initialSelStart, info.initialSelEnd))
    }

    /** Handles a report about the cursor. Returns true if something other than typing moved it. */
    fun onSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int): Boolean {
        val moved = cursor.onReport(min(oldStart, oldEnd), max(oldStart, oldEnd), min(start, end), max(start, end))
        if (moved) selectedLength = max(start, end) - min(start, end)
        return moved
    }

    override fun commit(text: String) {
        connection()?.commitText(text, 1)
        cursor.moveBy(text.length - replacedLength())
        composingLength = 0
    }

    override fun compose(text: String) {
        connection()?.setComposingText(text, 1)
        cursor.moveBy(text.length - replacedLength())
        composingLength = text.length
    }

    /** The length of what new text takes the place of. */
    private fun replacedLength(): Int {
        val length = if (composingLength > 0) composingLength else selectedLength
        selectedLength = 0
        return length
    }

    override fun finishComposing() {
        connection()?.finishComposingText()
        composingLength = 0
    }

    override fun textBefore(length: Int) = connection()?.getTextBeforeCursor(length, 0)?.toString().orEmpty()

    override fun textAfter(length: Int) = connection()?.getTextAfterCursor(length, 0)?.toString().orEmpty()

    override fun cursorPosition(): Int? {
        // some apps don't answer, but have told where the cursor is before
        val text = connection()?.getExtractedText(ExtractedTextRequest(), 0) ?: return cursor.position
        return (text.startOffset + max(text.selectionStart, text.selectionEnd)).takeIf { it >= 0 }
    }

    /** Returns the text around the cursor, or null if the app doesn't say. */
    fun wholeText(): WholeText? {
        val extracted = connection()?.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = extracted.text?.toString() ?: return null
        if (extracted.selectionStart !in 0..text.length || extracted.selectionEnd !in 0..text.length) return null
        val cursor = max(extracted.selectionStart, extracted.selectionEnd)
        return WholeText(text, extracted.startOffset, cursor, cursor - min(extracted.selectionStart, extracted.selectionEnd))
    }

    override fun expectedPosition() = cursor.position

    override fun select(start: Int, end: Int) {
        connection()?.setSelection(start, end)
        cursor.select(start, end)
        selectedLength = end - start
    }

    override fun hasSelection() = selectedLength > 0

    override fun selectedText() = connection()?.getSelectedText(0)?.toString().orEmpty()

    /** What is selected with its formatting, if the app passes that on. Null if nothing is, or the app doesn't say. */
    fun styledSelection(): CharSequence? =
        connection()?.takeIf { hasSelection() }?.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES)?.takeIf { it.isNotEmpty() }

    /** Lets the app do what its own menu does, such as [android.R.id.selectAll]. */
    fun useMenu(item: Int) {
        connection()?.performContextMenuAction(item)
    }

    override fun deleteBefore(length: Int) {
        connection()?.deleteSurroundingText(length, 0)
        cursor.moveBy(-length)
    }

    override fun deleteAfter(length: Int) {
        connection()?.deleteSurroundingText(0, length)
    }

    override fun pressBackspace() = pressKey(KeyEvent.KEYCODE_DEL)

    override fun pressArrow(arrow: Arrow) = pressKey(arrow.keyCode)

    override fun batch(edits: () -> Unit) {
        val connection = connection()
        connection?.beginBatchEdit()
        try {
            edits()
        } finally {
            connection?.endBatchEdit()
        }
    }
}
