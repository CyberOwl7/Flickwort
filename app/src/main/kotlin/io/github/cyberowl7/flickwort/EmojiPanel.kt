// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import io.github.cyberowl7.flickwort.typing.Emoji
import io.github.cyberowl7.flickwort.typing.EmojiGroup
import kotlin.math.ceil
import kotlin.math.min

/** All emojis, with a button for the search and a tab for each group in the strip. Holding one shows its skin tones. */
class EmojiPanel(private val context: Context, host: Host, private val listener: Listener) :
    EmojiListPanel<EmojiPanel.Target>(context, host, listener) {
    interface Listener {
        fun onEmoji(emoji: String)

        /** The user chose a skin tone, which all emojis get from now on. */
        fun onTone(tone: Int)

        /** The user wants to find emojis by typing what they are called. */
        fun onSearch()
    }

    sealed interface Target {
        data object Search : Target
        data class Tab(val section: Int) : Target
        data class Cell(val section: Int, val index: Int) : Target

        /** A skin tone of the emoji that was held. */
        data class Tone(val tone: Int) : Target

        /** Next to the skin tones, which closes them. */
        data object Outside : Target
    }

    /** A group of emojis at [top] in the list. */
    private class Section(val icon: String, val title: String, val emojis: List<Emoji>, val top: Float)

    private var groups: List<EmojiGroup> = emptyList()
    private var recent: List<String> = emptyList()
    private var sections: List<Section> = emptyList()

    private val tabPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val gray = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })

    /** The same but lighter, because some emojis would hardly be visible on dark keys. */
    private val lightGray = ColorMatrixColorFilter(
        ColorMatrix().apply {
            setSaturation(0f)
            postConcat(ColorMatrix(floatArrayOf(0.7f, 0f, 0f, 0f, 76f, 0f, 0.7f, 0f, 0f, 76f, 0f, 0f, 0.7f, 0f, 76f, 0f, 0f, 0f, 1f, 0f)))
        },
    )

    private var columns = 1
    private var cellWidth = 0f
    private val cellHeight get() = CELL_HEIGHT * textUnit
    private val headerHeight = HEADER_HEIGHT * density

    override var listLength = 0f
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
        columns = (width / (CELL_WIDTH * textUnit)).toInt().coerceAtLeast(1)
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
        listLength = top + BOTTOM_SPACE * density
    }

    /** The first one is the button for the search. */
    private val tabWidth get() = width / (sections.size + 1)

    /** The section that most of what is on the screen belongs to. */
    private fun currentSection() = sections.indexOfLast { it.top <= scroll + cellHeight }.coerceAtLeast(0)

    override fun targetAt(x: Float, y: Float): Target? {
        choice?.let { choice ->
            return choice.toneAt(x, y)?.let(Target::Tone) ?: Target.Outside
        }
        if (sections.isEmpty()) return null
        if (y < stripHeight) return if (x < tabWidth) Target.Search else Target.Tab((x / tabWidth).toInt().minus(1).coerceIn(sections.indices))
        val inList = y - stripHeight + scroll
        val section = sections.indexOfLast { it.top <= inList }.coerceAtLeast(0)
        val row = (inList - sections[section].top - headerHeight) / cellHeight
        if (row < 0) return null
        val index = row.toInt() * columns + (x / cellWidth).toInt().coerceIn(0, columns - 1)
        return Target.Cell(section, index).takeIf { index in sections[section].emojis.indices }
    }

    override fun onTap(target: Target) {
        when (target) {
            Target.Search -> listener.onSearch()
            is Target.Tab -> scrollTo(sections[target.section].top)
            is Target.Cell -> listener.onEmoji(sections[target.section].emojis[target.index].inTone(tone))
            is Target.Tone -> choose(target.tone)
            Target.Outside -> choice = null
        }
    }

    override fun onHold(target: Target): Boolean {
        if (target !is Target.Cell) return false
        val x = (target.index % columns + 0.5f) * cellWidth
        val top = stripHeight - scroll + sections[target.section].top + headerHeight + target.index / columns * cellHeight
        choice = ToneChoice.above(sections[target.section].emojis[target.index], x, top, width, density)
        return choice != null
    }

    override fun spoken(): List<Spoken> {
        choice?.let { return sayTones(it, Target::Tone) }
        if (sections.isEmpty()) return emptyList()
        val search = say(Target.Search, context.getString(R.string.emoji_search), 0f, 0f, tabWidth, stripHeight, isInList = false)
        val current = currentSection()
        val tabs = sections.mapIndexed { index, section ->
            val left = (index + 1) * tabWidth
            say(Target.Tab(index), section.title, left, 0f, left + tabWidth, stripHeight, isInList = false, isSelected = index == current)
        }
        val cells = sections.withIndex().flatMap { (number, section) ->
            val cells = section.top + headerHeight
            val first = ((scroll - cells) / cellHeight).toInt().coerceAtLeast(0) * columns
            val last = (((scroll + bottom - stripHeight - cells) / cellHeight).toInt() + 1) * columns
            (first until last.coerceAtMost(section.emojis.size)).map { index ->
                val left = index % columns * cellWidth
                val top = cells + index / columns * cellHeight
                val emoji = section.emojis[index]
                say(Target.Cell(number, index), emoji.inTone(tone), left, top, left + cellWidth, top + cellHeight, isKey = true, holds = emoji.hasTones)
            }
        }
        return (listOf(search) + tabs + cells).filterNotNull()
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        if (sections.isEmpty()) return
        drawTabs(canvas, palette)
        canvas.save()
        canvas.clipRect(0f, stripHeight, width, bottom)
        canvas.translate(0f, stripHeight - scroll)
        val visible = scroll..scroll + bottom - stripHeight
        label.textSize = 13 * textUnit
        label.typeface = MEDIUM
        label.color = palette.faint
        label.textAlign = Paint.Align.LEFT
        emojiPaint.textSize = 27 * textUnit
        val cell = pressed as? Target.Cell
        for ((number, section) in sections.withIndex()) {
            if (section.top > visible.endInclusive) break
            canvas.drawCentered(section.title, 10 * density, section.top + headerHeight / 2, label)
            val cells = section.top + headerHeight
            val first = ((visible.start - cells) / cellHeight).toInt().coerceAtLeast(0) * columns
            val last = (((visible.endInclusive - cells) / cellHeight).toInt() + 1) * columns
            for (index in first until last.coerceAtMost(section.emojis.size)) {
                val left = index % columns * cellWidth
                val top = cells + index / columns * cellHeight
                if (cell != null && cell.section == number && cell.index == index) drawPressed(canvas, palette, left, top, left + cellWidth, top + cellHeight)
                canvas.drawCentered(section.emojis[index].inTone(tone), left + cellWidth / 2, top + cellHeight / 2, emojiPaint)
            }
        }
        canvas.restore()
        choice?.draw(canvas, palette, emojiPaint, (pressed as? Target.Tone)?.tone)
    }

    private fun drawTabs(canvas: Canvas, palette: Palette) {
        val current = currentSection()
        tabPaint.textSize = min(19 * textUnit, tabWidth * 0.7f)
        val isDark = ColorUtils.calculateLuminance(palette.background) < 0.5
        val dimmed = if (isDark) lightGray else gray
        val dimmedAlpha = if (isDark) LIGHT_GRAY_ALPHA else GRAY_ALPHA
        if (pressed == Target.Search) drawPressed(canvas, palette, 0f, 4 * density, tabWidth, stripHeight - 4 * density)
        icons.draw(canvas, R.drawable.ic_search, tabWidth / 2, stripHeight / 2, palette.text)
        for ((index, section) in sections.withIndex()) {
            val left = (index + 1) * tabWidth
            if (pressed == Target.Tab(index)) drawPressed(canvas, palette, left, 4 * density, left + tabWidth, stripHeight - 4 * density)
            tabPaint.colorFilter = if (index == current) null else dimmed
            tabPaint.alpha = if (index == current) 255 else dimmedAlpha
            canvas.drawCentered(section.icon, left + tabWidth / 2, stripHeight / 2, tabPaint)
            if (index == current) {
                fillPaint.color = palette.accent
                val half = 9 * density
                val x = left + tabWidth / 2
                canvas.drawRoundRect(x - half, stripHeight - 5 * density, x + half, stripHeight - 2.5f * density, density, density, fillPaint)
            }
        }
    }

    private companion object {
        // sizes in dp
        const val CELL_WIDTH = 44
        const val CELL_HEIGHT = 44
        const val HEADER_HEIGHT = 28
        const val BOTTOM_SPACE = 4

        const val GRAY_ALPHA = 150
        const val LIGHT_GRAY_ALPHA = 210

        /** For the recent ones and then every group. */
        val ICONS = listOf("🕘", "😀", "👋", "🐻", "🍔", "🚗", "⚽", "💡", "❤️", "🏁")
    }
}
