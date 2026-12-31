// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/** A text field of the keyboard itself. Its cursor, or the selection from [start] to [end], can be anywhere. */
class OwnField(text: String = "", start: Int = text.length, end: Int = start) : TextTarget {
    var text = text
        internal set
    var start = start
        private set
    var end = end
        private set
    private var composing: IntRange? = null

    private fun replace(from: Int, to: Int, new: String) {
        text = text.replaceRange(from, to, new)
        start = from + new.length
        end = start
    }

    override fun commit(text: String) {
        val old = composing
        if (old != null) replace(old.first, old.last + 1, text) else replace(start, end, text)
        composing = null
    }

    override fun compose(text: String) {
        val from = composing?.first ?: start
        commit(text)
        composing = (from until from + text.length).takeIf { text.isNotEmpty() }
    }

    override fun finishComposing() {
        composing = null
    }

    override fun textBefore(length: Int) = text.take(start).takeLast(length)
    override fun textAfter(length: Int) = text.drop(end).take(length)
    override fun hasSelection() = start != end
    override fun selectedText() = text.substring(start, end)
    override fun cursorPosition() = end
    override fun expectedPosition() = end
    override fun select(start: Int, end: Int) {
        this.start = start
        this.end = end
    }

    override fun deleteBefore(length: Int) = replace(start - length, start, "")
    override fun deleteAfter(length: Int) {
        text = text.removeRange(end, end + length)
    }

    override fun pressBackspace() = Unit
    override fun pressArrow(arrow: Arrow) {
        val to = when (arrow) {
            Arrow.LEFT -> start - 1
            Arrow.RIGHT -> end + 1
            Arrow.UP, Arrow.HOME -> 0 // it only has one line
            Arrow.DOWN, Arrow.END -> text.length
        }.coerceIn(0, text.length)
        select(to, to)
    }

    override fun batch(edits: () -> Unit) = edits()
}
