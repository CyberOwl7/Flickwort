// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.Key
import io.github.cyberowl7.flickwort.typing.KeyAction
import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.PathPoint
import io.github.cyberowl7.flickwort.typing.Shift
import io.github.cyberowl7.flickwort.typing.Slides
import io.github.cyberowl7.flickwort.typing.Stroke
import io.github.cyberowl7.flickwort.typing.toCapital
import kotlin.math.abs
import kotlin.math.min

/** Draws the keyboard and the suggestions above it, and turns touches into key presses. */
@SuppressLint("ViewConstructor") // only made in code
class KeyboardView(context: Context, private val listener: Listener) : View(context) {
    interface Listener {
        /** [key] was tapped at [x], [y], measured from the top left of the keys. */
        fun onTap(key: Key, x: Float, y: Float, timeMs: Long)

        /** [key] was held. Returns whether that did something, so that letting go must not count as a tap. */
        fun onHold(key: Key): Boolean

        fun onPick(suggestion: String)

        /** The undo button was tapped, or is still being held. */
        fun onUndo()

        /** The number of mistakes was tapped. */
        fun onReview()

        /** A finger glided along [path], measured from the top left of the keys. */
        fun onGlide(path: List<PathPoint>) = Unit

        /** A finger starts to slide sideways from [key], the space bar or backspace. Returns false if it can't. */
        fun onSlideStart(key: Key): Boolean = false

        /** The slide is now [steps] characters to the right or words to the left, which is a [change] since the last call. */
        fun onSlide(key: Key, steps: Int, change: Int) = Unit

        fun onSlideEnd(key: Key, isCancelled: Boolean) = Unit

        /** The keys were placed for the first time, or have moved. */
        fun onLayout(layout: KeyboardLayout)
    }

    private val density = resources.displayMetrics.density
    private val stripHeight = STRIP_HEIGHT * density
    private var bottomInset = 0
    private var layout: KeyboardLayout? = null

    var palette = KeyboardTheme.SAPLING.light
        private set
    private var look = Look()
    private var painter = KeyPainter(palette, look.shape)

    var suggestions: List<String> = emptyList()
        set(value) = change(field, value) { field = it }

    /** Whether the first suggestion will replace the word. The second one is then what was typed. */
    var showsCorrection = false
        set(value) = change(field, value) { field = it }

    /** Whether there is an undo button next to the suggestions. */
    var hasUndo = true
        set(value) = change(field, value) { field = it }

    /** Whether there is something to undo. If not, the button is dimmed. */
    var canUndo = false
        set(value) = change(field, value) { field = it }

    /** How many mistakes are in the text. The number is only shown if there are any. */
    var mistakes = 0
        set(value) = change(field, value) { field = it }
    var shift = Shift.State.OFF
        set(value) = change(field, value) { field = it }
    var enterIcon = R.drawable.ic_enter
        set(value) = change(field, value) { field = it }
    var vibrates = true
    var clicks = false
    var holdTime = HoldTime.NORMAL
    var gestures = Gestures()

    /** Whether what is typed must stay secret, so that no large copy of the pressed letter may be shown. */
    var hidesPresses = false
    var page = Page.LETTERS
        private set
    private var leftOfSpace = ','
    private var language = Language.ENGLISH
    private var hasLanguageKey = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bounds = RectF()
    private val icons = HashMap<Int, Drawable>()

    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val presses = LinkedHashMap<Int, Press>()

    /** A finger on the keyboard. */
    private class Press(
        var key: Key?,
        val suggestion: Int,
        val isUndo: Boolean,
        val isReview: Boolean,
        var x: Float,
        var y: Float,
        val stroke: Stroke?,
    ) {
        val startX = x
        val startY = y

        /** What the finger is about to do if it moved on from a letter. */
        var kind = Stroke.Kind.TAP

        /** How far it slid from the space bar or backspace, or null if it does not slide. */
        var slid: Int? = null

        /** The press already did what it does, so letting go does nothing. */
        var isUsed = false
        var timer: Runnable? = null
    }

