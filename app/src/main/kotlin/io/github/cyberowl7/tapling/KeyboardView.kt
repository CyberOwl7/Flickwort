// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import io.github.cyberowl7.tapling.typing.Key
import io.github.cyberowl7.tapling.typing.KeyAction
import io.github.cyberowl7.tapling.typing.KeyboardLayout
import io.github.cyberowl7.tapling.typing.Language
import io.github.cyberowl7.tapling.typing.Page
import io.github.cyberowl7.tapling.typing.Shift
import io.github.cyberowl7.tapling.typing.toCapital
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

        /** The keys were placed for the first time, or have moved. */
        fun onLayout(layout: KeyboardLayout)
    }

    private val density = resources.displayMetrics.density
    private val stripHeight = STRIP_HEIGHT * density
    private var bottomInset = 0
    private var layout: KeyboardLayout? = null

    var palette = Palette.LIGHT
        set(value) = change(field, value) { field = it }
    var suggestions: List<String> = emptyList()
        set(value) = change(field, value) { field = it }

    /** Whether the first suggestion will replace the word. The second one is then what was typed. */
    var showsCorrection = false
        set(value) = change(field, value) { field = it }
    var shift = Shift.State.OFF
        set(value) = change(field, value) { field = it }
    var enterIcon = R.drawable.ic_enter
        set(value) = change(field, value) { field = it }
    var vibrates = true

    /** Whether to show a large copy of the pressed letter. Off for passwords, where others may be watching. */
    var showsPopups = true
    var page = Page.LETTERS
        private set
    private var leftOfSpace = ','
    private var language = Language.ENGLISH
    private var hasLanguageKey = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bounds = RectF()
    private val icons = HashMap<Int, Drawable>()

    private val handler = Handler(Looper.getMainLooper())
    private val presses = LinkedHashMap<Int, Press>()

    /** A finger on the keyboard. */
    private class Press(var key: Key?, val suggestion: Int, var x: Float, var y: Float) {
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
    }

    /** Forgets all fingers, for example because the keyboard was closed. */
    fun cancelPresses() {
        presses.values.forEach(::stopTimer)
        presses.clear()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val rowHeight = (if (isLandscape) ROW_HEIGHT_LANDSCAPE else ROW_HEIGHT) * density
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
                presses[event.getPointerId(index)]?.let { slide(it, event.getX(index), event.getY(index)) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                presses.remove(event.getPointerId(event.actionIndex))?.let { finish(it, event.eventTime) }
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
        val press = Press(key, if (isOnStrip) suggestionAt(x) else -1, x, y - stripHeight)
        presses[pointer] = press
        if (vibrates && (key != null || press.suggestion >= 0)) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        when (key?.action) {
            null -> Unit
            KeyAction.Shift -> use(press, timeMs)
            KeyAction.Backspace -> {
                use(press, timeMs)
                startTimer(press, REPEAT_DELAY_MS) { repeat(press) }
            }
            else -> startTimer(press, HOLD_MS) {
                if (press.key?.let(listener::onHold) == true) {
                    press.isUsed = true
                    if (vibrates) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    invalidate()
                }
            }
        }
        invalidate()
    }

    private fun repeat(press: Press) {
        val key = press.key ?: return
        listener.onTap(key, press.x, press.y, 0)
        startTimer(press, REPEAT_MS) { repeat(press) }
    }

    private fun slide(press: Press, x: Float, y: Float) {
        val old = press.key ?: return
        if (press.isUsed) return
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

    private fun finish(press: Press, timeMs: Long) {
        stopTimer(press)
        if (press.isUsed) return
        if (press.key != null) {
            use(press, timeMs)
        } else {
            press.isUsed = true
            suggestions.getOrNull(press.suggestion)?.let(listener::onPick)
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

    // The best suggestion is in the middle, where it is easiest to reach.

    private fun suggestionAt(x: Float): Int =
        STRIP_ORDER[(x / width * STRIP_ORDER.size).toInt().coerceIn(STRIP_ORDER.indices)]
            .takeIf { it < suggestions.size } ?: -1

    // drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(palette.background)
        drawSuggestions(canvas)
        val layout = layout ?: return
        val pressed = presses.values.mapNotNull { it.key }
        for (key in layout.keys) drawKey(canvas, layout, key, key in pressed)
        if (showsPopups) {
            presses.values.lastOrNull { !it.isUsed }?.key?.let { drawPopup(canvas, layout, it) }
        }
    }

    private fun drawSuggestions(canvas: Canvas) {
        val slotWidth = width.toFloat() / STRIP_ORDER.size
        val pressed = presses.values.mapNotNull { press -> press.suggestion.takeIf { press.key == null } }
        for ((slot, index) in STRIP_ORDER.withIndex()) {
            val word = suggestions.getOrNull(index) ?: continue
            if (index in pressed) {
                fill.color = palette.pressed
                bounds.set(slot * slotWidth, 0f, (slot + 1) * slotWidth, stripHeight)
                bounds.inset(4 * density, 4 * density)
                canvas.drawRoundRect(bounds, CORNER * density, CORNER * density, fill)
            }
            label.color = when {
                index != 0 -> palette.faint
                showsCorrection -> palette.accent
                else -> palette.text
            }
            label.typeface = if (index == 0) MEDIUM else Typeface.DEFAULT
            label.textSize = 17 * density
            val shown = if (showsCorrection && index == 1) "“$word”" else word
            val text = TextUtils.ellipsize(shown, label, slotWidth - 16 * density, TextUtils.TruncateAt.MIDDLE)
            drawCentered(canvas, text.toString(), (slot + 0.5f) * slotWidth, stripHeight / 2)
        }
    }

    private fun drawKey(canvas: Canvas, layout: KeyboardLayout, key: Key, isPressed: Boolean) {
        val action = key.action
        bounds.set(key.left, key.top + stripHeight, key.right, key.bottom + stripHeight)
        bounds.inset(KEY_GAP_X * density, KEY_GAP_Y * density)
        fill.color = when {
            isPressed -> palette.pressed
            action == KeyAction.Enter -> palette.accent
            action is KeyAction.Type || action == KeyAction.Space -> palette.key
            else -> palette.functionKey
        }
        canvas.drawRoundRect(bounds, CORNER * density, CORNER * density, fill)
        val x = key.centerX
        val y = key.centerY + stripHeight
        when (action) {
            is KeyAction.Type -> {
                label.color = palette.text
                label.typeface = Typeface.DEFAULT
                label.textSize = min(layout.rowHeight * 0.42f, 24 * density)
                drawCentered(canvas, show(action.char), x, y)
                key.held?.let {
                    label.color = palette.faint
                    label.textSize = 10 * density
                    drawCentered(canvas, it.toString(), bounds.right - 7 * density, bounds.top + 9 * density)
                }
            }
            is KeyAction.GoTo -> {
                label.color = palette.text
                label.typeface = MEDIUM
                label.textSize = 14 * density
                drawCentered(canvas, nameOf(action.page), x, y)
            }
            KeyAction.Shift -> drawIcon(
                canvas, x, y, palette.text,
                when (shift) {
                    Shift.State.OFF -> R.drawable.ic_shift
                    Shift.State.ONCE -> R.drawable.ic_shift_on
                    Shift.State.LOCKED -> R.drawable.ic_shift_locked
                },
            )
            KeyAction.Backspace -> drawIcon(canvas, x, y, palette.text, R.drawable.ic_backspace)
            KeyAction.Enter -> drawIcon(canvas, x, y, if (isPressed) palette.text else palette.onAccent, enterIcon)
            KeyAction.NextLanguage -> drawIcon(canvas, x, y, palette.text, R.drawable.ic_language)
            KeyAction.Space -> if (hasLanguageKey) {
                label.color = palette.faint
                label.typeface = Typeface.DEFAULT
                label.textSize = 14 * density
                drawCentered(canvas, language.ownName, x, y)
            }
        }
    }

    private fun drawPopup(canvas: Canvas, layout: KeyboardLayout, key: Key) {
        val char = (key.action as? KeyAction.Type)?.char ?: return
        val height = min(layout.rowHeight, stripHeight + 6 * density)
        val halfWidth = layout.rowHeight * 0.45f
        val x = key.centerX.coerceIn(halfWidth + 2 * density, width - halfWidth - 2 * density)
        val bottom = key.top + stripHeight - 2 * density
        bounds.set(x - halfWidth, (bottom - height).coerceAtLeast(0f), x + halfWidth, bottom)
        fill.color = palette.popup
        fill.setShadowLayer(3 * density, 0f, density, 0x55000000)
        canvas.drawRoundRect(bounds, CORNER * density, CORNER * density, fill)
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
        const val STRIP_HEIGHT = 44
        const val ROW_HEIGHT = 54
        const val ROW_HEIGHT_LANDSCAPE = 40
        const val BOTTOM_PADDING = 4
        const val KEY_GAP_X = 2.5f
        const val KEY_GAP_Y = 4f
        const val CORNER = 7f
        const val ICON_SIZE = 23
        const val SLIDE_SLACK = 8

        const val HOLD_MS = 350L
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 50L

        val STRIP_ORDER = listOf(1, 0, 2)
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
