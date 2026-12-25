// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import io.github.cyberowl7.flickwort.typing.Emoji
import io.github.cyberowl7.flickwort.typing.EmojiGroup
import kotlin.math.ceil

/** All emojis, with a tab for each group in the strip. Holding one shows its skin tones. */
class EmojiPanel(private val context: Context, host: Host, private val listener: Listener) : Panel<EmojiPanel.Target>(context, host) {
    interface Listener {
        fun onEmoji(emoji: String)

        /** The user chose a skin tone, which all emojis get from now on. */
        fun onTone(tone: Int)
    }

    sealed interface Target {
        data class Tab(val section: Int) : Target
        data class Cell(val section: Int, val index: Int) : Target

        /** A skin tone of the emoji that was held. */
        data class Tone(val tone: Int) : Target

        /** Next to the skin tones, which closes them. */
        data object Outside : Target
    }

    /** A group of emojis at [top] in the list. */
    private class Section(val icon: String, val title: String, val emojis: List<Emoji>, val top: Float)

    /** The skin tones to choose from, at [bounds]. */
    private class Choice(val emoji: Emoji, val bounds: RectF, var tone: Int? = null)

    private var groups: List<EmojiGroup> = emptyList()
    private var recent: List<String> = emptyList()
    private var tone = 0
    private var sections: List<Section> = emptyList()
    private var choice: Choice? = null

