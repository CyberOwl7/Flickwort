// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import kotlin.math.floor

/**
 * What can be done with the text above the keys, in the order that it is shown.
 *
 * @param repeats whether holding it does the same again and again
 */
enum class Tool(@param:DrawableRes val icon: Int, @param:StringRes val title: Int, @param:StringRes val detail: Int, val repeats: Boolean = false) {
    SELECT(R.drawable.ic_select, R.string.tool_select, R.string.tool_select_detail),
    SELECT_ALL(R.drawable.ic_select_all, R.string.tool_select_all, R.string.tool_select_all_detail),
    CUT(R.drawable.ic_cut, R.string.tool_cut, R.string.tool_cut_detail),
    COPY(R.drawable.ic_copy, R.string.tool_copy, R.string.tool_copy_detail),
    PASTE(R.drawable.ic_paste, R.string.tool_paste, R.string.tool_paste_detail),
    TRANSLATE(R.drawable.ic_translate, R.string.translate, R.string.translate_tool_detail),
    PREVIOUS_WORD(R.drawable.ic_word_left, R.string.tool_previous_word, R.string.tool_previous_word_detail, repeats = true),
    NEXT_WORD(R.drawable.ic_word_right, R.string.tool_next_word, R.string.tool_next_word_detail, repeats = true),
    START(R.drawable.ic_text_start, R.string.tool_start, R.string.tool_start_detail),
    END(R.drawable.ic_text_end, R.string.tool_end, R.string.tool_end_detail),
}

/** Where the [tools][Tool] are. */
enum class ToolPlace(@param:StringRes val title: Int, @param:StringRes val detail: Int) {
    /** In place of the suggestions, after a tap on the arrow next to them or while text is selected. */
    STRIP(R.string.tool_place_strip, R.string.tool_place_strip_detail),

    /** Always, in a bar of their own above the suggestions. */
    BAR(R.string.tool_place_bar, R.string.tool_place_bar_detail),
    OFF(R.string.tool_place_off, R.string.tool_place_off_detail),
}

/** The row of [tools], which scrolls sideways if there is not enough room. It looks like a part of the [keyboard]. */
@SuppressLint("ViewConstructor") // only made in code
class ToolStrip(private val keyboard: KeyboardView, private val listener: Listener) : View(keyboard.context) {
    interface Listener {
        fun onTool(tool: Tool)

        /** [tool] was held. Returns whether that did something, so that letting go must not count as a tap. */
        fun onHoldTool(tool: Tool): Boolean
    }

    var tools: List<Tool> = emptyList()
        set(value) {
            if (value == field) return
            field = value
            row.reset() // what was at the finger is somewhere else now
            reader.update()
        }

    /** Those that do something now. The others are dimmed. */
    var usable: Set<Tool> = emptySet()
        set(value) {
            if (value == field) return
            field = value
            invalidate()
            reader.update()
        }

    private val rowHost = object : Panel.Host {
        override fun redraw() = postInvalidateOnAnimation()
        override fun onTouched(isHold: Boolean) = keyboard.giveFeedback(isHold)
    }
    private val row = Row()

    var holdMs by row::holdMs

    private val reader = TouchReader(this, object : TouchReader.Source {
        override fun spoken() = row.spoken()
        override fun canScroll(forward: Boolean) = row.canScroll(forward)
        override fun scroll(forward: Boolean) = row.scrollPage(forward)
    })

    init {
        ViewCompat.setAccessibilityDelegate(this, reader)
    }

    override fun dispatchHoverEvent(event: MotionEvent) = reader.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    /** The finger that is on the tools. Further ones do nothing. */
    private var finger = 0

    /** Forgets the finger. */
    fun cancel() = row.cancel()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = row.place(w.toFloat(), 0f, h.toFloat())

    override fun onDraw(canvas: Canvas) = row.draw(canvas, keyboard.painter, keyboard.palette)

    override fun computeScroll() = row.animate()

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility") // tools are not clicks on this view
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finger = event.getPointerId(0)
                row.down(event, event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> event.findPointerIndex(finger).takeIf { it >= 0 }?.let { row.move(event, event.getX(it), event.getY(it)) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == finger) row.up(finger)
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    private inner class Row : Panel<Tool>(context, rowHost, scrollsSideways = true) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val handler = Handler(Looper.getMainLooper())

        /** The tool that goes on for as long as it is held. */
        private var repeated: Tool? = null
        private val repeat = object : Runnable {
            override fun run() {
                val tool = repeated?.takeIf { it in usable } ?: return
                listener.onTool(tool)
                handler.postDelayed(this, REPEAT_MS)
            }
        }

        /** All next to each other if there is room. If not, half of one shows at the end, so that nobody misses the others. */
        private val toolWidth: Float
            get() {
                val room = width / (LEAST_WIDTH * density)
                return width / if (tools.size <= room) tools.size.toFloat() else (floor(room - 0.5f) + 0.5f).coerceAtLeast(1f)
            }
        override val listLength get() = tools.size * toolWidth

        override fun targetAt(x: Float, y: Float) = tools.getOrNull(((x + scroll) / toolWidth).toInt())?.takeIf { it in usable }

        override fun onTap(target: Tool) = listener.onTool(target)

        override fun onHold(target: Tool): Boolean {
            if (!target.repeats) return listener.onHoldTool(target)
            repeated = target
            repeat.run()
            return true
        }

        override fun onRelease() = stopRepeating()

        override fun cancel() {
            stopRepeating()
            super.cancel()
        }

        private fun stopRepeating() {
            repeated = null
            handler.removeCallbacks(repeat)
        }

        override fun spoken() = tools.mapIndexedNotNull { index, tool ->
            // holding one goes on for as long as a finger stays, so only what happens once is offered
            say(tool, context.getString(tool.title), index * toolWidth, 0f, (index + 1) * toolWidth, bottom, isEnabled = tool in usable, holds = !tool.repeats && tool in HOLDABLE)
        }

        override fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette) {
            if (width == 0f) return
            for ((index, tool) in tools.withIndex()) {
                val left = index * toolWidth - scroll
                if (left > width || left + toolWidth < 0) continue
                if (tool == pressed || tool == repeated) {
                    fill.color = palette.pressed
                    val gap = 4 * density
                    canvas.drawRoundRect(left + gap / 2, gap, left + toolWidth - gap / 2, bottom - gap, 2 * gap, 2 * gap, fill)
                }
                val color = if (tool in usable) palette.text else ColorUtils.setAlphaComponent(palette.faint, DIMMED_ALPHA)
                icons.draw(canvas, tool.icon, left + toolWidth / 2, bottom / 2, color)
            }
        }
    }

    companion object {
        // sizes in dp
        const val BAR_HEIGHT = 44
        private const val LEAST_WIDTH = 40

        /** Slow enough to stop in time, because a step is a whole word. */
        private const val REPEAT_MS = 180L
        private const val DIMMED_ALPHA = 90

        /** The tools that do something else once they are held. */
        private val HOLDABLE = setOf(Tool.COPY, Tool.PASTE)
    }
}
