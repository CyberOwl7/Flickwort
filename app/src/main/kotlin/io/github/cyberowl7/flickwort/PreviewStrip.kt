// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.Speech

/** Shows what becomes of the text, above everything else of the [keyboard]: what to choose from, and below that the result. */
@SuppressLint("ViewConstructor") // only made in code
class PreviewStrip(private val keyboard: KeyboardView, private val listener: Listener) : View(keyboard.context) {
    interface Listener {
        fun onPreviewInto(choice: PreviewChoice)

        /** Puts the result into the text field. */
        fun onUsePreview()

        /** Tapped what is there instead of a result. */
        fun onPreviewMessage()

        /** The user wants more languages. */
        fun onPreviewSettings()

        fun onClosePreview()
    }

    /**
     * @param languages what to choose from, as ISO 639 codes
     * @param text the result, or null if there is only a [message]
     * @param isOld whether the text has changed since
     * @param online the service that the text has gone to, or null
     */
    data class Content(
        val choice: PreviewChoice,
        val languages: List<String>,
        val text: String?,
        val message: String,
        val isOld: Boolean,
        val online: String?,
    )

    sealed interface Target {
        data class Into(val code: String) : Target
        data class Talk(val speech: Speech) : Target
        data object More : Target
        data object Close : Target
        data object Use : Target
        data object Message : Target
    }

    private val density = resources.displayMetrics.density
    private val rowHost = object : Panel.Host {
        override fun redraw() = postInvalidateOnAnimation()
        override fun onTouched(isHold: Boolean) = keyboard.giveFeedback(isHold)
    }
    private val choices = Choices()
    private val result = Result()
    private val names = HashMap<String, String>()
    private var content: Content? = null

    /** Whether there is only room for the result. */
    var isLow = false
        set(value) {
            if (value == field) return
            field = value
            requestLayout()
        }

    private val choicesHeight get() = if (isLow) 0f else CHOICES_HEIGHT * density * iconScale(keyboard.textScale)

    /** The row that the finger is on. */
    private var touched: Panel<Target>? = null

    private val reader = TouchReader(this, object : TouchReader.Source {
        override fun spoken() = (if (isLow) emptyList() else choices.spoken()) + result.spoken().onEach { it.place.offset(0f, choicesHeight) }
        override fun canScroll(forward: Boolean) = choices.canScroll(forward)
        override fun scroll(forward: Boolean) = choices.scrollPage(forward)
    })

    init {
        ViewCompat.setAccessibilityDelegate(this, reader)
    }

    override fun dispatchHoverEvent(event: MotionEvent) = reader.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    fun show(content: Content) {
        val old = this.content
        if (content == old) return
        this.content = content
        if (content.languages != old?.languages || content.choice != old.choice) choices.update()
        result.update()
        reader.update()
        invalidate()
    }

    /** Forgets the finger and the text. */
    fun clear() {
        choices.cancel()
        result.reset()
        content = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val scale = keyboard.textScale
        choices.place(width.toFloat(), 0f, choicesHeight, scale)
        result.place(width.toFloat(), 0f, 0f, scale) // it says how high it wants to be once it knows its width
        result.place(width.toFloat(), 0f, result.wantedHeight, scale)
        setMeasuredDimension(width, (choicesHeight + result.wantedHeight).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (!isLow) choices.draw(canvas, keyboard.painter, keyboard.palette)
        canvas.save()
        canvas.translate(0f, choicesHeight)
        result.draw(canvas, keyboard.painter, keyboard.palette)
        canvas.restore()
    }

    override fun computeScroll() {
        choices.animate()
        result.animate()
    }

    override fun onDetachedFromWindow() {
        choices.cancel()
        result.cancel()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility") // what is drawn here are not clicks on this view
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touched = if (event.y < choicesHeight) choices else result
        val row = touched ?: return true
        val y = event.y - if (row == result) choicesHeight else 0f
        // further fingers do nothing
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> row.down(event, event.x, y)
            MotionEvent.ACTION_MOVE -> row.move(event, event.x, y)
            MotionEvent.ACTION_UP -> row.up(event.getPointerId(0))
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> row.cancel()
        }
        return true
    }

    private fun onTap(target: Target) {
        val choice = content?.choice ?: return
        when (target) {
            is Target.Into -> listener.onPreviewInto(PreviewChoice(target.code))
            is Target.Talk -> listener.onPreviewInto(choice.toggle(target.speech))
            Target.More -> listener.onPreviewSettings()
            Target.Close -> listener.onClosePreview()
            Target.Use -> listener.onUsePreview()
            Target.Message -> listener.onPreviewMessage()
        }
    }

