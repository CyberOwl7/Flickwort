// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan

/** The list of what to fix in the text field. */
class CheckPanel(private val context: Context, host: Host, private val listener: Listener) :
    Panel<CheckPanel.Target>(context, host) {
    interface Listener {
        /** Puts the number [choice] of the choices of [fix] into the text. */
        fun onFix(fix: Fix, choice: Int)

        /** Makes all fixes that are certain. */
        fun onFixAll()

        /** The user wants to leave the text as it is there. */
        fun onKeep(fix: Fix)
    }

    sealed interface Target {
        data class Choice(val index: Int, val choice: Int) : Target
        data class Keep(val index: Int) : Target
        data object All : Target
    }

    /** What is on the screen for one [fix], from [top] to [bottom] in the list. */
    private class Row(val fix: Fix, val line: StaticLayout, val top: Float, val bottom: Float, val others: List<Chip>)

    /** Another choice below the line, from [left] to [right]. */
    private class Chip(val text: String, val left: Float, val right: Float)

    private var text = ""
    private var fixes: List<Fix> = emptyList()

    /** Null if they have to be made again. */
    private var rows: List<Row>? = null
    private var message = 0
    private var colors: Palette? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val margin = 6 * density
    private val inset = 14 * density
    private val keepWidth = KEEP_WIDTH * density
    private val fixAll = context.getString(R.string.check_fix_all)

    override val listLength get() = (laidOut().lastOrNull()?.bottom ?: 0f) + margin

    private val canFixAll get() = fixes.any { it.isCertain }

    /**
     * @param text what the places of the [fixes] are in
     * @param message what to say if there are none
     */
    fun show(text: String, fixes: List<Fix>, message: Int) {
        this.text = text
        this.fixes = fixes
        this.message = message
        rows = null
        cancel() // the finger could be on another one now
        scrollTo(scroll)
    }

    override fun onPlaced() {
        rows = null
    }

    override fun reset() {
        fixes = emptyList()
        rows = null
        message = 0
        super.reset()
    }

    private fun allWidth(): Float {
        label.textSize = 15 * density
        label.typeface = MEDIUM
        return label.measureText(fixAll) + 32 * density
    }

    override fun targetAt(x: Float, y: Float): Target? {
        if (y < stripHeight) return Target.All.takeIf { canFixAll && x > width - allWidth() }
        val inList = y - stripHeight + scroll
        val index = laidOut().indexOfFirst { inList >= it.top && inList < it.bottom }
        val row = laidOut().getOrNull(index) ?: return null
        if (x > width - margin - keepWidth) return Target.Keep(index)
        if (inList < row.bottom - margin / 2 - CHIP_ROW * density || row.others.isEmpty()) return Target.Choice(index, 0)
        val slack = 4 * density
        val chip = row.others.indexOfFirst { x >= it.left - slack && x < it.right + slack }
        return Target.Choice(index, chip + 1) // next to them it is the first one
    }

    override fun onTap(target: Target) = when (target) {
        is Target.Choice -> listener.onFix(fixes[target.index], target.choice)
        is Target.Keep -> listener.onKeep(fixes[target.index])
        Target.All -> listener.onFixAll()
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        if (palette != colors) rows = null
        colors = palette
        drawStrip(canvas, palette)
        if (fixes.isEmpty()) return drawMessage(canvas, palette)
        canvas.save()
        canvas.clipRect(0f, stripHeight, width, bottom)
        canvas.translate(0f, stripHeight - scroll)
        for ((index, row) in laidOut().withIndex()) {
            if (row.top < scroll + bottom - stripHeight && row.bottom > scroll) drawRow(canvas, painter, palette, index, row)
        }
        canvas.restore()
    }

    private fun drawStrip(canvas: Canvas, palette: Palette) {
        label.textSize = 15 * density
        label.typeface = MEDIUM
        label.color = palette.text
        val title = if (fixes.isEmpty()) context.getString(R.string.check) else context.resources.getQuantityString(R.plurals.check_count, fixes.size, fixes.size)
        canvas.drawCentered(title, width / 2, stripHeight / 2, label)
        if (!canFixAll) return
        val allWidth = allWidth()
        if (pressed == Target.All) drawPressed(canvas, palette, width - allWidth, 4 * density, width - 4 * density, stripHeight - 4 * density)
        label.color = palette.accentText
        canvas.drawCentered(fixAll, width - allWidth / 2, stripHeight / 2, label)
    }

    private fun drawMessage(canvas: Canvas, palette: Palette) {
        if (message == 0) return
        label.textSize = 15 * density
        label.typeface = null
        label.color = palette.faint
        label.textAlign = Paint.Align.LEFT // the layout does the rest
        val text = context.getString(message)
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

    private fun drawRow(canvas: Canvas, painter: KeyPainter, palette: Palette, index: Int, row: Row) {
        bounds.set(margin, row.top + margin / 2, width - margin, row.bottom - margin / 2)
        val down = painter.drawKey(canvas, bounds, KeyKind.LETTER, pressed == Target.Choice(index, 0), density)
        var y = row.top + margin / 2 + 10 * density + down
        val x = margin + inset
        label.textAlign = Paint.Align.LEFT
        label.textSize = TEXT_SIZE * density
        label.typeface = null
        label.color = palette.faint
        canvas.save()
        canvas.translate(x, y)
        row.line.draw(canvas)
        canvas.restore()
        y += row.line.height + 9 * density
        label.textSize = SMALL_SIZE * density
        label.color = palette.faint
        canvas.drawCentered(context.getString(row.fix.kind.label).let { if (row.fix.isCertain) it else context.getString(R.string.check_unsure, it) }, x, y, label)
        label.textAlign = Paint.Align.CENTER
        for ((number, chip) in row.others.withIndex()) drawChip(canvas, palette, chip, row.bottom - margin / 2 - CHIP_ROW * density / 2 - 4 * density + down, pressed == Target.Choice(index, number + 1))
        val keepX = width - margin - keepWidth / 2
        val keepY = (row.top + row.bottom) / 2 + down
        if (pressed == Target.Keep(index)) {
            fill.color = palette.pressed
            canvas.drawCircle(keepX, keepY, 18 * density, fill)
        }
        icons.draw(canvas, R.drawable.ic_remove, keepX, keepY, palette.faint)
    }

    private fun drawChip(canvas: Canvas, palette: Palette, chip: Chip, y: Float, isPressed: Boolean) {
        fill.color = if (isPressed) palette.accent else palette.pressed
        val half = CHIP_HEIGHT * density / 2
        canvas.drawRoundRect(chip.left, y - half, chip.right, y + half, half, half, fill)
        label.typeface = MEDIUM
        label.textSize = CHIP_TEXT * density
        label.color = if (isPressed) palette.onAccent else palette.text
        canvas.drawCentered(chip.text, (chip.left + chip.right) / 2, y, label)
    }

    private fun drawPressed(canvas: Canvas, palette: Palette, left: Float, top: Float, right: Float, bottom: Float) {
        fill.color = palette.pressed
        canvas.drawRoundRect(left, top, right, bottom, 8 * density, 8 * density, fill)
    }

    private fun laidOut(): List<Row> {
        rows?.let { return it }
        var top = 0f
        val made = fixes.map { fix ->
            val line = layOut(fix)
            val others = chipsOf(fix)
            val height = margin + 10 * density + line.height + 26 * density + if (others.isEmpty()) 0f else CHIP_ROW * density
            Row(fix, line, top, top + height, others).also { top += height }
        }
        rows = made
        return made
    }

    /** The words around the mistake, with what is wrong crossed out and what is right behind it. */
    private fun layOut(fix: Fix): StaticLayout {
        val palette = colors
        val (old, new) = text.substring(fix.start, fix.end) to fix.choices[0]
        val before = text.substring(0, fix.start).substringAfterLast('\n').let { it.takeLast(BEFORE).cutStart(it.length > BEFORE) }
        val after = text.substring(fix.end).substringBefore('\n').let { if (it.length > AFTER) it.take(AFTER) + "…" else it }
        val shown = SpannableStringBuilder(before)
        val mark = { part: String, spans: List<Any> ->
            val start = shown.length
            shown.append(part)
            spans.forEach { shown.setSpan(it, start, shown.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        // nobody would see a space that is too much
        if (old.isNotBlank()) mark(old.trimStart(), listOf(StrikethroughSpan())) else if (new.isEmpty()) mark("␣", listOf(StrikethroughSpan()))
        if (old.isNotBlank() && new.isNotBlank() && !before.endsWith(' ') || old.any { it.isLetterOrDigit() } && new.isNotBlank()) shown.append(' ')
        val color = palette?.accentText?.let { listOf(ForegroundColorSpan(it)) }.orEmpty()
        if (new.isNotEmpty()) mark(new, color + StyleSpan(Typeface.BOLD))
        shown.append(after)
        label.textSize = TEXT_SIZE * density
        label.typeface = null
        return StaticLayout.Builder.obtain(shown, 0, shown.length, label, lineWidth.toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(if (old.length + new.length > LONG) 2 else 1)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
    }

    private val lineWidth get() = width - 2 * margin - inset - keepWidth

    private fun chipsOf(fix: Fix): List<Chip> {
        label.typeface = MEDIUM
        label.textSize = CHIP_TEXT * density
        var left = margin + inset
        val end = left + lineWidth
        val chips = ArrayList<Chip>()
        if (fix.isCertain) return chips
        for (choice in fix.choices.drop(1)) {
            val right = left + label.measureText(choice) + 24 * density
            if (right > end) break
            chips += Chip(choice, left, right)
            left = right + 8 * density
        }
        return chips
    }

    /** Leaves out the word at the start if it [isCut]. */
    private fun String.cutStart(isCut: Boolean) = if (isCut) "…" + substringAfter(' ', this) else this

    private val FixKind.label
        get() = when (this) {
            FixKind.SPELLING -> R.string.check_spelling
            FixKind.GRAMMAR -> R.string.check_grammar
            FixKind.ORDER -> R.string.check_order
            FixKind.MARKS -> R.string.check_marks
        }

    private companion object {
        // sizes in dp
        const val KEEP_WIDTH = 44
        const val TEXT_SIZE = 16
        const val SMALL_SIZE = 12
        const val CHIP_TEXT = 14
        const val CHIP_HEIGHT = 30
        const val CHIP_ROW = 40

        /** How many characters to show around a mistake. */
        const val BEFORE = 18
        const val AFTER = 60

        /** From how many characters on a change gets two lines. */
        const val LONG = 24
    }
}
