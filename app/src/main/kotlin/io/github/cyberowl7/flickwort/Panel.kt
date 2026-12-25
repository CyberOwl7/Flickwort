// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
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
abstract class Panel<T : Any>(context: Context, private val host: Host, private val scrollsSideways: Boolean = false) {
    interface Host {
        fun redraw()

        /** Something was tapped or held. */
        fun onTouched(isHold: Boolean)
    }

    protected val density = context.resources.displayMetrics.density
    protected val icons = Icons(context)
    protected val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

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

    /** Whether something was held and the finger is still down. */
    private var isHeld = false

    /** How long the whole list is on the way that it scrolls. */
    protected abstract val listLength: Float
    private val furthest get() = (listLength - if (scrollsSideways) width else bottom - stripHeight).coerceAtLeast(0f)

    /** What is at [x], [y]. The strip ends at [stripHeight]. */
    protected abstract fun targetAt(x: Float, y: Float): T?

    protected abstract fun onTap(target: T)

    /** Returns whether holding [target] did something, so that letting go must not count as a tap. */
    protected open fun onHold(target: T) = false

    /** The finger that holds something has moved to [x], [y]. */
    protected open fun onDrag(x: Float, y: Float) = Unit

    /** The finger that held something was lifted. */
    protected open fun onRelease() = Unit

    /** The size has changed. */
    protected open fun onPlaced() = Unit

    abstract fun draw(canvas: Canvas, painter: KeyPainter, palette: Palette)

    fun place(width: Float, stripHeight: Float, bottom: Float) {
        this.width = width
        this.stripHeight = stripHeight
        this.bottom = bottom
        onPlaced()
        scrollTo(scroll)
    }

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
        isHeld = true
        host.onTouched(isHold = true)
        host.redraw()
    }

    fun move(event: MotionEvent, x: Float, y: Float) {
        tracker?.addMovement(event) ?: return
        if (isHeld) {
            if (hypot(x - startX, y - startY) > slop) onDrag(x, y)
            return
        }
        val now = if (scrollsSideways) x else y
        if (!isScrolling && startY > stripHeight && abs(now - if (scrollsSideways) startX else startY) > slop) {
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
        if (isHeld) {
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
        isHeld = false
        tracker?.recycle()
        tracker = null
        host.redraw()
    }

    private fun release() {
        handler.removeCallbacks(hold)
        pressed = null
    }

    protected companion object {
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