    init {
        contentDescription = resources.getString(R.string.keyboard)
        isHapticFeedbackEnabled = true
    }

    private inline fun <T> change(old: T, new: T, set: (T) -> Unit) {
        set(new)
        if (old != new) invalidate()
    }

    fun setLook(look: Look, isDark: Boolean) {
        val palette = look.theme.palette(context, isDark)
        if (look == this.look && palette == this.palette) return
        if (look.rowHeight != this.look.rowHeight) requestLayout()
        this.look = look
        this.palette = palette
        painter = KeyPainter(palette, look.shape)
        invalidate()
    }

    fun show(page: Page, leftOfSpace: Char = this.leftOfSpace) {
        if (page == this.page && leftOfSpace == this.leftOfSpace) return
        this.page = page
        this.leftOfSpace = leftOfSpace
        placeKeys()
    }

    /** Shows the letters of [language], and a key to leave it if the user [switches] between languages. */
    fun setLanguage(language: Language, switches: Boolean) {
        if (language == this.language && switches == hasLanguageKey) return
        this.language = language
        hasLanguageKey = switches
        placeKeys()
    }

    /** Leaves room for the navigation bar below the keys. */
    fun setBottomInset(inset: Int) {
        if (inset == bottomInset) return
        bottomInset = inset
        requestLayout()
        // Android can tell this while it is laying out the window, which then keeps its old size until the next time
        post(::requestLayout)
    }

