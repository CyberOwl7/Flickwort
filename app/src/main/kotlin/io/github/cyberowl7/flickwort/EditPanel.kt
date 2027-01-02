// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import kotlin.math.min

/**
 * What the [EditPanel] can do.
 *
 * @param title what is written on its key, or what screen readers say if there is an [icon]
 * @param repeatMs how often it is done while it is held, or 0 if it is not repeated
 */
enum class EditAction(@param:DrawableRes val icon: Int = 0, @param:StringRes val title: Int = 0, val repeatMs: Long = 0) {
    BACK(R.drawable.ic_back, R.string.say_leave_panel),
    UNDO(R.drawable.ic_undo, R.string.say_undo, repeatMs = 250),
    LEFT(R.drawable.ic_to_left, R.string.say_left, repeatMs = 60),
    RIGHT(R.drawable.ic_to_right, R.string.say_right, repeatMs = 60),
    UP(R.drawable.ic_to_up, R.string.say_up, repeatMs = 120),
    DOWN(R.drawable.ic_to_down, R.string.say_down, repeatMs = 120),
    PREVIOUS_WORD(R.drawable.ic_word_left, R.string.tool_previous_word, repeatMs = 180),
    NEXT_WORD(R.drawable.ic_word_right, R.string.tool_next_word, repeatMs = 180),
    START(R.drawable.ic_text_start, R.string.tool_start),
    END(R.drawable.ic_text_end, R.string.tool_end),

    /** From now on, moving the cursor selects, until this is tapped again. */
    SELECT(title = R.string.tool_select),

    /** Selects the word at the cursor, and then more with each tap. */
    SELECT_WORD(title = R.string.edit_select_word),
    SELECT_ALL(title = R.string.tool_select_all),
    CUT(title = R.string.tool_cut),
    COPY(title = R.string.tool_copy),
    PASTE(title = R.string.tool_paste),
    BACKSPACE(R.drawable.ic_backspace, R.string.say_backspace, repeatMs = 60);

    companion object {
        /** After these, moving the cursor no longer selects. */
        val ENDS_SELECTION = setOf(UNDO, CUT, COPY, PASTE, BACKSPACE)
    }
}

/**
 * Large keys to move the cursor, select, copy and paste, in place of all others.
 *
 * The arrows are a cross with Select in its middle, and the corners go further in the same direction. No key becomes another
 * one while the user works, so that fingers can learn the places. On wide screens the keys are where the thumbs are.
 */
