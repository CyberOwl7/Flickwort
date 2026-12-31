// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * Remembers what typing changes in the text field [app], so that it can be taken back step by step.
 *
 * Only edits inside [edit] are remembered. When the text turns out to be different from what typing left behind, for
 * example because a message was sent, everything is forgotten.
 *
 * @param isOn whether to remember anything
 */
internal class UndoLog(private val app: TextTarget, private val isOn: Boolean) : TextTarget by app {
    enum class Kind {
        /** The user typed something. More of the same word belongs to the same step. */
        TYPED,

        /** The user deleted something. All that is deleted in a row is one step. */
        DELETED,

        /** Flickwort changed something by itself, or put it back. Always a step of its own. */
        CHANGED,
    }

    /**
     * [inserted] was put in place of [removed], right behind [context].
     *
     * @param removedAfter what was deleted behind the cursor
     * @param end where the cursor was then, if the app says
     * @param corrected what this step corrected, if it did that
     * @param follows whether it is only taken back together with the step before it
     */
    private class Step(
        val kind: Kind,
        val context: String,
        val removed: String,
        val inserted: String,
        val removedAfter: String,
        val end: Int?,
        val corrected: List<Correction>,
        val follows: Boolean,
    )

    /** One key press or gesture that is changing the text right now. */
    private inner class Edit(var kind: Kind, var joins: Boolean, val follows: Boolean, val textBefore: String, selected: String) {
        /** The text before the cursor when the current step began. */
        var old = textBefore + selected

        /** The same text now. */
        var new = old
        var selectedLength = selected.length
        var removedAfter = ""
        var corrected = emptyList<Correction>()

        /** Where [old] and [new] begin in the whole text. */
        val start = app.expectedPosition()?.minus(old.length)

        fun replaceLast(length: Int, text: String) {
            // without the deleted text there is no way back
            if (length > new.length) forget() else new = new.dropLast(length) + text
        }
    }

    private val steps = ArrayDeque<Step>()
    private var edit: Edit? = null

    /** Whether an [edit] is going on. */
    var isEditing = false
        private set
    private var composingLength = 0

    val canUndo get() = steps.isNotEmpty()

    /**
     * Runs [edits] as one change for the app. With [joins], they belong to the last step if that is of the same [kind].
     *
     * @param follows whether [undo] takes them back together with the step before, which can be somewhere else in the text
     */
    fun edit(kind: Kind, joins: Boolean, follows: Boolean = false, edits: () -> Unit) = edit(kind, { joins }, follows, edits)

    /** The same if the text before the cursor says whether it [joins] the last step. */
    fun edit(kind: Kind, joins: (String) -> Boolean, follows: Boolean = false, edits: () -> Unit) {
        if (isOn) {
            val before = app.textBefore(WINDOW)
            val selected = app.selection()
            val last = steps.lastOrNull()
            val position = app.expectedPosition()
            val isBehindLast = last != null && (position == null || position == last.end)
            if (last != null && isBehindLast && !(before + selected).endsWith((last.context + last.inserted).takeLast(WINDOW))) {
                steps.clear()
            }
            edit = Edit(kind, isBehindLast && !app.hasSelection() && joins(before), follows, before, selected)
            if (app.hasSelection() && selected.isEmpty()) forget()
        }
        try {
            isEditing = true
            app.batch(edits)
            mark()
        } finally {
            isEditing = false
            edit = null
        }
    }

    /**
     * Ends the current step and goes on with one of another [kind].
     *
     * @param addition what to add to the text to get the result of the step, if that is never really in the text field
     * @param corrected what the next step corrects
     */
    fun mark(addition: String = "", kind: Kind = Kind.CHANGED, corrected: List<Correction> = emptyList()) {
        val edit = edit ?: return
        add(edit, edit.new + addition)
        edit.old = edit.new + addition
        edit.kind = kind
        edit.joins = false
        edit.removedAfter = ""
        edit.corrected = corrected
    }