    /** Forgets all fingers, for example because the keyboard was closed. */
    fun cancelPresses() {
        val cancelled = presses.values.toList()
        presses.clear()
        for (press in cancelled) {
            stopTimer(press)
            val key = press.key
            if (press.slid != null && key != null) listener.onSlideEnd(key, isCancelled = true)
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val rowHeight = look.rowHeight * density * if (isLandscape) LANDSCAPE_SCALE else 1f
        val height = stripHeight + rowHeight * KeyboardLayout.ROWS + BOTTOM_PADDING * density + bottomInset
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = placeKeys()

    private fun placeKeys() {
        cancelPresses()
        val height = height - stripHeight - BOTTOM_PADDING * density - bottomInset
        if (width == 0 || height <= 0) return
        layout = KeyboardLayout(page, width.toFloat(), height, leftOfSpace, language, hasLanguageKey)
            .also(listener::onLayout)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        cancelPresses()
        super.onDetachedFromWindow()
    }

    // touch

    @SuppressLint("ClickableViewAccessibility") // keys are not clicks on this view
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                // when typing fast, the next finger lands before the last one lifts
                // (a copy, because finishing a press can change the page, which forgets all presses)
                presses.values.toList().forEach { finish(it, event.eventTime) }
                press(event.getPointerId(index), event.getX(index), event.getY(index), event.eventTime)
            }
            MotionEvent.ACTION_MOVE -> for (index in 0 until event.pointerCount) {
                val press = presses[event.getPointerId(index)] ?: continue
                press.stroke?.takeIf { !press.isUsed }?.let { stroke ->
                    // Android delivers several places at once
                    for (past in 0 until event.historySize) {
                        val y = event.getHistoricalY(index, past) - stripHeight
                        stroke.moveTo(PathPoint(event.getHistoricalX(index, past), y, event.getHistoricalEventTime(past)))
                    }
                }
                move(press, event.getX(index), event.getY(index), event.eventTime)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                presses.remove(event.getPointerId(index))?.let {
                    move(it, event.getX(index), event.getY(index), event.eventTime)
                    finish(it, event.eventTime)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> cancelPresses()
        }
        return true
    }

    private fun press(pointer: Int, x: Float, y: Float, timeMs: Long) {
        val layout = layout ?: return
        val isOnStrip = y < stripHeight
        val key = if (isOnStrip) null else layout.keyAt(x, y - stripHeight)
        val stroke = key?.takeIf { it.letter != null }
            ?.let { Stroke(layout, it, gestures, PathPoint(x, y - stripHeight, timeMs)) }
        val isUndo = isOnStrip && canUndo && x < undoWidth
        val isReview = isOnStrip && x >= width - reviewWidth
        val press = Press(key, if (isOnStrip) suggestionAt(x) else -1, isUndo, isReview, x, y - stripHeight, stroke)
        presses[pointer] = press
        val doesSomething = key != null || press.suggestion >= 0 || isUndo || isReview
        if (vibrates && doesSomething) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (clicks && doesSomething) audio.playSoundEffect(soundOf(key), SYSTEM_VOLUME)
        if (isUndo) startTimer(press, REPEAT_DELAY_MS) { repeatUndo(press) }
        when (key?.action) {
            null -> Unit
            KeyAction.Shift -> use(press, timeMs)
            KeyAction.Backspace -> {
                // the finger may be about to slide, and that must not delete a letter first
                if (!gestures.deletesWords) use(press, timeMs)
                startTimer(press, REPEAT_DELAY_MS) { repeat(press) }
            }
            else -> startTimer(press, holdTime.ms) {
                if (press.key?.let(listener::onHold) == true) {
                    press.isUsed = true
                    if (vibrates) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    invalidate()
                }
            }
        }
        invalidate()
    }

    private fun soundOf(key: Key?) = when (key?.action) {
        KeyAction.Backspace -> AudioManager.FX_KEYPRESS_DELETE
        KeyAction.Space -> AudioManager.FX_KEYPRESS_SPACEBAR
        KeyAction.Enter -> AudioManager.FX_KEYPRESS_RETURN
        else -> AudioManager.FX_KEYPRESS_STANDARD
    }

    private fun repeat(press: Press) {
        val key = press.key ?: return
        press.isUsed = true
        listener.onTap(key, press.x, press.y, 0)
        startTimer(press, REPEAT_MS) { repeat(press) }
    }

    private fun repeatUndo(press: Press) {
        press.isUsed = true
        if (!canUndo) return
        listener.onUndo()
        if (vibrates) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        startTimer(press, UNDO_REPEAT_MS) { repeatUndo(press) }
    }

    private fun move(press: Press, x: Float, y: Float, timeMs: Long) {
        val old = press.key ?: return
        if (press.isUsed) return
        if (press.slid != null || startsSlide(press, old, x, y - stripHeight)) return slide(press, old, x)
        if (press.stroke != null) {
            press.stroke.moveTo(PathPoint(x, y - stripHeight, timeMs))
            press.kind = press.stroke.kindAt(timeMs)
            if (press.kind != Stroke.Kind.TAP) {
                stopTimer(press)
                return invalidate()
            }
        }
        val slack = SLIDE_SLACK * density
        val stays = x > old.left - slack && x < old.right + slack &&
            y - stripHeight > old.top - slack && y - stripHeight < old.bottom + slack
        if (stays) return // keep the point that was hit first, because it says most about what was meant
        val key = layout?.keyAt(x, y - stripHeight) ?: return
        if (key == old || key.action == KeyAction.Shift || key.action == KeyAction.Backspace) return
        press.key = key
        press.x = x
        press.y = y - stripHeight
        stopTimer(press)
        invalidate()
    }

    private fun startsSlide(press: Press, key: Key, x: Float, y: Float): Boolean {
        val right = (x - press.startX) / density
        val starts = when (key.action) {
            KeyAction.Space -> gestures.movesCursor && abs(right) >= Slides.CURSOR_START
            KeyAction.Backspace -> gestures.deletesWords && -right >= Slides.DELETE_START
            else -> false
        }
        if (!starts || abs(right) * density < abs(y - press.startY)) return false
        stopTimer(press)
        if (!listener.onSlideStart(key)) return false
        press.slid = 0
        return true
    }

    private fun slide(press: Press, key: Key, x: Float) {
        val right = (x - press.startX) / density
        val steps = if (key.action == KeyAction.Space) Slides.characters(right) else Slides.words(-right)
        val change = steps - (press.slid ?: 0)
        if (change == 0) return
        press.slid = steps
        listener.onSlide(key, steps, change)
        if (vibrates) performHapticFeedback(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
    }

    private fun finish(press: Press, timeMs: Long) {
        stopTimer(press)
        if (press.isUsed) return
        val key = press.key
        val stroke = press.stroke
        val kind = stroke?.kindAt(timeMs)
        if (key != null && press.slid != null) {
            press.isUsed = true
            listener.onSlideEnd(key, isCancelled = false)
        } else if (key != null && stroke != null && kind == Stroke.Kind.GLIDE) {
            press.isUsed = true
            listener.onGlide(stroke.path)
        } else if (key != null && kind == Stroke.Kind.FLICK) {
            press.isUsed = true
            listener.onHold(key)
        } else if (key != null) {
            use(press, timeMs)
        } else {
            press.isUsed = true
            when {
                press.isUndo -> listener.onUndo()
                press.isReview -> listener.onReview()
                else -> suggestions.getOrNull(press.suggestion)?.let(listener::onPick)
            }
        }
    }

    private fun use(press: Press, timeMs: Long) {
        press.isUsed = true
        press.key?.let { listener.onTap(it, press.x, press.y, timeMs) }
    }

    private fun startTimer(press: Press, delayMs: Long, action: () -> Unit) {
        val timer = Runnable(action)
        press.timer = timer
        handler.postDelayed(timer, delayMs)
    }

    private fun stopTimer(press: Press) {
        press.timer?.let(handler::removeCallbacks)
        press.timer = null
    }

    // The best suggestion is in the middle, where it is easiest to reach. Undo is at the left end, and mistakes are at the right.

    private val undoWidth get() = if (hasUndo) UNDO_WIDTH * density else 0f
    private val reviewWidth get() = if (mistakes > 0) REVIEW_WIDTH * density else 0f
    private val slotWidth get() = (width - undoWidth - reviewWidth) / STRIP_ORDER.size

    private fun suggestionAt(x: Float): Int {
        if (x < undoWidth || x >= width - reviewWidth) return -1
        val slot = ((x - undoWidth) / slotWidth).toInt().coerceIn(STRIP_ORDER.indices)
        return STRIP_ORDER[slot].takeIf { it < suggestions.size } ?: -1
    }

    // drawing

    override fun onDraw(canvas: Canvas) {
        painter.drawBackground(canvas, width.toFloat(), height.toFloat())
        if (hasUndo) drawUndo(canvas)
        if (mistakes > 0) drawMistakes(canvas)
        drawSuggestions(canvas)
        val layout = layout ?: return
        val pressed = presses.values.filter { it.kind != Stroke.Kind.GLIDE }.mapNotNull { it.key }
        for (key in layout.keys) drawKey(canvas, layout, key, key in pressed)
        if (look.showsPopups && !hidesPresses) {
            presses.values.lastOrNull { !it.isUsed && it.kind != Stroke.Kind.GLIDE }?.let { drawPopup(canvas, layout, it) }
        }
        for (press in presses.values) {
            if (press.kind == Stroke.Kind.GLIDE && !press.isUsed) press.stroke?.let { drawTrail(canvas, it.path) }
        }
    }

    private fun drawUndo(canvas: Canvas) {
        if (presses.values.any { it.isUndo }) drawPressed(canvas, 0f, undoWidth)
        val color = if (canUndo) palette.faint else ColorUtils.setAlphaComponent(palette.faint, DIMMED_ALPHA)
        drawIcon(canvas, undoWidth / 2, stripHeight / 2, color, R.drawable.ic_undo)
    }

    /** Draws the number of mistakes with the wavy line that spell checkers use. */
    private fun drawMistakes(canvas: Canvas) {
        val left = width - reviewWidth
        if (presses.values.any { it.isReview }) drawPressed(canvas, left, width.toFloat())
        label.color = palette.text
        label.typeface = MEDIUM
        label.textSize = 17 * density
        val x = left + reviewWidth / 2
        val text = if (mistakes > MOST_MISTAKES) "$MOST_MISTAKES+" else mistakes.toString()
        drawCentered(canvas, text, x, stripHeight / 2 - 2 * density)
        wave.color = if (ColorUtils.calculateLuminance(palette.backgroundEnd) > 0.5) MISTAKE_ON_LIGHT else MISTAKE_ON_DARK
        wave.strokeWidth = 1.5f * density
        val step = 3 * density
        val y = stripHeight / 2 + 11 * density
        for (index in -4 until 4) {
            val isUp = index % 2 == 0
            val (from, to) = if (isUp) y to y - step else y - step to y
            canvas.drawLine(x + index * step, from, x + (index + 1) * step, to, wave)
        }
    }

    /** Highlights a part of the strip above the keys. */
    private fun drawPressed(canvas: Canvas, left: Float, right: Float) {
        fill.color = palette.pressed
        bounds.set(left, 0f, right, stripHeight)
        bounds.inset(4 * density, 4 * density)
        val corner = look.shape.corner * density
        canvas.drawRoundRect(bounds, corner, corner, fill)
    }

    private fun drawSuggestions(canvas: Canvas) {
        val slotWidth = slotWidth
        val pressed = presses.values.mapNotNull { press -> press.suggestion.takeIf { press.key == null } }
        for ((slot, index) in STRIP_ORDER.withIndex()) {
            val word = suggestions.getOrNull(index) ?: continue
            val left = undoWidth + slot * slotWidth
            if (index in pressed) drawPressed(canvas, left, left + slotWidth)
            label.color = when {
                index != 0 -> palette.faint
                showsCorrection -> palette.accentText
                else -> palette.text
            }
            label.typeface = if (index == 0) MEDIUM else Typeface.DEFAULT
            label.textSize = 17 * density
            val shown = if (showsCorrection && index == 1) "“$word”" else word
            val text = TextUtils.ellipsize(shown, label, slotWidth - 16 * density, TextUtils.TruncateAt.MIDDLE)
            drawCentered(canvas, text.toString(), left + slotWidth / 2, stripHeight / 2)
        }
    }

    private fun drawKey(canvas: Canvas, layout: KeyboardLayout, key: Key, isPressed: Boolean) {
        val action = key.action
        bounds.set(key.left, key.top + stripHeight, key.right, key.bottom + stripHeight)
        bounds.inset(KeyPainter.GAP_X * density, KeyPainter.GAP_Y * density)
        val kind = action.kind
        val x = key.centerX
        val y = key.centerY + stripHeight + painter.drawKey(canvas, bounds, kind, isPressed, density)
        val color = painter.labelColor(kind, isPressed)
        when (action) {
            is KeyAction.Type -> {
                label.color = color
                label.typeface = Typeface.DEFAULT
                label.textSize = min(layout.rowHeight * 0.42f, 24 * density)
                drawCentered(canvas, show(action.char), x, y)
                key.held?.takeIf { look.showsHeld }?.let {
                    label.color = palette.faint
                    label.textSize = 10 * density
                    val inset = if (look.shape == KeyShape.ROUND) 9 else 7
                    drawCentered(canvas, it.toString(), bounds.right - inset * density, bounds.top + 9 * density)
                }
            }
            is KeyAction.GoTo -> {
                label.color = color
                label.typeface = MEDIUM
                label.textSize = 14 * density
                drawCentered(canvas, nameOf(action.page), x, y)
            }
            KeyAction.Shift -> drawIcon(
                canvas, x, y, color,
                when (shift) {
                    Shift.State.OFF -> R.drawable.ic_shift
                    Shift.State.ONCE -> R.drawable.ic_shift_on
                    Shift.State.LOCKED -> R.drawable.ic_shift_locked
                },
            )
            KeyAction.Backspace -> drawIcon(canvas, x, y, color, R.drawable.ic_backspace)
            KeyAction.Enter -> drawIcon(canvas, x, y, color, enterIcon)
            KeyAction.NextLanguage -> drawIcon(canvas, x, y, color, R.drawable.ic_language)
            KeyAction.Space -> if (hasLanguageKey) {
                label.color = palette.faint
                label.typeface = Typeface.DEFAULT
                label.textSize = 14 * density
                drawCentered(canvas, language.ownName, x, y)
            }
        }
    }

    /** Shows where the finger glided, thinner the longer that was ago. */
    private fun drawTrail(canvas: Canvas, path: List<PathPoint>) {
        val now = path.last().timeMs
        trail.color = palette.accent
        // see-through as a whole, because the ends of the lines overlap
        canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), TRAIL_ALPHA)
        for (index in path.lastIndex downTo 1) {
            val fresh = 1 - (now - path[index].timeMs) / TRAIL_MS
            if (fresh <= 0) break
            trail.strokeWidth = 7 * fresh * density
            val (from, to) = path[index - 1] to path[index]
            canvas.drawLine(from.x, from.y + stripHeight, to.x, to.y + stripHeight, trail)
        }
        canvas.restore()
    }