    /** The languages and the ways of talking, which scroll sideways, and a button to close all of this. */
    private inner class Choices : Panel<Target>(context, rowHost, scrollsSideways = true) {
        private inner class Chip(val target: Target, val name: String, val left: Float, val right: Float)

        private var chips: List<Chip> = emptyList()
        private val closeLeft get() = width - CLOSE_WIDTH * density
        private val gap = 6 * density
        override val listLength get() = (chips.lastOrNull()?.right ?: 0f) + gap + width - closeLeft

        override fun onPlaced() = placeChips()

        fun update() {
            cancel() // the finger could be on something else now
            placeChips()
            // the chosen ones can be anywhere in the row
            val chosen = chips.filter { isOn(it.target) }.ifEmpty { return }
            if (chosen.last().right - scroll > closeLeft) scrollTo(chosen.last().right - closeLeft + gap)
            if (chosen.first().left < scroll) scrollTo(chosen.first().left - gap)
        }

        private fun isOn(target: Target) = when (target) {
            is Target.Into -> content?.choice?.language == target.code
            is Target.Talk -> target.speech in content?.choice?.speeches.orEmpty()
            else -> false
        }

        private fun placeChips() {
            val content = content ?: return
            label.typeface = MEDIUM
            label.textSize = CHIP_TEXT * textUnit
            var left = 0f
            val languages = content.languages.map { Target.Into(it) to names.getOrPut(it) { languageName(context, it) } }
            // those that can be mixed are next to each other
            val speeches = Language.entries.filter { it.speech?.parts?.isEmpty() == true }.map { Target.Talk(it.speech!!) to it.ownName }
            val targets = speeches + languages.ifEmpty { listOf(Target.More to context.getString(R.string.translate)) }
            chips = targets.map { (target, name) ->
                left += gap
                Chip(target, name, left, left + label.measureText(name) + 24 * density).also { left = it.right }
            }
        }

        override fun targetAt(x: Float, y: Float): Target? {
            if (x >= closeLeft) return Target.Close
            return chips.find { x + scroll >= it.left - gap / 2 && x + scroll < it.right + gap / 2 }?.target
        }

        override fun onTap(target: Target) = this@PreviewStrip.onTap(target)

        override fun spoken() = chips.mapNotNull { chip ->
            say(chip.target, chip.name, chip.left, 0f, chip.right, bottom, isSelected = isOn(chip.target))?.takeIf { it.place.left < closeLeft }
        } + listOfNotNull(say(Target.Close, context.getString(R.string.preview_close), closeLeft, 0f, width, bottom, isInList = false))

        override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
            canvas.save()
            canvas.clipRect(0f, 0f, closeLeft, bottom)
            canvas.translate(-scroll, 0f)
            val radius = CHIP_HEIGHT * density * iconScale(textScale) / 2
            label.typeface = MEDIUM
            label.textSize = CHIP_TEXT * textUnit
            for (chip in chips) {
                val isOn = isOn(chip.target) || pressed == chip.target
                fillPaint.color = if (isOn) palette.accent else palette.pressed
                canvas.drawRoundRect(chip.left, bottom / 2 - radius, chip.right, bottom / 2 + radius, radius, radius, fillPaint)
                label.color = if (isOn) palette.onAccent else palette.text
                canvas.drawCentered(chip.name, (chip.left + chip.right) / 2, bottom / 2, label)
            }
            canvas.restore()
            if (pressed == Target.Close) drawPressed(canvas, palette, closeLeft, 2 * density, width - 2 * density, bottom - 2 * density)
            icons.draw(canvas, R.drawable.ic_remove, (closeLeft + width) / 2, bottom / 2, palette.faint)
        }
    }

    /** What the text becomes, with a button that puts it there. A tap on the text does the same. */
    private inner class Result : Panel<Target>(context, rowHost) {
        private var line: StaticLayout? = null
        private val card = RectF()
        private val button = RectF()
        private val margin = 4 * density
        private val inset = 10 * density

        /** So that the keys don't go up and down with every word. */
        private var mostLines = 1

        private val closeWidth get() = if (isLow) CLOSE_WIDTH * density else 0f
        private val useLabel = context.getString(R.string.preview_use)

        /** Who else has seen the text comes first. */
        private val captionHeight get() = if (content?.text != null && content?.online != null) 15 * textUnit else 0f

        val wantedHeight: Float
            get() {
                val line = line ?: return LEAST_HEIGHT * density
                val shown = minOf(mostLines, line.lineCount)
                val lineHeight = line.height.toFloat() / line.lineCount
                return (line.getLineBottom(shown - 1) + (mostLines - shown) * lineHeight + captionHeight + 2 * inset + 2 * margin)
                    .coerceAtLeast(LEAST_HEIGHT * density)
            }

        override val listLength get() = (line?.height ?: 0) + captionHeight + 2 * inset + 2 * margin

        override fun onPlaced() = makeLine()

        fun update() {
            val oldHeight = wantedHeight
            if (content?.text == null) mostLines = 1
            makeLine()
            if (wantedHeight != oldHeight) requestLayout()
            scrollTo(Float.MAX_VALUE) // where the user types
        }

        override fun reset() {
            mostLines = 1
            line = null
            super.reset()
        }

        private fun makeLine() {
            val content = content ?: return
            if (width == 0f) return
            label.typeface = MEDIUM
            label.textSize = CHIP_TEXT * textUnit
            val buttonWidth = if (content.text == null) 0f else label.measureText(useLabel) + 28 * density
            button.set(width - margin - closeWidth - buttonWidth - 6 * density, 0f, width - margin - closeWidth - 6 * density, 0f)
            label.typeface = null
            label.textSize = (if (content.text == null) MESSAGE_SIZE else TEXT_SIZE) * textUnit
            val shown = content.text?.trim() ?: content.message
            val room = (if (content.text == null) width - margin - closeWidth - inset else button.left - inset / 2) - margin - inset
            val made = StaticLayout.Builder.obtain(shown, 0, shown.length, label, room.toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .build()
            line = made
            mostLines = maxOf(mostLines, made.lineCount).coerceAtMost(if (isLow) 1 else MOST_LINES)
            card.set(margin, margin, width - margin - closeWidth, bottom - margin)
        }

        override fun targetAt(x: Float, y: Float): Target? = when {
            x > card.right -> Target.Close.takeIf { isLow }
            content?.text != null -> Target.Use
            else -> Target.Message
        }

        override fun onTap(target: Target) = this@PreviewStrip.onTap(target)

        override fun spoken(): List<Spoken> {
            val content = content ?: return emptyList()
            val (target, text) = if (content.text == null) Target.Message to content.message else Target.Use to "$useLabel: ${content.text}"
            val close = if (isLow) say(Target.Close, context.getString(R.string.preview_close), card.right, 0f, width, bottom, isInList = false) else null
            return listOfNotNull(say(target, text, card.left, card.top, card.right, card.bottom, isInList = false), close)
        }

        override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
            val content = content ?: return
            val line = line ?: return
            val offset = painter.drawKey(canvas, RectF(card), KeyKind.LETTER, pressed == Target.Use, density)
            canvas.save()
            canvas.clipRect(card.left, card.top + inset - density, card.right, card.bottom - inset + density)
            label.textAlign = Paint.Align.LEFT // the layout does the rest
            // a short text is in the middle, next to its button
            val free = (bottom - listLength).coerceAtLeast(0f)
            canvas.translate(margin + inset, margin + inset + offset + free / 2 - scroll)
            label.typeface = null
            if (captionHeight > 0) {
                label.textSize = CAPTION_SIZE * textUnit
                label.color = palette.faint
                canvas.drawText(content.online.orEmpty(), 0f, -label.ascent() - 2 * density, label)
                canvas.translate(0f, captionHeight)
            }
            label.textSize = (if (content.text == null) MESSAGE_SIZE else TEXT_SIZE) * textUnit
            label.color = if (content.text == null || content.isOld) palette.faint else palette.text
            line.draw(canvas)
            label.textAlign = Paint.Align.CENTER
            canvas.restore()
            if (content.text != null) drawButton(canvas, palette, offset)
            if (isLow) icons.draw(canvas, R.drawable.ic_remove, width - closeWidth / 2, bottom / 2, palette.faint)
        }

        private fun drawButton(canvas: Canvas, palette: Palette, offset: Float) {
            val radius = CHIP_HEIGHT * density * iconScale(textScale) / 2
            val y = card.centerY() + offset
            fillPaint.color = palette.accent
            canvas.drawRoundRect(button.left, y - radius, button.right, y + radius, radius, radius, fillPaint)
            label.typeface = MEDIUM
            label.textSize = CHIP_TEXT * textUnit
            label.color = palette.onAccent
            canvas.drawCentered(useLabel, button.centerX(), y, label)
        }
    }

    private companion object {
        // sizes in dp
        const val CHOICES_HEIGHT = 40
        const val CHIP_HEIGHT = 30
        const val CHIP_TEXT = 14
        const val CLOSE_WIDTH = 44
        const val LEAST_HEIGHT = 48
        const val TEXT_SIZE = 16
        const val MESSAGE_SIZE = 14
        const val CAPTION_SIZE = 11

        /** Longer texts scroll. */
        const val MOST_LINES = 3
    }
}