    private fun add(edit: Edit, new: String) {
        val last = steps.lastOrNull()?.takeIf { edit.joins && it.kind == edit.kind }
        var old = edit.old
        if (old == new && edit.removedAfter.isEmpty()) return
        if (last != null) {
            // as if both had happened at once
            steps.removeLast()
            old = old.removeSuffix(last.inserted) + last.removed
        }
        var same = old.commonPrefixWith(new).length
        // half an emoji is no text
        if (same > 0 && old[same - 1].isHighSurrogate()) same--
        val removedAfter = last?.removedAfter.orEmpty() + edit.removedAfter
        if (old == new && removedAfter.isEmpty()) return
        steps += Step(
            edit.kind,
            new.take(same).takeLast(CONTEXT),
            old.drop(same),
            new.drop(same),
            removedAfter,
            edit.start?.plus(new.length),
            last?.corrected.orEmpty() + edit.corrected,
            edit.follows,
        )
        if (steps.size > MOST) steps.removeFirst()
    }

    private fun forget() {
        steps.clear()
        edit = null
    }

    /** Forgets everything if the app has emptied the text field. */
    fun check() {
        val last = steps.lastOrNull() ?: return
        if (app.hasSelection()) return // nothing is around it if all is selected
        if ((last.context + last.inserted).isNotEmpty() && app.textBefore(1).isEmpty() && app.textAfter(1).isEmpty()) steps.clear()
    }

    /**
     * Takes back the last step, also if the cursor is somewhere else by now. There must be no composing text.
     *
     * @return the corrections that are gone, or null if nothing was taken back
     */
    fun undo(): List<Correction>? {
        var corrected = emptyList<Correction>()
        do {
            val follows = steps.lastOrNull()?.follows == true
            corrected = corrected + (undoLast() ?: return null)
        } while (follows)
        return corrected
    }

    private fun undoLast(): List<Correction>? {
        val step = steps.removeLastOrNull() ?: return null
        val position = app.expectedPosition()
        if (step.end != null && (position != step.end || app.hasSelection())) app.select(step.end, step.end)
        val expected = step.context + step.inserted
        if (app.hasSelection() || app.textBefore(expected.length) != expected) {
            steps.clear()
            if (position != null && position != step.end) app.select(position, position)
            return null
        }
        app.batch {
            if (step.inserted.isNotEmpty()) app.deleteBefore(step.inserted.length)
            val text = step.removed + step.removedAfter
            if (text.isNotEmpty()) app.commit(text)
            if (step.end != null && step.removedAfter.isNotEmpty()) {
                val cursor = step.end - step.inserted.length + step.removed.length
                app.select(cursor, cursor)
            }
        }
        return step.corrected
    }

    // the text field

    override fun commit(text: String) {
        replace(text)
        composingLength = 0
        app.commit(text)
    }

    override fun compose(text: String) {
        replace(text)
        composingLength = text.length
        app.compose(text)
    }

    private fun replace(text: String) {
        val edit = edit ?: return
        edit.replaceLast(if (composingLength > 0) composingLength else edit.selectedLength, text)
        edit.selectedLength = 0
    }

    override fun finishComposing() {
        composingLength = 0
        app.finishComposing()
    }

    /** During an [edit], this is always the text from before it. */
    override fun textBefore(length: Int) =
        edit?.takeIf { length <= WINDOW }?.textBefore?.takeLast(length) ?: app.textBefore(length)

    /**
     * Returns up to [length] characters before the cursor, also with what the [edit] that is going on has changed so far.
     * Null if that is unknown until the edit is over.
     */
    fun textNow(length: Int): String? = if (isEditing) edit?.new?.takeLast(length) else app.textBefore(length)

    override fun deleteBefore(length: Int) {
        edit?.replaceLast(length, "")
        app.deleteBefore(length)
    }

    override fun deleteAfter(length: Int) {
        edit?.let { if (length > 0) it.removedAfter += app.textAfter(length) }
        app.deleteAfter(length)
    }

    override fun pressBackspace() {
        forget()
        app.pressBackspace()
    }

    private companion object {
        /** How much text to look at. One key never changes more than a few words before the cursor. */
        const val WINDOW = 400

        /** How much of the text before a step has to be the same to take it back. */
        const val CONTEXT = 16
        const val MOST = 100
    }
}