    private fun drawPopup(canvas: Canvas, layout: KeyboardLayout, press: Press) {
        val key = press.key ?: return
        val typed = (key.action as? KeyAction.Type)?.char ?: return
        val char = if (press.kind == Stroke.Kind.FLICK) key.held ?: typed else typed
        val height = min(layout.rowHeight, stripHeight + 6 * density)
        val halfWidth = layout.rowHeight * 0.45f
        val x = key.centerX.coerceIn(halfWidth + 2 * density, width - halfWidth - 2 * density)
        val bottom = key.top + stripHeight - 2 * density
        bounds.set(x - halfWidth, (bottom - height).coerceAtLeast(0f), x + halfWidth, bottom)
        fill.color = palette.popup
        fill.setShadowLayer(3 * density, 0f, density, 0x55000000)
        val corner = min(look.shape.corner, POPUP_CORNER) * density
        canvas.drawRoundRect(bounds, corner, corner, fill)
        fill.clearShadowLayer()
        label.color = palette.text
        label.typeface = Typeface.DEFAULT
        label.textSize = 28 * density
        drawCentered(canvas, show(char), x, bounds.centerY())
    }

    private fun show(char: Char) = if (shift == Shift.State.OFF) char.toString() else char.toCapital().toString()

    private fun nameOf(page: Page) = when (page) {
        Page.SYMBOLS -> "?123"
        Page.MORE_SYMBOLS -> "=\\<"
        else -> "ABC"
    }

