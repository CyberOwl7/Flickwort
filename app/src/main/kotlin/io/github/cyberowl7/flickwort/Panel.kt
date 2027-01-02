// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.hypot

/**
 * What [KeyboardView] shows in place of the suggestions and all but the last row of keys: a strip at the top, and
 * below it a list that scrolls.
 *
 * @param T what can be tapped
 * @param scrollsSideways whether the list is a row instead
 */
abstract class Panel<T : Any>(private val context: Context, private val host: Host, private val scrollsSideways: Boolean = false) {
    interface Host {
        fun redraw()

        /** Something was tapped or held. */
        fun onTouched(isHold: Boolean)
    }

    protected val density = context.resources.displayMetrics.density
    protected val icons = Icons(context)
    protected val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    protected val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** What a text size of 1 is in pixels. More than [density] if the user wants larger text. */
    protected var textUnit = density
        private set

    /** How much larger than usual text is. */
    protected val textScale get() = textUnit / density

    protected var width = 0f
        private set
    protected var stripHeight = 0f
        private set
    protected var bottom = 0f
        private set

    /** How far down or to the right the list is scrolled. */
    protected var scroll = 0f
        private set

    /** What a finger is on, if lifting it does something. */
    protected var pressed: T? = null
        private set

    var holdMs = HoldTime.NORMAL.ms

    private val handler = Handler(Looper.getMainLooper())
    private val hold = Runnable { onHoldTime() }
    private val scroller = OverScroller(context)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val leastFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val mostFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private var tracker: VelocityTracker? = null
    private var startX = 0f
    private var startY = 0f

    /** Where the finger was on the way that the list scrolls. */
    private var last = 0f
    private var isScrolling = false

    /** What was held, as long as the finger is still down. */
    protected var held: T? = null
        private set

    /** What [repeat] does again and again. */
    private var repeated: Runnable? = null

    /** How long the whole list is on the way that it scrolls. */
    protected abstract val listLength: Float
    private val furthest get() = (listLength - if (scrollsSideways) width else bottom - stripHeight).coerceAtLeast(0f)

    /** Whether a finger can move the list. If not, one that slips a little still taps. */
    protected open val scrolls get() = true

    /** What is at [x], [y]. The strip ends at [stripHeight]. */
    protected abstract fun targetAt(x: Float, y: Float): T?

    protected abstract fun onTap(target: T)

    /** Returns whether holding [target] did something, so that letting go must not count as a tap. */
    protected open fun onHold(target: T) = false

    /** Does [step] now and every [intervalMs] while the finger stays down, until that returns false. For use in [onHold]. */
    protected fun repeat(intervalMs: Long, step: () -> Boolean) {
        val next = object : Runnable {
            override fun run() {
                if (step() && repeated === this) handler.postDelayed(this, intervalMs)
            }
        }
        repeated = next
        next.run()
    }

    /** The finger that holds something has moved to [x], [y]. */
    protected open fun onDrag(x: Float, y: Float) = Unit

    /** The finger that held something was lifted. */
    protected open fun onRelease() = Unit

    /** The size has changed. */
    protected open fun onPlaced() = Unit

