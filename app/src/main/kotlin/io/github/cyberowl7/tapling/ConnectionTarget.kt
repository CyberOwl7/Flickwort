// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.github.cyberowl7.tapling.typing.CursorTracker
import io.github.cyberowl7.tapling.typing.TextTarget
import kotlin.math.max
import kotlin.math.min

/** The text field of another app, reached through Android's [InputConnection]. */
class ConnectionTarget(
    info: EditorInfo,
    private val connection: () -> InputConnection?,
    private val sendBackspace: () -> Unit,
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

    override fun hasSelection() = selectedLength > 0

    override fun deleteBefore(length: Int) {
        connection()?.deleteSurroundingText(length, 0)
        cursor.moveBy(-length)
    }

    override fun pressBackspace() = sendBackspace()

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