    private fun drawCentered(canvas: Canvas, text: String, x: Float, y: Float) =
        canvas.drawText(text, x, y - (label.ascent() + label.descent()) / 2, label)

    private fun drawIcon(canvas: Canvas, x: Float, y: Float, color: Int, id: Int) {
        val icon = icons.getOrPut(id) { context.getDrawable(id)!!.mutate() }
        val half = (ICON_SIZE * density / 2).toInt()
        icon.setTint(color)
        icon.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
        icon.draw(canvas)
    }

    private companion object {
        // sizes in dp
        const val STRIP_HEIGHT = 48
        const val UNDO_WIDTH = 48
        const val REVIEW_WIDTH = 48
        const val BOTTOM_PADDING = 4
        const val POPUP_CORNER = 12f
        const val ICON_SIZE = 23
        const val SLIDE_SLACK = 8

        const val LANDSCAPE_SCALE = 40f / 54

        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 50L

        /** Slow enough to stop in time, because a step can be a whole word. */
        const val UNDO_REPEAT_MS = 250L
        const val DIMMED_ALPHA = 90

        const val MOST_MISTAKES = 99
        const val MISTAKE_ON_LIGHT = 0xFFC5221F.toInt()
        const val MISTAKE_ON_DARK = 0xFFF28B82.toInt()

        const val TRAIL_MS = 450f
        const val TRAIL_ALPHA = 170

        /** Leaves the volume to Android, which also keeps the sounds off on a muted phone. */
        const val SYSTEM_VOLUME = -1f

        val STRIP_ORDER = listOf(1, 0, 2)
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