    abstract fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette)

    fun place(width: Float, stripHeight: Float, bottom: Float, textScale: Float = 1f) {
        textUnit = density * textScale
        icons.scale = iconScale(textScale)
        this.width = width
        this.stripHeight = stripHeight
        this.bottom = bottom
        onPlaced()
        scrollTo(scroll)
    }

    // for people who don't see it

    /** What screen readers find here, made with [say]. Only what is on the screen. */
    open fun spoken(): List<Spoken> = emptyList()

    /**
     * Describes what is at a place, or returns null if that is scrolled away.
     *
     * @param isInList whether the place is in the list and not on the screen
     * @param holds whether [target] can be held
     */
    protected fun say(
        target: T, text: String, left: Float, top: Float, right: Float, bottom: Float,
        isInList: Boolean = true, isKey: Boolean = false, isEnabled: Boolean = true, isSelected: Boolean = false, holds: Boolean = false,
    ): Spoken? {
        val place = RectF(left, top, right, bottom)
        if (isInList) {
            if (scrollsSideways) place.offset(-scroll, 0f) else place.offset(0f, stripHeight - scroll)
            if (!place.intersect(0f, stripHeight, width, this.bottom)) return null
        }
        return Spoken(target, place, text, isKey, isEnabled, isSelected, onHold = if (holds) ({ hold(target) }) else null) {
            host.onTouched(isHold = false)
            onTap(target)
            host.redraw()
        }
    }

    private fun hold(target: T) {
        if (!onHold(target)) return
        cancel() // there is no finger that could go on
        host.onTouched(isHold = true)
    }

    /** Describes the right end of the strip, see [drawStrip]. */
    protected fun sayAction(target: T, action: String) = say(target, action, width - actionWidth(action), 0f, width, stripHeight, isInList = false)

    /** Describes what [drawMessage] says. */
    protected fun sayMessage(message: Int) = Spoken("message", RectF(0f, stripHeight, width, bottom), context.getString(message)) {}

    fun canScroll(forward: Boolean) = if (forward) scroll < furthest else scroll > 0

    /** Scrolls as far as is on the screen, but for a little that stays. */
    fun scrollPage(forward: Boolean) {
        scroller.forceFinished(true)
        val page = (if (scrollsSideways) width else bottom - stripHeight) * 0.8f
        scrollTo(scroll + if (forward) page else -page)
    }

    protected fun redraw() = host.redraw()

    protected fun scrollTo(position: Float) {
        scroll = position.coerceIn(0f, furthest)
        host.redraw()
    }

    /** Goes back to the top, for the next time the panel is opened. */
    open fun reset() {
        cancel()
        scroller.forceFinished(true)
        scrollTo(0f)
    }

    /** Goes on with a scroll that a finger gave a push. */
    fun animate() {
        if (scroller.computeScrollOffset()) scrollTo((if (scrollsSideways) scroller.currX else scroller.currY).toFloat())
    }

    fun down(event: MotionEvent, x: Float, y: Float) {
        cancel()
        val wasMoving = !scroller.isFinished
        scroller.forceFinished(true)
        tracker = VelocityTracker.obtain().apply { addMovement(event) }
        startX = x
        startY = y
        last = if (scrollsSideways) x else y
        // a tap on a moving list only stops it
        pressed = if (wasMoving && y > stripHeight) null else targetAt(x, y)
        if (pressed != null) handler.postDelayed(hold, holdMs)
        host.redraw()
    }

    private fun onHoldTime() {
        val target = pressed ?: return
        if (!onHold(target)) return
        pressed = null
        if (tracker != null) held = target // it can have closed the panel
        host.onTouched(isHold = true)
        host.redraw()
    }

    fun move(event: MotionEvent, x: Float, y: Float) {
        tracker?.addMovement(event) ?: return
        if (held != null) {
            if (hypot(x - startX, y - startY) > slop) onDrag(x, y)
            return
        }
        val now = if (scrollsSideways) x else y
        if (scrolls && !isScrolling && startY > stripHeight && abs(now - if (scrollsSideways) startX else startY) > slop) {
            isScrolling = true
            release()
            last = now
        }
        if (isScrolling) {
            scrollTo(scroll + last - now)
            last = now
        } else if (pressed != null && targetAt(x, y) != pressed) {
            release()
            host.redraw()
        }
    }

    /** The finger [pointer] was lifted, or another one has come down. */
    fun up(pointer: Int) {
        val tracker = tracker ?: return
        val target = pressed
        release()
        if (held != null) {
            onRelease()
        } else if (isScrolling) {
            tracker.computeCurrentVelocity(1000, mostFling)
            val speed = -if (scrollsSideways) tracker.getXVelocity(pointer) else tracker.getYVelocity(pointer)
            if (abs(speed) <= leastFling) return cancel()
            if (scrollsSideways) {
                scroller.fling(scroll.toInt(), 0, speed.toInt(), 0, 0, furthest.toInt(), 0, 0)
            } else {
                scroller.fling(0, scroll.toInt(), 0, speed.toInt(), 0, 0, 0, furthest.toInt())
            }
        } else if (target != null) {
            host.onTouched(isHold = false)
            onTap(target)
        }
        cancel()
    }

    /** Forgets the finger. */
    open fun cancel() {
        release()
        isScrolling = false
        held = null
        repeated?.let(handler::removeCallbacks)
        repeated = null
        tracker?.recycle()
        tracker = null
        host.redraw()
    }

    private fun release() {
        handler.removeCallbacks(hold)
        pressed = null
    }

    protected fun drawPressed(canvas: Canvas, palette: Palette, left: Float, top: Float, right: Float, bottom: Float) {
        fillPaint.color = palette.pressed
        canvas.drawRoundRect(left, top, right, bottom, 8 * density, 8 * density, fillPaint)
    }

    /** How much of the right end of the strip belongs to what can be done there, see [drawStrip]. */
    protected fun actionWidth(action: String): Float {
        label.textSize = 15 * textUnit
        label.typeface = MEDIUM
        return label.measureText(action) + 32 * density
    }

    /** @param action what a tap at the right end does, or null */
    protected fun drawStrip(canvas: Canvas, palette: Palette, title: String, action: String?, isPressed: Boolean) {
        label.textSize = 15 * textUnit
        label.typeface = MEDIUM
        label.color = palette.text
        canvas.drawCentered(title, width / 2, stripHeight / 2, label)
        if (action == null) return
        val actionWidth = actionWidth(action)
        if (isPressed) drawPressed(canvas, palette, width - actionWidth, 4 * density, width - 4 * density, stripHeight - 4 * density)
        label.color = palette.accentText
        canvas.drawCentered(action, width - actionWidth / 2, stripHeight / 2, label)
    }

    /** Says why the list is empty, with a text of the app or 0 for nothing. */
    protected fun drawMessage(canvas: Canvas, palette: Palette, message: Int) {
        if (message == 0) return
        label.textSize = 15 * textUnit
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

    protected companion object {
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