class EditPanel(private val context: Context, host: Host, private val listener: Listener) :
    Panel<EditAction>(context, host) {
    interface Listener {
        fun onEdit(action: EditAction)

        /** [action], which is not repeated, was held. Returns whether that did something. */
        fun onHoldEdit(action: EditAction): Boolean

        /** [LEFT][EditAction.LEFT] or [RIGHT][EditAction.RIGHT] is still held, and has moved the cursor [steps] times since the first one. */
        fun onEditOn(action: EditAction, steps: Int)

        /** The same was let go. */
        fun onEditOnEnd()
    }

    private var usable: Set<EditAction> = emptySet()
    private var isSelecting = false
    private var hasUndo = true

    /** Whether a held arrow has passed more than one character. */
    private var isMovingOn = false
    private var hasSelection = false
    private val bounds = RectF()

    override val listLength get() = 0f
    override val scrolls get() = false

    /**
     * @param isSelecting whether moving the cursor selects text
     * @param hasSelection whether some is selected already
     */
    fun show(usable: Set<EditAction>, isSelecting: Boolean, hasSelection: Boolean, hasUndo: Boolean) {
        this.hasSelection = hasSelection
        this.usable = usable
        this.isSelecting = isSelecting
        this.hasUndo = hasUndo
        redraw()
    }

    override fun targetAt(x: Float, y: Float): EditAction? {
        val action = if (y < stripHeight) {
            when {
                x < backWidth -> EditAction.BACK
                hasUndo && x >= width - UNDO_WIDTH * density -> EditAction.UNDO
                else -> null
            }
        } else {
            val column = columnAt(x)?.coerceIn(0f, COLUMNS - 0.01f) ?: return null
            val row = ((y - stripHeight) / rowHeight).coerceIn(0f, ROWS - 0.01f)
            PLACES.entries.find { (_, place) -> column >= place.left && column < place.right && row >= place.top && row < place.bottom }?.key
        }
        return action?.takeIf { it in usable }
    }

    private val backWidth get() = stripHeight + 8 * density

    private val columnWidth get() = min(width / COLUMNS, WIDEST_COLUMN * density)

    /** Where [column] begins. On wide screens, there is a gap before the last one. */
    private fun leftOf(column: Float) = if (column < LAST_COLUMN) column * columnWidth else width - (COLUMNS - column) * columnWidth

    /** The column at [x], or null in the gap. */
    private fun columnAt(x: Float) = when {
        x >= leftOf(LAST_COLUMN) -> LAST_COLUMN + (x - leftOf(LAST_COLUMN)) / columnWidth
        x < LAST_COLUMN * columnWidth -> x / columnWidth
        else -> null
    }

    private val rowHeight get() = (bottom - stripHeight) / ROWS

    /** Puts the key with [place], in columns and rows, into [bounds]. */
    private fun findBounds(place: RectF) {
        val left = leftOf(place.left)
        bounds.set(left, stripHeight + place.top * rowHeight, left + place.width() * columnWidth, stripHeight + place.bottom * rowHeight)
    }

    private fun titleOf(action: EditAction) =
        context.getString(if (action == EditAction.SELECT_WORD && hasSelection) R.string.edit_select_more else action.title)

    override fun spoken(): List<Spoken> {
        val undo = if (hasUndo) say(EditAction.UNDO, width - UNDO_WIDTH * density, 0f, width, stripHeight) else null
        return listOfNotNull(say(EditAction.BACK, 0f, 0f, backWidth, stripHeight), undo) + PLACES.mapNotNull { (action, place) ->
            findBounds(place)
            say(action, bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
    }

    // holding most of them goes on for as long as a finger stays, so only what happens once is offered
    private fun say(action: EditAction, left: Float, top: Float, right: Float, bottom: Float) = say(
        action, titleOf(action), left, top, right, bottom, isInList = false, isEnabled = action in usable,
        isSelected = action == EditAction.SELECT && isSelecting, holds = action in HOLDABLE,
    )

    override fun onTap(target: EditAction) = listener.onEdit(target)

    override fun onHold(target: EditAction): Boolean {
        if (target.repeatMs == 0L) return listener.onHoldEdit(target)
        var steps = 0
        repeat(target.repeatMs) {
            when {
                target !in usable -> return@repeat false
                steps == 0 || target != EditAction.LEFT && target != EditAction.RIGHT -> listener.onEdit(target)
                else -> {
                    isMovingOn = true
                    listener.onEditOn(target, steps)
                }
            }
            steps++
            true
        }
        return true
    }

    override fun cancel() {
        super.cancel()
        if (!isMovingOn) return
        isMovingOn = false
        listener.onEditOnEnd()
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        drawTop(canvas, palette)
        for ((action, place) in PLACES) drawKey(canvas, painter, palette, action, place)
    }

    private fun drawTop(canvas: Canvas, palette: Palette) {
        val y = stripHeight / 2
        val x = y + 4 * density
        fillPaint.color = if (isDown(EditAction.BACK)) palette.pressed else palette.functionKey
        canvas.drawCircle(x, y, y - 6 * density, fillPaint)
        icons.draw(canvas, EditAction.BACK.icon, x, y, palette.functionText)
        label.textSize = min(17 * textUnit, stripHeight / 2)
        label.typeface = MEDIUM
        label.color = palette.text
        label.textAlign = Paint.Align.LEFT
        canvas.drawCentered(context.getString(R.string.edit), stripHeight + 16 * density, y, label)
        label.textAlign = Paint.Align.CENTER
        if (!hasUndo) return
        val left = width - UNDO_WIDTH * density
        val gap = 4 * density
        if (isDown(EditAction.UNDO)) drawPressed(canvas, palette, left + gap, gap, width - gap, stripHeight - gap)
        icons.draw(canvas, EditAction.UNDO.icon, (left + width) / 2, y, if (EditAction.UNDO in usable) palette.faint else dimmed(palette.faint))
    }

    /** @param place in columns and rows */
    private fun drawKey(canvas: Canvas, painter: KeyPainter, palette: Palette, action: EditAction, place: RectF) {
        findBounds(place)
        val x = bounds.centerX()
        val space = bounds.width() - 12 * density
        bounds.inset(KeyPainter.GAP_X * density, KeyPainter.GAP_Y * density)
        val kind = when {
            action == EditAction.SELECT && isSelecting -> KeyKind.ENTER
            place.left >= LAST_COLUMN || place.top >= ROWS - 1 -> KeyKind.FUNCTION
            else -> KeyKind.LETTER
        }
        val isDown = isDown(action)
        val y = bounds.centerY() + painter.drawKey(canvas, bounds, kind, isDown, density)
        val color = painter.labelColor(kind, isDown).let { if (action in usable) it else dimmed(it) }
        if (action.icon != 0) return icons.draw(canvas, action.icon, x, y, color)
        label.color = color
        label.typeface = MEDIUM
        label.textSize = 15 * textUnit
        val title = titleOf(action)
        // "Select all" is much longer in other languages
        val lines = if (label.measureText(title) > space && ' ' in title) title.split(' ', limit = 2) else listOf(title)
        // large text must not leave its key, nor be cut before it is as small as usual text can get
        label.textSize = min(label.textSize, bounds.height() / (LINE_HEIGHT * lines.size))
        label.textSize *= (0.97f * space / lines.maxOf(label::measureText)).coerceIn(min(1f, SMALLEST * 15 * density / label.textSize), 1f)
        val height = label.textSize * LINE_HEIGHT
        for ((index, line) in lines.withIndex()) {
            val shown = TextUtils.ellipsize(line, label, space, TextUtils.TruncateAt.END).toString()
            canvas.drawCentered(shown, x, y + (index - lines.lastIndex / 2f) * height, label)
        }
    }

    private fun isDown(action: EditAction) = action == pressed || action == held

    private fun dimmed(color: Int) = ColorUtils.setAlphaComponent(color, DIMMED_ALPHA)

    private companion object {
        const val COLUMNS = 4
        const val ROWS = 4
        const val LAST_COLUMN = 3f

        /** In dp. More would only be further to go for the thumbs. */
        const val WIDEST_COLUMN = 104

        /** Where the keys are, in columns and rows. */
        val PLACES = mapOf(
            EditAction.PREVIOUS_WORD to RectF(0f, 0f, 1f, 1f),
            EditAction.UP to RectF(1f, 0f, 2f, 1f),
            EditAction.NEXT_WORD to RectF(2f, 0f, 3f, 1f),
            EditAction.LEFT to RectF(0f, 1f, 1f, 2f),
            EditAction.SELECT to RectF(1f, 1f, 2f, 2f),
            EditAction.RIGHT to RectF(2f, 1f, 3f, 2f),
            EditAction.START to RectF(0f, 2f, 1f, 3f),
            EditAction.DOWN to RectF(1f, 2f, 2f, 3f),
            EditAction.END to RectF(2f, 2f, 3f, 3f),
            EditAction.SELECT_WORD to RectF(0f, 3f, 1.5f, 4f),
            EditAction.SELECT_ALL to RectF(1.5f, 3f, 3f, 4f),
            EditAction.CUT to RectF(3f, 0f, 4f, 1f),
            EditAction.COPY to RectF(3f, 1f, 4f, 2f),
            EditAction.PASTE to RectF(3f, 2f, 4f, 3f),
            EditAction.BACKSPACE to RectF(3f, 3f, 4f, 4f),
        )
        const val UNDO_WIDTH = 48 // in dp
        const val DIMMED_ALPHA = 90

        /** How much smaller a title can become to fit on its key. */
        const val SMALLEST = 0.7f
        const val LINE_HEIGHT = 1.2f

        /** The keys that do something else once they are held. */
        val HOLDABLE = setOf(EditAction.COPY, EditAction.PASTE)
    }
}
