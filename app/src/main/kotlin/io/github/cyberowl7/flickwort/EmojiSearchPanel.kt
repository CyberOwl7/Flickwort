// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import io.github.cyberowl7.flickwort.typing.Emoji
import io.github.cyberowl7.flickwort.typing.OwnField

/** What is above the keys while the user looks for an emoji: what they typed, and below it a row of emojis for that. */
class EmojiSearchPanel(private val context: Context, host: Host, private val listener: Listener) :
    EmojiListPanel<EmojiSearchPanel.Target>(context, host, listener, scrollsSideways = true) {
    interface Listener : EmojiPanel.Listener {
        /** Goes back to all emojis, or right to the text if [toText] is true. */
        fun onLeaveSearch(toText: Boolean)
    }

    sealed interface Target {
        data object Back : Target
        data object Close : Target
        data class Found(val index: Int) : Target

        /** A skin tone of the emoji that was held. */
        data class Tone(val tone: Int) : Target

        /** Next to the skin tones, which closes them. */
        data object Outside : Target
    }

    private var query = OwnField()

    /** Null as long as there is nothing to look for them with. */
    private var found: List<Emoji>? = null

    /** What the key to leave the emojis says, which is also here. */
    var backLabel = "ABC"

    private val hint = context.getString(R.string.emoji_search)
    private val nothing = context.getString(R.string.emoji_search_nothing)
    private var cellWidth = 1f

    override val listLength get() = found.orEmpty().size * cellWidth

    /** @param isNew whether [found] is for another query, so that the best ones have to be on the screen */
    fun show(query: OwnField, found: List<Emoji>?, tone: Int, isNew: Boolean) {
        this.query = query
        this.found = found
        this.tone = tone
        if (isNew) reset() else scrollTo(scroll)
    }

    override fun onPlaced() {
        choice = null
        // half of one more shows that there are others
        cellWidth = width / ((width / (CELL_WIDTH * textUnit)).toInt().coerceAtLeast(1) + 0.5f)
    }

    override fun targetAt(x: Float, y: Float): Target? {
        choice?.let { return it.toneAt(x, y)?.let(Target::Tone) ?: Target.Outside }
        if (y < stripHeight) return if (x < BACK_WIDTH * density) Target.Back else Target.Close.takeIf { x > width - CLOSE_WIDTH * density }
        return ((x + scroll) / cellWidth).toInt().takeIf { it in found.orEmpty().indices }?.let(Target::Found)
    }

    override fun onTap(target: Target) {
        when (target) {
            Target.Back -> listener.onLeaveSearch(toText = false)
            Target.Close -> listener.onLeaveSearch(toText = true)
            is Target.Found -> found?.getOrNull(target.index)?.let { listener.onEmoji(it.inTone(tone)) }
            is Target.Tone -> choose(target.tone)
            Target.Outside -> choice = null
        }
    }

    override fun onHold(target: Target): Boolean {
        val index = (target as? Target.Found)?.index ?: return false
        val emoji = found?.getOrNull(index) ?: return false
        choice = ToneChoice.above(emoji, (index + 0.5f) * cellWidth - scroll, stripHeight, width, density)
        return choice != null
    }

    override fun spoken(): List<Spoken> {
        choice?.let { return sayTones(it, Target::Tone) }
        val (backWidth, closeLeft) = BACK_WIDTH * density to width - CLOSE_WIDTH * density
        val typed = Spoken("query", RectF(backWidth, 0f, closeLeft, stripHeight), query.text.ifEmpty { hint }) {}
        val emojis = found.orEmpty().mapIndexed { index, emoji ->
            say(Target.Found(index), emoji.inTone(tone), index * cellWidth, stripHeight, (index + 1) * cellWidth, bottom, isKey = true, holds = emoji.hasTones)
        }
        return listOfNotNull(
            say(Target.Back, context.getString(R.string.back), 0f, 0f, backWidth, stripHeight, isInList = false),
            typed,
            say(Target.Close, context.getString(R.string.say_leave_panel), closeLeft, 0f, width, stripHeight, isInList = false),
        ) + emojis.filterNotNull()
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        drawQuery(canvas, palette)
        drawFound(canvas, palette)
        choice?.draw(canvas, palette, emojiPaint, (pressed as? Target.Tone)?.tone)
    }

    private fun drawQuery(canvas: Canvas, palette: Palette) {
        val backWidth = BACK_WIDTH * density
        val closeLeft = width - CLOSE_WIDTH * density
        if (pressed == Target.Back) drawInset(canvas, palette, 0f, 0f, backWidth, stripHeight)
        if (pressed == Target.Close) drawInset(canvas, palette, closeLeft, 0f, width, stripHeight)
        icons.draw(canvas, R.drawable.ic_back, backWidth / 2, stripHeight / 2, palette.faint)
        label.textAlign = Paint.Align.CENTER
        label.typeface = MEDIUM
        label.textSize = 14 * textUnit
        label.color = palette.accentText
        canvas.drawCentered(backLabel, (closeLeft + width) / 2, stripHeight / 2, label)

        fillPaint.color = palette.key
        val inset = 6 * density
        val corner = stripHeight / 2 - inset
        canvas.drawRoundRect(backWidth, inset, closeLeft, stripHeight - inset, corner, corner, fillPaint)
        label.textAlign = Paint.Align.LEFT
        label.typeface = Typeface.DEFAULT
        label.textSize = 17 * textUnit
        val left = backWidth + 16 * density
        val right = closeLeft - 16 * density
        val text = query.text
        val cursor = left + label.measureText(text, 0, query.end)
        canvas.save()
        canvas.clipRect(left - density, 0f, right + density, stripHeight)
        // the cursor stays on the screen
        canvas.translate(-(cursor - right).coerceAtLeast(0f), 0f)
        if (query.hasSelection()) {
            fillPaint.color = palette.pressed
            canvas.drawRect(left + label.measureText(text, 0, query.start), 11 * density, cursor, stripHeight - 11 * density, fillPaint)
        }
        label.color = if (text.isEmpty()) palette.faint else palette.text
        canvas.drawCentered(text.ifEmpty { hint }, left + if (text.isEmpty()) 4 * density else 0f, stripHeight / 2, label)
        fillPaint.color = palette.accent
        canvas.drawRect(cursor - density, 13 * density, cursor + density, stripHeight - 13 * density, fillPaint)
        canvas.restore()
    }

    private fun drawFound(canvas: Canvas, palette: Palette) {
        val found = found ?: return
        val y = (stripHeight + bottom) / 2
        if (found.isEmpty() && query.text.isNotBlank()) {
            label.textAlign = Paint.Align.CENTER
            label.textSize = 15 * textUnit
            label.color = palette.faint
            canvas.drawCentered(nothing, width / 2, y, label)
        }
        emojiPaint.textSize = 27 * textUnit
        val first = (scroll / cellWidth).toInt()
        val last = ((scroll + width) / cellWidth).toInt()
        for (index in first..last.coerceAtMost(found.lastIndex)) {
            val left = index * cellWidth - scroll
            if (pressed == Target.Found(index)) drawInset(canvas, palette, left, stripHeight, left + cellWidth, bottom)
            canvas.drawCentered(found[index].inTone(tone), left + cellWidth / 2, y, emojiPaint)
        }
    }

    private fun drawInset(canvas: Canvas, palette: Palette, left: Float, top: Float, right: Float, bottom: Float) {
        val inset = 3 * density
        drawPressed(canvas, palette, left + inset, top + inset, right - inset, bottom - inset)
    }

    private companion object {
        // sizes in dp
        const val CELL_WIDTH = 46
        const val BACK_WIDTH = 48
        const val CLOSE_WIDTH = 56
    }
}
