// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import io.github.cyberowl7.flickwort.typing.Emoji

/** The skin tones of an [emoji] that was held, to choose from at [bounds]. */
class ToneChoice private constructor(val emoji: Emoji, private val bounds: RectF, private val density: Float) {
    /** The one that the finger has slid to. */
    var tone: Int? = null
        private set
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cell = RectF()

    fun toneAt(x: Float, y: Float) = if (bounds.contains(x, y)) toneAt(x) else null

    private fun toneAt(x: Float) = ((x - bounds.left) / bounds.width() * (Emoji.TONES + 1)).toInt().coerceIn(0, Emoji.TONES)

    fun placeOf(tone: Int): RectF {
        val size = bounds.width() / (Emoji.TONES + 1)
        return RectF(bounds.left + tone * size, bounds.top, bounds.left + (tone + 1) * size, bounds.bottom)
    }

    /** The finger that holds the emoji is at [x], [y]. It is below what it points at. */
    fun onDrag(x: Float, y: Float) {
        val isClose = y > bounds.top - REACH_ABOVE * density && y < bounds.bottom + REACH_BELOW * density
        tone = if (isClose) toneAt(x) else null
    }

    /** @param pressed the tone that is being tapped */
    fun draw(canvas: Canvas, palette: Palette, paint: Paint, pressed: Int?) {
        fill.color = palette.popup
        fill.setShadowLayer(4 * density, 0f, density, 0x55000000)
        canvas.drawRoundRect(bounds, 12 * density, 12 * density, fill)
        fill.clearShadowLayer()
        fill.color = palette.pressed
        val size = bounds.width() / (Emoji.TONES + 1)
        for (tone in 0..Emoji.TONES) {
            val left = bounds.left + tone * size
            cell.set(left, bounds.top, left + size, bounds.bottom)
            cell.inset(3 * density, 3 * density)
            if (tone == (this.tone ?: pressed)) canvas.drawRoundRect(cell, 8 * density, 8 * density, fill)
            canvas.drawCentered(emoji.inTone(tone), cell.centerX(), cell.centerY(), paint)
        }
    }

    companion object {
        // sizes in dp
        private const val SIZE = 48
        private const val MARGIN = 4
        private const val REACH_ABOVE = 44
        private const val REACH_BELOW = 88

        /** Above the [emoji] whose middle is at [x] and whose top is at [top], in a panel that is [width] wide. */
        fun above(emoji: Emoji, x: Float, top: Float, width: Float, density: Float): ToneChoice? {
            if (!emoji.hasTones) return null
            val halfWidth = SIZE * density * (Emoji.TONES + 1) / 2
            val margin = MARGIN * density
            val middle = x.coerceIn(halfWidth + margin, width - halfWidth - margin)
            val choiceTop = (top - SIZE * density - margin).coerceAtLeast(margin)
            return ToneChoice(emoji, RectF(middle - halfWidth, choiceTop, middle + halfWidth, choiceTop + SIZE * density), density)
        }
    }
}
