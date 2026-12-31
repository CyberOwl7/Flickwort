// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextUtils
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils

/**
 * What the [EditPanel] can do.
 *
 * @param repeatMs how often it is done while it is held, or 0 if it is not repeated
 */
enum class EditAction(@param:DrawableRes val icon: Int = 0, @param:StringRes val title: Int = 0, val repeatMs: Long = 0) {
    BACK(R.drawable.ic_back),
    UNDO(R.drawable.ic_undo, repeatMs = 250),
    LEFT(R.drawable.ic_to_left, repeatMs = 60),
    RIGHT(R.drawable.ic_to_right, repeatMs = 60),
    UP(R.drawable.ic_to_up, repeatMs = 120),
    DOWN(R.drawable.ic_to_down, repeatMs = 120),
    START(R.drawable.ic_to_start),
    END(R.drawable.ic_to_end),
    SELECT(title = R.string.tool_select),
    SELECT_ALL(title = R.string.tool_select_all),
    CUT(title = R.string.tool_cut),
    COPY(title = R.string.tool_copy),
    PASTE(title = R.string.tool_paste),
    BACKSPACE(R.drawable.ic_backspace, repeatMs = 60);

    companion object {
        /** After these, moving the cursor no longer selects. */
        val ENDS_SELECTION = setOf(UNDO, CUT, COPY, PASTE, BACKSPACE)
    }
}

/** Large keys to move the cursor, select, copy and paste, in place of all others. */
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

    /** When everything was selected. */
    private var selectedAllMs = 0L
    private val bounds = RectF()

    override val listLength get() = 0f
    override val scrolls get() = false

    /** @param isSelecting whether moving the cursor selects text */
    fun show(usable: Set<EditAction>, isSelecting: Boolean, hasUndo: Boolean) {
        this.usable = usable
        this.isSelecting = isSelecting
        this.hasUndo = hasUndo
        redraw()
    }

    /** Cutting takes the place of selecting everything once something is selected. */
    private fun shown(action: EditAction) = if (action == EditAction.SELECT_ALL && EditAction.CUT in usable) EditAction.CUT else action

    override fun targetAt(x: Float, y: Float): EditAction? {
        val action = if (y < stripHeight) {
            when {
                x < stripHeight + 8 * density -> EditAction.BACK
                hasUndo && x >= width - UNDO_WIDTH * density -> EditAction.UNDO
                else -> null
            }
        } else {
            val column = (x / width * COLUMNS).coerceIn(0f, COLUMNS - 0.01f)
            val row = ((y - stripHeight) / rowHeight).coerceIn(0f, ROWS - 0.01f)
            PLACES.entries.find { (_, place) -> column >= place.left && column < place.right && row >= place.top && row < place.bottom }
                ?.let { shown(it.key) }
        }
        return action?.takeIf { it in usable }
    }

    private val rowHeight get() = (bottom - stripHeight) / ROWS

    override fun onTap(target: EditAction) {
        val now = SystemClock.uptimeMillis()
        // a second tap that was meant for the key as it was before must not delete the text
        if (target == EditAction.CUT && now - selectedAllMs < DOUBLE_TAP_MS) return
        if (target == EditAction.SELECT_ALL) selectedAllMs = now
        listener.onEdit(target)
    }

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
        for ((place, bounds) in PLACES) drawKey(canvas, painter, palette, shown(place), bounds)
    }

    private fun drawTop(canvas: Canvas, palette: Palette) {
        val y = stripHeight / 2
        val x = y + 4 * density
        fillPaint.color = if (isDown(EditAction.BACK)) palette.pressed else palette.functionKey
        canvas.drawCircle(x, y, y - 6 * density, fillPaint)
        icons.draw(canvas, EditAction.BACK.icon, x, y, palette.functionText)
        label.textSize = 17 * density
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
        val column = width / COLUMNS
        bounds.set(place.left * column, stripHeight + place.top * rowHeight, place.right * column, stripHeight + place.bottom * rowHeight)
        val x = bounds.centerX()
        val space = bounds.width() - 12 * density
        bounds.inset(KeyPainter.GAP_X * density, KeyPainter.GAP_Y * density)
        val kind = when {
            action == EditAction.SELECT && isSelecting -> KeyKind.ENTER
            place.left >= COLUMNS - 1 -> KeyKind.FUNCTION
            else -> KeyKind.LETTER
        }
        val isDown = isDown(action)
        val y = bounds.centerY() + painter.drawKey(canvas, bounds, kind, isDown, density)
        val color = painter.labelColor(kind, isDown).let { if (action in usable) it else dimmed(it) }
        if (action.icon != 0) return icons.draw(canvas, action.icon, x, y, color)
        label.color = color
        label.typeface = MEDIUM
        label.textSize = 15 * density
        val title = context.getString(action.title)
        // "Select all" is much longer in other languages
        val lines = if (label.measureText(title) > space && ' ' in title) title.split(' ', limit = 2) else listOf(title)
        label.textSize *= (0.97f * space / lines.maxOf(label::measureText)).coerceIn(SMALLEST, 1f)
        val height = label.textSize * 1.2f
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

        /** Where the keys are, in columns and rows. */
        val PLACES = mapOf(
            EditAction.LEFT to RectF(0f, 0f, 1f, 3f),
            EditAction.UP to RectF(1f, 0f, 2f, 1f),
            EditAction.SELECT to RectF(1f, 1f, 2f, 2f),
            EditAction.DOWN to RectF(1f, 2f, 2f, 3f),
            EditAction.RIGHT to RectF(2f, 0f, 3f, 3f),
            EditAction.SELECT_ALL to RectF(3f, 0f, 4f, 1f),
            EditAction.COPY to RectF(3f, 1f, 4f, 2f),
            EditAction.PASTE to RectF(3f, 2f, 4f, 3f),
            EditAction.START to RectF(0f, 3f, 1.5f, 4f),
            EditAction.END to RectF(1.5f, 3f, 3f, 4f),
            EditAction.BACKSPACE to RectF(3f, 3f, 4f, 4f),
        )
        const val UNDO_WIDTH = 48 // in dp
        const val DOUBLE_TAP_MS = 500
        const val DIMMED_ALPHA = 90

        /** How much smaller a title can become to fit on its key. */
        const val SMALLEST = 0.7f
    }
}
