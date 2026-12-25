// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import io.github.cyberowl7.flickwort.typing.Emoji
import io.github.cyberowl7.flickwort.typing.OwnField

/** What is above the keys while the user looks for an emoji: what they typed, and below it a row of emojis for that. */
class EmojiSearchPanel(private val context: Context, host: Host, private val listener: Listener) :
    Panel<EmojiSearchPanel.Target>(context, host, scrollsSideways = true) {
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
    private var tone = 0

    private var choice: ToneChoice? = null

    /** What the key to leave the emojis says, which is also here. */
    var backLabel = "ABC"

    private val emojiPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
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
        cellWidth = width / ((width / (CELL_WIDTH * density)).toInt().coerceAtLeast(1) + 0.5f)
    }

    override fun reset() {
        choice = null
        super.reset()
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

    private fun choose(tone: Int) {
        val emoji = choice?.emoji ?: return
        choice = null
        listener.onTone(tone)
        listener.onEmoji(emoji.inTone(tone))
    }

    override fun onHold(target: Target): Boolean {
        val index = (target as? Target.Found)?.index ?: return false
        val emoji = found?.getOrNull(index) ?: return false
        choice = ToneChoice.above(emoji, (index + 0.5f) * cellWidth - scroll, stripHeight, width, density)
        return choice != null
    }

    override fun onDrag(x: Float, y: Float) {
        choice?.onDrag(x, y)
        scrollTo(scroll)
    }

    /** Without a slide to one of them, the skin tones stay open for a tap. */
    override fun onRelease() {
        choice?.tone?.let(::choose)
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        drawQuery(canvas, palette)
        drawFound(canvas, palette)
        choice?.draw(canvas, palette, emojiPaint, (pressed as? Target.Tone)?.tone)
    }

    private fun drawQuery(canvas: Canvas, palette: Palette) {
        val backWidth = BACK_WIDTH * density
        val closeLeft = width - CLOSE_WIDTH * density
        if (pressed == Target.Back) drawPressed(canvas, palette, 0f, 0f, backWidth, stripHeight)
        if (pressed == Target.Close) drawPressed(canvas, palette, closeLeft, 0f, width, stripHeight)
        icons.draw(canvas, R.drawable.ic_back, backWidth / 2, stripHeight / 2, palette.faint)
        label.textAlign = Paint.Align.CENTER
        label.typeface = MEDIUM
        label.textSize = 14 * density
        label.color = palette.accentText
        canvas.drawCentered(backLabel, (closeLeft + width) / 2, stripHeight / 2, label)

        fill.color = palette.key
        val inset = 6 * density
        val corner = stripHeight / 2 - inset
        canvas.drawRoundRect(backWidth, inset, closeLeft, stripHeight - inset, corner, corner, fill)
        label.textAlign = Paint.Align.LEFT
        label.typeface = Typeface.DEFAULT
        label.textSize = 17 * density
        val left = backWidth + 16 * density
        val right = closeLeft - 16 * density
        val text = query.text
        val cursor = left + label.measureText(text, 0, query.end)
        canvas.save()
        canvas.clipRect(left - density, 0f, right + density, stripHeight)
        // the cursor stays on the screen
        canvas.translate(-(cursor - right).coerceAtLeast(0f), 0f)
        if (query.hasSelection()) {
            fill.color = palette.pressed
            canvas.drawRect(left + label.measureText(text, 0, query.start), 11 * density, cursor, stripHeight - 11 * density, fill)
        }
        label.color = if (text.isEmpty()) palette.faint else palette.text
        canvas.drawCentered(text.ifEmpty { hint }, left + if (text.isEmpty()) 4 * density else 0f, stripHeight / 2, label)
        fill.color = palette.accent
        canvas.drawRect(cursor - density, 13 * density, cursor + density, stripHeight - 13 * density, fill)
        canvas.restore()
    }

    private fun drawFound(canvas: Canvas, palette: Palette) {
        val found = found ?: return
        val y = (stripHeight + bottom) / 2
        if (found.isEmpty() && query.text.isNotBlank()) {
            label.textAlign = Paint.Align.CENTER
            label.textSize = 15 * density
            label.color = palette.faint
            canvas.drawCentered(nothing, width / 2, y, label)
        }
        emojiPaint.textSize = 27 * density
        val first = (scroll / cellWidth).toInt()
        val last = ((scroll + width) / cellWidth).toInt()
        for (index in first..last.coerceAtMost(found.lastIndex)) {
            val left = index * cellWidth - scroll
            if (pressed == Target.Found(index)) drawPressed(canvas, palette, left, stripHeight, left + cellWidth, bottom)
            canvas.drawCentered(found[index].inTone(tone), left + cellWidth / 2, y, emojiPaint)
        }
    }

    private fun drawPressed(canvas: Canvas, palette: Palette, left: Float, top: Float, right: Float, bottom: Float) {
        fill.color = palette.pressed
        val inset = 3 * density
        canvas.drawRoundRect(left + inset, top + inset, right - inset, bottom - inset, 8 * density, 8 * density, fill)
    }

    private companion object {
        // sizes in dp
        const val CELL_WIDTH = 46
        const val BACK_WIDTH = 48
        const val CLOSE_WIDTH = 56
    }
}
