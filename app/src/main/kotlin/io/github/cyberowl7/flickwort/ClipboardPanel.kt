// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils

/** A text to paste. */
data class PasteChoice(
    val text: String,
    val isPinned: Boolean = false,
    /** Whether the app it was copied from wants it hidden, like a password. */
    val isSecret: Boolean = false,
) {
    /** The beginning in one line. */
    val preview get() = text.trim().take(MOST_SHOWN).replace(SPACES, " ")

    private companion object {
        /** Two lines never hold more. */
        const val MOST_SHOWN = 300
        val SPACES = Regex("\\s+")
    }
}

/** The texts that were copied lately. */
class ClipboardPanel(private val context: Context, host: Host, private val listener: Listener) :
    Panel<ClipboardPanel.Target>(context, host) {
    interface Listener {
        fun onPaste(choice: PasteChoice)
        fun onPin(choice: PasteChoice)
        fun onForget(choice: PasteChoice)

        /** Forgets all that are not pinned. */
        fun onForgetAll()
    }

    sealed interface Target {
        data class Paste(val index: Int) : Target
        data class Pin(val index: Int) : Target
        data class Forget(val index: Int) : Target
        data object ForgetAll : Target
    }

    private var choices: List<PasteChoice> = emptyList()

    /** The lines of each one, made when they are first drawn. */
    private val lines = HashMap<PasteChoice, StaticLayout>()
    private var emptyText = 0
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val rowHeight = ROW_HEIGHT * density
    private val buttonWidth = BUTTON_WIDTH * density
    private val margin = 6 * density
    private val clear = context.getString(R.string.clipboard_clear)

    override val listLength get() = choices.size * rowHeight + margin

    private val canClear get() = choices.any { !it.isPinned }

    /** @param emptyText what to say if there are no [choices] */
    fun show(choices: List<PasteChoice>, emptyText: Int) {
        this.choices = choices
        this.emptyText = emptyText
        lines.keys.retainAll(choices.toSet())
        cancel() // the finger could be on another one now
        scrollTo(scroll)
    }

    override fun onPlaced() = lines.clear()

    private fun clearWidth(): Float {
        label.textSize = 15 * density
        label.typeface = MEDIUM
        return label.measureText(clear) + 32 * density
    }

    override fun targetAt(x: Float, y: Float): Target? {
        if (y < stripHeight) return Target.ForgetAll.takeIf { canClear && x > width - clearWidth() }
        val index = ((y - stripHeight + scroll) / rowHeight).toInt()
        val choice = choices.getOrNull(index) ?: return null
        return when {
            x > width - margin - buttonWidth -> Target.Forget(index)
            x > width - margin - 2 * buttonWidth && !choice.isSecret -> Target.Pin(index)
            else -> Target.Paste(index)
        }
    }

    override fun onTap(target: Target) = when (target) {
        is Target.Paste -> listener.onPaste(choices[target.index])
        is Target.Pin -> listener.onPin(choices[target.index])
        is Target.Forget -> listener.onForget(choices[target.index])
        Target.ForgetAll -> listener.onForgetAll()
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        drawStrip(canvas, palette)
        if (choices.isEmpty()) return drawEmpty(canvas, palette)
        canvas.save()
        canvas.clipRect(0f, stripHeight, width, bottom)
        canvas.translate(0f, stripHeight - scroll)
        for ((index, choice) in choices.withIndex()) {
            val top = index * rowHeight
            if (top > scroll + bottom - stripHeight || top + rowHeight < scroll) continue
            drawChoice(canvas, painter, palette, index, choice, top)
        }
        canvas.restore()
    }

    private fun drawStrip(canvas: Canvas, palette: Palette) {
        label.textSize = 15 * density
        label.typeface = MEDIUM
        label.color = palette.text
        canvas.drawCentered(context.getString(R.string.clipboard), width / 2, stripHeight / 2, label)
        if (!canClear) return
        val clearWidth = clearWidth()
        if (pressed == Target.ForgetAll) drawPressed(canvas, palette, width - clearWidth, 4 * density, width - 4 * density, stripHeight - 4 * density)
        label.color = palette.accentText
        canvas.drawCentered(clear, width - clearWidth / 2, stripHeight / 2, label)
    }

    private fun drawEmpty(canvas: Canvas, palette: Palette) {
        if (emptyText == 0) return
        label.textSize = 15 * density
        label.typeface = null
        label.color = palette.faint
        label.textAlign = Paint.Align.LEFT // the layout does the rest
        val text = context.getString(emptyText)
        val space = 32 * density
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, label, (width - 2 * space).toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(3 * density, 1f)
            .build()
        canvas.save()
        canvas.translate(space, stripHeight + (bottom - stripHeight - layout.height) / 2)
        layout.draw(canvas)
        canvas.restore()
        label.textAlign = Paint.Align.CENTER
    }

    private fun drawChoice(canvas: Canvas, painter: KeyPainter, palette: Palette, index: Int, choice: PasteChoice, top: Float) {
        bounds.set(margin, top + margin / 2, width - margin, top + rowHeight - margin / 2)
        val y = bounds.centerY() + painter.drawKey(canvas, bounds, KeyKind.LETTER, pressed == Target.Paste(index), density)
        val right = width - margin
        val layout = lines.getOrPut(choice) { layOut(choice) }
        label.textAlign = Paint.Align.LEFT
        label.textSize = TEXT_SIZE * density
        label.typeface = null
        label.color = if (choice.isSecret) palette.faint else palette.text
        canvas.save()
        canvas.translate(margin + 14 * density, y - layout.height / 2f)
        layout.draw(canvas)
        canvas.restore()
        label.textAlign = Paint.Align.CENTER
        if (!choice.isSecret) {
            val x = right - buttonWidth * 1.5f
            if (pressed == Target.Pin(index)) drawButton(canvas, palette, x, y)
            val color = if (choice.isPinned) palette.accentText else palette.faint
            icons.draw(canvas, if (choice.isPinned) R.drawable.ic_pinned else R.drawable.ic_pin, x, y, color)
        }
        val x = right - buttonWidth / 2
        if (pressed == Target.Forget(index)) drawButton(canvas, palette, x, y)
        icons.draw(canvas, R.drawable.ic_remove, x, y, palette.faint)
    }

    private fun layOut(choice: PasteChoice): StaticLayout {
        label.textSize = TEXT_SIZE * density
        label.typeface = null
        val text = if (choice.isSecret) context.getString(R.string.clipboard_secret) else choice.preview
        val space = width - 2 * margin - 14 * density - buttonWidth * (if (choice.isSecret) 1 else 2)
        return StaticLayout.Builder.obtain(text, 0, text.length, label, space.toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
    }

    private fun drawButton(canvas: Canvas, palette: Palette, x: Float, y: Float) {
        fill.color = palette.pressed
        canvas.drawCircle(x, y, 18 * density, fill)
    }

    private fun drawPressed(canvas: Canvas, palette: Palette, left: Float, top: Float, right: Float, bottom: Float) {
        fill.color = palette.pressed
        canvas.drawRoundRect(left, top, right, bottom, 8 * density, 8 * density, fill)
    }

    private companion object {
        // sizes in dp
        const val ROW_HEIGHT = 58
        const val BUTTON_WIDTH = 44
        const val TEXT_SIZE = 15
    }
}
