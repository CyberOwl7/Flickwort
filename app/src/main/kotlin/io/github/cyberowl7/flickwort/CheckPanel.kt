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

    override fun targetAt(x: Float, y: Float): Target? {
        if (y < stripHeight) return Target.All.takeIf { canFixAll && x > width - actionWidth(fixAll) }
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

    override fun spoken(): List<Spoken> {
        val all = if (canFixAll) sayAction(Target.All, fixAll) else null
        val message = if (fixes.isEmpty() && message != 0) sayMessage(message) else null
        val items = laidOut().flatMapIndexed { index, row ->
            val right = width - margin - keepWidth
            val chipTop = row.bottom - margin / 2 - CHIP_ROW * density
            val chips = row.others.mapIndexed { number, chip -> say(Target.Choice(index, number + 1), describe(row.fix, number + 1), chip.left, chipTop, chip.right, row.bottom) }
            listOf(say(Target.Choice(index, 0), describe(row.fix, 0), 0f, row.top, right, if (chips.isEmpty()) row.bottom else chipTop)) + chips +
                say(Target.Keep(index), context.getString(R.string.say_keep), right, row.top, width, row.bottom)
        }
        return (listOf(all, message) + items).filterNotNull()
    }

    /** Says what the number [choice] of the choices of [fix] changes, and why. */
    private fun describe(fix: Fix, choice: Int): String {
        val (old, new) = text.substring(fix.start, fix.end).trim() to fix.choices[choice].trim()
        val kind = context.getString(fix.kind.label).let { if (fix.isCertain) it else context.getString(R.string.check_unsure, it) }
        return when {
            old.isEmpty() -> context.getString(R.string.say_add, new, kind)
            new.isEmpty() -> context.getString(R.string.say_delete, old, kind)
            else -> context.getString(R.string.say_fix, new, old, kind)
        }
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        if (palette != colors) rows = null
        colors = palette
        val title = if (fixes.isEmpty()) context.getString(R.string.check) else context.resources.getQuantityString(R.plurals.check_count, fixes.size, fixes.size)
        drawStrip(canvas, palette, title, fixAll.takeIf { canFixAll }, pressed == Target.All)
        if (fixes.isEmpty()) return drawMessage(canvas, palette, message)
        canvas.save()
        canvas.clipRect(0f, stripHeight, width, bottom)
        canvas.translate(0f, stripHeight - scroll)
        for ((index, row) in laidOut().withIndex()) {
            if (row.top < scroll + bottom - stripHeight && row.bottom > scroll) drawRow(canvas, painter, palette, index, row)
        }
        canvas.restore()
    }

    private fun drawRow(canvas: Canvas, painter: KeyPainter, palette: Palette, index: Int, row: Row) {
        bounds.set(margin, row.top + margin / 2, width - margin, row.bottom - margin / 2)
        val down = painter.drawKey(canvas, bounds, KeyKind.LETTER, pressed == Target.Choice(index, 0), density)
        var y = row.top + margin / 2 + 10 * density + down
        val x = margin + inset
        label.textAlign = Paint.Align.LEFT
        label.textSize = TEXT_SIZE * textUnit
        label.typeface = null
        label.color = palette.faint
        canvas.save()
        canvas.translate(x, y)
        row.line.draw(canvas)
        canvas.restore()
        y += row.line.height + 3 * density + 6 * textUnit
        label.textSize = SMALL_SIZE * textUnit
        label.color = palette.faint
        canvas.drawCentered(context.getString(row.fix.kind.label).let { if (row.fix.isCertain) it else context.getString(R.string.check_unsure, it) }, x, y, label)
        label.textAlign = Paint.Align.CENTER
        for ((number, chip) in row.others.withIndex()) drawChip(canvas, palette, chip, row.bottom - margin / 2 - CHIP_ROW * density / 2 - 4 * density + down, pressed == Target.Choice(index, number + 1))
        val keepX = width - margin - keepWidth / 2
        val keepY = (row.top + row.bottom) / 2 + down
        if (pressed == Target.Keep(index)) {
            fillPaint.color = palette.pressed
            canvas.drawCircle(keepX, keepY, 18 * density, fillPaint)
        }
        icons.draw(canvas, R.drawable.ic_remove, keepX, keepY, palette.faint)
    }

    private fun drawChip(canvas: Canvas, palette: Palette, chip: Chip, y: Float, isPressed: Boolean) {
        fillPaint.color = if (isPressed) palette.accent else palette.pressed
        val half = CHIP_HEIGHT * density / 2
        canvas.drawRoundRect(chip.left, y - half, chip.right, y + half, half, half, fillPaint)
        label.typeface = MEDIUM
        label.textSize = CHIP_TEXT * textUnit
        label.color = if (isPressed) palette.onAccent else palette.text
        canvas.drawCentered(chip.text, (chip.left + chip.right) / 2, y, label)
    }

    private fun laidOut(): List<Row> {
        rows?.let { return it }
        var top = 0f
        val made = fixes.map { fix ->
            val line = layOut(fix)
            val others = chipsOf(fix)
            val height = margin + 10 * density + line.height + 14 * density + 12 * textUnit + if (others.isEmpty()) 0f else CHIP_ROW * density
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
        label.textSize = TEXT_SIZE * textUnit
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
        label.textSize = CHIP_TEXT * textUnit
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
