// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils
import kotlin.math.min

/** The text of the text field in another language, to put it in its place. */
class TranslationPanel(private val context: Context, host: Host, private val listener: Listener) :
    Panel<TranslationPanel.Target>(context, host) {
    interface Listener {
        /** Puts the translation into the text field. */
        fun onUseTranslation()

        /** The user wants to translate into the language with this [code]. */
        fun onTranslateInto(code: String)

        /** The text is not in the language that it seemed to be in. */
        fun onOtherSource()

        /** The user wants another translator. */
        fun onSwitchTranslator()

        /** The user wants to see the translation while they type. */
        fun onTranslateWhileTyping()

        /** Tapped what is there instead of a translation. */
        fun onTranslationMessage()
    }

    /**
     * What there is to see. Languages are ISO 639 codes.
     *
     * @param text the translation, or null if there is only a [message]
     * @param isCopied whether the text comes from the clipboard, so that there is nothing to replace
     * @param translator who translates
     * @param otherTranslator offers another one, or null
     */
    data class Content(
        val from: String?,
        val to: String?,
        val targets: List<String>,
        val text: String?,
        val message: String,
        val isCopied: Boolean,
        val translator: String,
        val otherTranslator: String?,
    )

    sealed interface Target {
        data object Use : Target
        data class Into(val code: String) : Target
        data object Source : Target
        data object Translator : Target
        data object WhileTyping : Target
        data object Message : Target
    }

    /** Something to tap with a [name]. Its place is in the list. */
    private class Chip(val target: Target, val name: String, val place: RectF, val isOn: Boolean)

    /** Where everything is in the list. */
    private class Placed(val chips: List<Chip>, val line: StaticLayout, val card: RectF, val length: Float)

    private var content: Content? = null

    /** Null if it has to be made again. */
    private var placed: Placed? = null
    private val names = HashMap<String, String>()
    private val bounds = RectF()
    private val margin = 6 * density
    private val inset = 14 * density

    override val listLength get() = placed()?.length ?: 0f

    fun show(content: Content) {
        if (content == this.content) return
        val isOther = content.text != this.content?.text
        this.content = content
        placed = null
        cancel() // the finger could be on something else now
        scrollTo(if (isOther) 0f else scroll)
    }

    override fun onPlaced() {
        placed = null
    }

    override fun reset() {
        content = null
        placed = null
        super.reset()
    }

    private fun nameOf(code: String) = names.getOrPut(code) { languageName(context, code) }

    private val useLabel get() = context.getString(if (content?.isCopied == true) R.string.translate_insert else R.string.translate_replace)

    override fun targetAt(x: Float, y: Float): Target? {
        val content = content ?: return null
        val hasText = content.text != null
        if (y < stripHeight) return Target.Use.takeIf { hasText && x > width - actionWidth(useLabel) }
        val placed = placed() ?: return null
        val inList = y - stripHeight + scroll
        val slack = CHIP_GAP * density / 2
        val chip = placed.chips.find { x >= it.place.left - slack && x < it.place.right + slack && inList >= it.place.top - slack && inList < it.place.bottom + slack }
        if (chip != null) return chip.target
        return if (inList >= placed.card.top && inList < placed.card.bottom) if (hasText) Target.Use else Target.Message else null
    }

    override fun onTap(target: Target) = when (target) {
        Target.Use -> listener.onUseTranslation()
        is Target.Into -> listener.onTranslateInto(target.code)
        Target.Source -> listener.onOtherSource()
        Target.Translator -> listener.onSwitchTranslator()
        Target.WhileTyping -> listener.onTranslateWhileTyping()
        Target.Message -> listener.onTranslationMessage()
    }

    override fun spoken(): List<Spoken> {
        val content = content ?: return emptyList()
        val placed = placed() ?: return emptyList()
        val chips = placed.chips.map { say(it.target, it.name, it.place.left, it.place.top, it.place.right, it.place.bottom, isSelected = it.isOn) }
        // the button above does the same
        val (target, text) = if (content.text == null) Target.Message to content.message else Target.Use to "$useLabel: ${content.text}"
        return (chips + placed.card.let { say(target, text, it.left, it.top, it.right, it.bottom) }).filterNotNull()
    }

    override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
        val content = content ?: return
        drawStrip(canvas, palette, content)
        val placed = placed() ?: return
        canvas.save()
        canvas.clipRect(0f, stripHeight, width, bottom)
        canvas.translate(0f, stripHeight - scroll)
        placed.chips.forEach { drawChip(canvas, palette, it) }
        val isText = content.text != null
        var y = placed.card.centerY() - placed.line.height / 2f
        if (isText) {
            bounds.set(placed.card)
            y += painter.drawKey(canvas, bounds, KeyKind.LETTER, pressed == Target.Use, density)
        }
        label.textSize = TEXT_SIZE * textUnit
        label.typeface = null
        label.color = if (isText) palette.text else palette.faint
        label.textAlign = Paint.Align.LEFT // the layout does the rest
        canvas.save()
        canvas.translate(placed.card.left + inset, y)
        placed.line.draw(canvas)
        canvas.restore()
        label.textAlign = Paint.Align.CENTER
        canvas.restore()
    }

    private fun drawStrip(canvas: Canvas, palette: Palette, content: Content) {
        val unit = min(textUnit, MOST_IN_STRIP * density) // two lines have to fit
        val useWidth = actionWidth(useLabel)
        val left = SIDE * density
        val room = width - useWidth - left
        val title = if (content.from == null || content.to == null) context.getString(R.string.translate)
        else context.getString(R.string.translate_from_to, nameOf(content.from), nameOf(content.to))
        val x = left + room / 2
        label.typeface = MEDIUM
        label.textSize = 15 * unit
        label.color = palette.text
        canvas.drawCentered(TextUtils.ellipsize(title, label, room, TextUtils.TruncateAt.END).toString(), x, stripHeight / 2 - 7 * unit, label)
        // it always says where the text goes
        label.typeface = null
        label.textSize = SMALL_SIZE * unit
        label.color = palette.faint
        canvas.drawCentered(TextUtils.ellipsize(content.translator, label, room, TextUtils.TruncateAt.END).toString(), x, stripHeight / 2 + 10 * unit, label)
        if (content.text == null) return
        if (pressed == Target.Use) {
            drawPressed(canvas, palette, width - useWidth, 4 * density, width - 4 * density, stripHeight - 4 * density)
        }
        label.typeface = MEDIUM
        label.textSize = 15 * textUnit
        label.color = palette.accentText
        canvas.drawCentered(useLabel, width - useWidth / 2, stripHeight / 2, label)
    }

    private fun drawChip(canvas: Canvas, palette: Palette, chip: Chip) {
        val isOn = chip.isOn || pressed == chip.target
        val isTarget = chip.target is Target.Into
        fillPaint.color = if (isOn) palette.accent else palette.pressed
        val radius = chip.place.height() / 2
        canvas.drawRoundRect(chip.place, radius, radius, fillPaint)
        label.typeface = if (isTarget) MEDIUM else null
        label.textSize = (if (isTarget) CHIP_TEXT else SMALL_SIZE) * textUnit
        label.color = if (isOn) palette.onAccent else palette.text
        canvas.drawCentered(chip.name, chip.place.centerX(), chip.place.centerY(), label)
    }

    private fun placed(): Placed? {
        val content = content ?: return null
        if (width == 0f) return null
        placed?.let { return it }
        val chips = ArrayList<Chip>()
        label.typeface = MEDIUM
        label.textSize = CHIP_TEXT * textUnit
        var top = placeChips(chips, content.targets.map { Target.Into(it) to nameOf(it) }, margin, CHIP_HEIGHT, isOn = content.to)
        label.typeface = null
        label.textSize = TEXT_SIZE * textUnit
        val shown = content.text?.trim() ?: content.message
        val line = StaticLayout.Builder.obtain(shown, 0, shown.length, label, (width - 2 * margin - 2 * inset).toInt().coerceAtLeast(1))
            .setAlignment(if (content.text == null) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(2 * density, 1f)
            .setIncludePad(false)
            .build()
        val card = RectF(margin, top, width - margin, top + line.height + 2 * inset)
        top = card.bottom + margin
        label.textSize = SMALL_SIZE * textUnit
        val others = listOfNotNull(
            content.from?.let { Target.Source to context.getString(R.string.translate_from, nameOf(it)) },
            content.otherTranslator?.let { Target.Translator to it },
            Target.WhileTyping to context.getString(R.string.preview),
        )
        top = placeChips(chips, others, top, SMALL_CHIP_HEIGHT, isOn = null)
        return Placed(chips, line, card, top).also { placed = it }
    }

    /** Puts them next to each other from [start] on, in as many rows as they need. Returns where the last one ends. */
    private fun placeChips(chips: MutableList<Chip>, new: List<Pair<Target, String>>, start: Float, height: Int, isOn: String?): Float {
        if (new.isEmpty()) return start
        val gap = CHIP_GAP * density
        var left = margin
        var top = start
        for ((target, name) in new) {
            val width = (label.measureText(name) + 24 * density).coerceAtMost(this.width - 2 * margin)
            if (left > margin && left + width > this.width - margin) {
                left = margin
                top += height * density + gap
            }
            chips += Chip(target, name, RectF(left, top, left + width, top + height * density), (target as? Target.Into)?.code == isOn && isOn != null)
            left += width + gap
        }
        return top + height * density + gap
    }

    private companion object {
        // sizes in dp
        const val TEXT_SIZE = 16
        const val SMALL_SIZE = 12
        const val CHIP_TEXT = 14
        const val CHIP_HEIGHT = 34
        const val SMALL_CHIP_HEIGHT = 30
        const val CHIP_GAP = 8

        /** How much larger than usual the lines in the strip can be. */
        const val MOST_IN_STRIP = 1.25f

        /** What the undo button takes at the left end of the strip. */
        const val SIDE = 48
    }
}