    private val emojiPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tabPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val gray = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })

    /** The same but lighter, because some emojis would hardly be visible on dark keys. */
    private val lightGray = ColorMatrixColorFilter(
        ColorMatrix().apply {
            setSaturation(0f)
            postConcat(ColorMatrix(floatArrayOf(0.7f, 0f, 0f, 0f, 76f, 0f, 0.7f, 0f, 0f, 76f, 0f, 0f, 0.7f, 0f, 76f, 0f, 0f, 0f, 1f, 0f)))
        },
    )
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()

    private var columns = 1
    private var cellWidth = 0f
    private val cellHeight = CELL_HEIGHT * density
    private val headerHeight = HEADER_HEIGHT * density

    override var listHeight = 0f
        private set

    fun show(groups: List<EmojiGroup>, recent: List<String>, tone: Int) {
        if (groups === this.groups && recent == this.recent && tone == this.tone) return
        this.groups = groups
        this.recent = recent
        this.tone = tone
        onPlaced()
        scrollTo(scroll)
    }

    override fun onPlaced() {
        choice = null
        columns = (width / (CELL_WIDTH * density)).toInt().coerceAtLeast(1)
        cellWidth = width / columns
        val names = context.resources.getStringArray(R.array.emoji_groups)
        var top = 0f
        val filled = listOf(EmojiGroup(recent.map { Emoji(listOf(it)) })) + groups
        sections = filled.mapIndexedNotNull { index, group ->
            if (group.emojis.isEmpty()) return@mapIndexedNotNull null
            Section(ICONS[index], names[index], group.emojis, top).also {
                top += headerHeight + ceil(group.emojis.size / columns.toFloat()) * cellHeight
            }
        }
        listHeight = top + BOTTOM_SPACE * density
    }

    override fun reset() {
        choice = null
        super.reset()
    }

    private val tabWidth get() = width / sections.size

    /** The section that most of what is on the screen belongs to. */
    private fun currentSection() = sections.indexOfLast { it.top <= scroll + cellHeight }.coerceAtLeast(0)

    override fun targetAt(x: Float, y: Float): Target? {
        choice?.let { choice ->
            return if (choice.bounds.contains(x, y)) Target.Tone(toneAt(choice, x)) else Target.Outside
        }
        if (sections.isEmpty()) return null
        if (y < stripHeight) return Target.Tab((x / tabWidth).toInt().coerceIn(sections.indices))
        val inList = y - stripHeight + scroll
        val section = sections.indexOfLast { it.top <= inList }.coerceAtLeast(0)
        val row = (inList - sections[section].top - headerHeight) / cellHeight
        if (row < 0) return null
        val index = row.toInt() * columns + (x / cellWidth).toInt().coerceIn(0, columns - 1)
        return Target.Cell(section, index).takeIf { index in sections[section].emojis.indices }
    }

    private fun toneAt(choice: Choice, x: Float) =
        ((x - choice.bounds.left) / choice.bounds.width() * (Emoji.TONES + 1)).toInt().coerceIn(0, Emoji.TONES)

    override fun onTap(target: Target) {
        when (target) {
            is Target.Tab -> scrollTo(sections[target.section].top)
            is Target.Cell -> listener.onEmoji(sections[target.section].emojis[target.index].inTone(tone))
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
        if (target !is Target.Cell) return false
        val emoji = sections[target.section].emojis[target.index].takeIf { it.hasTones } ?: return false
        val size = TONE_SIZE * density
        val margin = 4 * density
        val halfWidth = size * (Emoji.TONES + 1) / 2
        val x = ((target.index % columns + 0.5f) * cellWidth).coerceIn(halfWidth + margin, width - halfWidth - margin)
        val cellTop = stripHeight - scroll + sections[target.section].let { it.top + headerHeight } + target.index / columns * cellHeight
        val top = (cellTop - size - margin).coerceAtLeast(margin)
        choice = Choice(emoji, RectF(x - halfWidth, top, x + halfWidth, top + size))
        return true
    }

    override fun onDrag(x: Float, y: Float) {
        val choice = choice ?: return
        // the finger is below what it points at
        val isClose = y > choice.bounds.top - cellHeight && y < choice.bounds.bottom + 2 * cellHeight
        choice.tone = if (isClose) toneAt(choice, x) else null
        scrollTo(scroll)
    }

    /** Without a slide to one of them, the skin tones stay open for a tap. */
    override fun onRelease() {
        choice?.tone?.let(::choose)
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        if (sections.isEmpty()) return
        drawTabs(canvas, palette)
        canvas.save()
        canvas.clipRect(0f, stripHeight, width, bottom)
        canvas.translate(0f, stripHeight - scroll)
        val visible = scroll..scroll + bottom - stripHeight
        label.textSize = 13 * density
        label.typeface = MEDIUM
        label.color = palette.faint
        label.textAlign = Paint.Align.LEFT
        emojiPaint.textSize = 27 * density
        for ((number, section) in sections.withIndex()) {
            if (section.top > visible.endInclusive) break
            canvas.drawCentered(section.title, 10 * density, section.top + headerHeight / 2, label)
            val cells = section.top + headerHeight
            val first = ((visible.start - cells) / cellHeight).toInt().coerceAtLeast(0) * columns
            val last = (((visible.endInclusive - cells) / cellHeight).toInt() + 1) * columns
            for (index in first until last.coerceAtMost(section.emojis.size)) {
                val left = index % columns * cellWidth
                val top = cells + index / columns * cellHeight
                if (pressed == Target.Cell(number, index)) drawPressed(canvas, palette, left, top, left + cellWidth, top + cellHeight)
                canvas.drawCentered(section.emojis[index].inTone(tone), left + cellWidth / 2, top + cellHeight / 2, emojiPaint)
            }
        }
        canvas.restore()
        choice?.let { drawChoice(canvas, palette, it) }
    }

    private fun drawTabs(canvas: Canvas, palette: Palette) {
        val current = currentSection()
        tabPaint.textSize = 19 * density
        val isDark = ColorUtils.calculateLuminance(palette.background) < 0.5
        val dimmed = if (isDark) lightGray else gray
        val dimmedAlpha = if (isDark) LIGHT_GRAY_ALPHA else GRAY_ALPHA
        for ((index, section) in sections.withIndex()) {
            val left = index * tabWidth
            if (pressed == Target.Tab(index)) drawPressed(canvas, palette, left, 4 * density, left + tabWidth, stripHeight - 4 * density)
            tabPaint.colorFilter = if (index == current) null else dimmed
            tabPaint.alpha = if (index == current) 255 else dimmedAlpha
            canvas.drawCentered(section.icon, left + tabWidth / 2, stripHeight / 2, tabPaint)
            if (index == current) {
                fill.color = palette.accent
                val half = 9 * density
                val x = left + tabWidth / 2
                canvas.drawRoundRect(x - half, stripHeight - 5 * density, x + half, stripHeight - 2.5f * density, density, density, fill)
            }
        }
    }

    private fun drawPressed(canvas: Canvas, palette: Palette, left: Float, top: Float, right: Float, bottom: Float) {
        fill.color = palette.pressed
        canvas.drawRoundRect(left, top, right, bottom, 8 * density, 8 * density, fill)
    }

    private fun drawChoice(canvas: Canvas, palette: Palette, choice: Choice) {
        fill.color = palette.popup
        fill.setShadowLayer(4 * density, 0f, density, 0x55000000)
        canvas.drawRoundRect(choice.bounds, 12 * density, 12 * density, fill)
        fill.clearShadowLayer()
        val size = choice.bounds.width() / (Emoji.TONES + 1)
        val marked = choice.tone ?: (pressed as? Target.Tone)?.tone
        for (tone in 0..Emoji.TONES) {
            val left = choice.bounds.left + tone * size
            bounds.set(left, choice.bounds.top, left + size, choice.bounds.bottom)
            bounds.inset(3 * density, 3 * density)
            if (tone == marked) drawPressed(canvas, palette, bounds.left, bounds.top, bounds.right, bounds.bottom)
            canvas.drawCentered(choice.emoji.inTone(tone), bounds.centerX(), bounds.centerY(), emojiPaint)
        }
    }

    private companion object {
        // sizes in dp
        const val CELL_WIDTH = 44
        const val CELL_HEIGHT = 44
        const val HEADER_HEIGHT = 28
        const val TONE_SIZE = 48
        const val BOTTOM_SPACE = 4

        const val GRAY_ALPHA = 150
        const val LIGHT_GRAY_ALPHA = 210

        /** For the recent ones and then every group. */
        val ICONS = listOf("🕘", "😀", "👋", "🐻", "🍔", "🚗", "⚽", "💡", "❤️", "🏁")
    }
}
