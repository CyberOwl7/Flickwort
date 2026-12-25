// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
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
import io.github.cyberowl7.flickwort.typing.HighTaps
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
    interface Listener : EmojiPanel.Listener, ClipboardPanel.Listener {
        /** [key] was tapped at [x], [y], measured from the top left of the keys. */
        fun onTap(key: Key, x: Float, y: Float, timeMs: Long)

        /** [key] was held. Returns whether that did something, so that letting go must not count as a tap. */
        fun onHold(key: Key): Boolean

        fun onPick(suggestion: String)

        /** The undo button was tapped, or is still being held. */
        fun onUndo()

        /** The number of mistakes was tapped. */
        fun onReview()

        /** The button for the first of [panels] was tapped. */
        fun onOpenPanel() = Unit

        override fun onEmoji(emoji: String) = Unit
        override fun onTone(tone: Int) = Unit
        override fun onPaste(choice: PasteChoice) = Unit
        override fun onPin(choice: PasteChoice) = Unit
        override fun onForget(choice: PasteChoice) = Unit
        override fun onForgetAll() = Unit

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

    /** What can be opened with the button at the right end of the suggestions. Without any, there is no button. */
    var panels = listOf(Page.EMOJIS, Page.CLIPBOARD)
        set(value) {
            if (value == field) return
            field = value
            placeKeys()
        }
    var shift = Shift.State.OFF
        set(value) = change(field, value) { field = it }
    var enterIcon = R.drawable.ic_enter
        set(value) = change(field, value) { field = it }
    var vibrates = true
    var clicks = false
    var holdTime = HoldTime.NORMAL
        set(value) {
            field = value
            emojis.holdMs = value.ms
        }
    var gestures = Gestures()

    /** Whether what is typed must stay secret, so that no large copy of the pressed letter may be shown. */
    var hidesPresses = false
    var page = Page.LETTERS
        private set

    /** What the key to leave a panel says. */
    var backLabel = "ABC"
        set(value) = change(field, value) { field = it }
    private var leftOfSpace = ','
    private var language = Language.ENGLISH
    private var hasLanguageKey = false

    private val panelHost = object : Panel.Host {
        override fun redraw() = postInvalidateOnAnimation()

        override fun onTouched(isHold: Boolean) {
            if (vibrates) performHapticFeedback(if (isHold) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP)
            if (clicks && !isHold) audio.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, SYSTEM_VOLUME)
        }
    }
    val emojis = EmojiPanel(context, panelHost, listener)
    val clipboard = ClipboardPanel(context, panelHost, listener)

    /** What is above the last row of keys now, if it is not the others. */
    private val panel
        get() = when (page) {
            Page.EMOJIS -> emojis
            Page.CLIPBOARD -> clipboard
            else -> null
        }

    /** The finger that is on the [panel], or null. */
    private var panelPointer: Int? = null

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
    private val icons = Icons(context)

    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val presses = LinkedHashMap<Int, Press>()

    /** When the last finger landed on a key. */
    private var lastKeyMs = 0L

    /** A finger on the keyboard. */
    private class Press(
        var key: Key?,
        val suggestion: Int,
        val isUndo: Boolean,
        val isReview: Boolean,
        val isPanelButton: Boolean,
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
        if (look.rowHeight != this.look.rowHeight || look.showsNumberRow != this.look.showsNumberRow) requestLayout()
        this.look = look
        this.palette = palette
        painter = KeyPainter(palette, look.shape)
        invalidate()
    }

    fun show(page: Page, leftOfSpace: Char = this.leftOfSpace) {
        if (page == this.page && leftOfSpace == this.leftOfSpace) return
        cancelPresses()
        this.page = page
        this.leftOfSpace = leftOfSpace
        panel?.reset()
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
        panelPointer = null
        panel?.cancel()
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
        val height = stripHeight + rowHeight * KeyboardLayout.rows(look.showsNumberRow) + BOTTOM_PADDING * density + bottomInset
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = placeKeys()

    private fun placeKeys() {
        cancelPresses()
        val height = height - stripHeight - BOTTOM_PADDING * density - bottomInset
        if (width == 0 || height <= 0) return
        val layout = KeyboardLayout(page, width.toFloat(), height, leftOfSpace, language, hasLanguageKey, panels, look.showsNumberRow)
        this.layout = layout
        listener.onLayout(layout)
        panel?.place(width.toFloat(), stripHeight, stripHeight + layout.lastRowTop)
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
                finishPanel()
                if (isOnPanel(event.getX(index), event.getY(index))) {
                    panelPointer = event.getPointerId(index)
                    panel?.down(event, event.getX(index), event.getY(index))
                } else {
                    press(event.getPointerId(index), event.getX(index), event.getY(index), event.eventTime)
                }
            }
            MotionEvent.ACTION_MOVE -> for (index in 0 until event.pointerCount) {
                if (event.getPointerId(index) == panelPointer) panel?.move(event, event.getX(index), event.getY(index))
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
                if (event.getPointerId(index) == panelPointer) finishPanel()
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

    /** Whether the [panel] handles touches at [x], [y]. The undo button stays where it is above the clipboard. */
    private fun isOnPanel(x: Float, y: Float): Boolean {
        val layout = layout ?: return false
        if (panel == null || page == Page.CLIPBOARD && y < stripHeight && x < undoWidth) return false
        return y < stripHeight + layout.lastRowTop
    }

    private fun finishPanel() {
        val pointer = panelPointer ?: return
        panelPointer = null
        panel?.up(pointer)
    }

    override fun computeScroll() {
        panel?.animate()
    }

    private fun press(pointer: Int, x: Float, y: Float, timeMs: Long) {
        val layout = layout ?: return
        val isOnStrip = y < stripHeight && !isForLetter(layout, x, y, timeMs)
        val key = if (isOnStrip) null else layout.keyAt(x, y - stripHeight)
        val stroke = key?.takeIf { it.letter != null || it.held != null }
            ?.let { Stroke(layout, it, gestures, PathPoint(x, y - stripHeight, timeMs)) }
        val isUndo = isOnStrip && canUndo && x < undoWidth
        val isPanelButton = isOnStrip && x >= width - panelButtonWidth
        val isReview = isOnStrip && !isPanelButton && x >= width - panelButtonWidth - reviewWidth
        val suggestion = if (isOnStrip) suggestionAt(x) else -1
        val press = Press(key, suggestion, isUndo, isReview, isPanelButton, x, y - stripHeight, stroke)
        presses[pointer] = press
        if (key != null) lastKeyMs = timeMs
        val doesSomething = key != null || press.suggestion >= 0 || isUndo || isReview || isPanelButton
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

    /** Whether a tap above the keys was meant for the letter below it. */
    private fun isForLetter(layout: KeyboardLayout, x: Float, y: Float, timeMs: Long): Boolean {
        if (layout.keyAt(x, 0f).letter == null) return false // a digit is rarely meant, so it could be anything
        val isEmpty = suggestionAt(x) < 0 && x >= undoWidth && x < width - panelButtonWidth - reviewWidth
        return HighTaps.isForLetter((stripHeight - y) / density, timeMs - lastKeyMs, isEmpty)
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
        if (opensPage(press, old, x, y - stripHeight)) return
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

    /** Opens what is behind [key] as soon as the finger has moved up from it, without waiting for it to lift. */
    private fun opensPage(press: Press, key: Key, x: Float, y: Float): Boolean {
        val up = (press.startY - y) / density
        if (key.heldPage == null || !gestures.opensNumberPad) return false
        if (up < Slides.PAD_START || up * density < abs(x - press.startX)) return false
        stopTimer(press)
        press.isUsed = true
        if (vibrates) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener.onHold(key)
        return true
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
                press.isPanelButton -> listener.onOpenPanel()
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

    // The best suggestion is in the middle, where it is easiest to reach. Undo is at the left end. At the right end is
    // the button for the panels, and before it the mistakes.

    private val undoWidth get() = if (hasUndo) UNDO_WIDTH * density else 0f
    private val reviewWidth get() = if (mistakes > 0) REVIEW_WIDTH * density else 0f
    private val panelButtonWidth get() = if (panels.isNotEmpty()) PANEL_BUTTON_WIDTH * density else 0f
    private val slotWidth get() = (width - undoWidth - reviewWidth - panelButtonWidth) / STRIP_ORDER.size

    private fun suggestionAt(x: Float): Int {
        if (panel != null || x < undoWidth || x >= width - panelButtonWidth - reviewWidth) return -1
        val slot = ((x - undoWidth) / slotWidth).toInt().coerceIn(STRIP_ORDER.indices)
        return STRIP_ORDER[slot].takeIf { it < suggestions.size } ?: -1
    }

    // drawing

    override fun onDraw(canvas: Canvas) {
        painter.drawBackground(canvas, width.toFloat(), height.toFloat())
        if (hasUndo && page != Page.EMOJIS) drawUndo(canvas)
        val panel = panel
        if (panel != null) {
            panel.draw(canvas, painter, palette)
        } else {
            if (mistakes > 0) drawMistakes(canvas)
            if (panels.isNotEmpty()) drawPanelButton(canvas)
            drawSuggestions(canvas)
        }
        val layout = layout ?: return
        val pressed = presses.values.filter { it.kind != Stroke.Kind.GLIDE }.mapNotNull { it.key }
        for (key in layout.keys) drawKey(canvas, layout, key, key in pressed || key.action == KeyAction.GoTo(page))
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
        icons.draw(canvas, R.drawable.ic_undo, undoWidth / 2, stripHeight / 2, color)
    }

    private fun drawPanelButton(canvas: Canvas) {
        val left = width - panelButtonWidth
        if (presses.values.any { it.isPanelButton }) drawPressed(canvas, left, width.toFloat())
        icons.draw(canvas, iconOf(panels.first()), left + panelButtonWidth / 2, stripHeight / 2, palette.faint)
    }

    private fun iconOf(panel: Page) = if (panel == Page.EMOJIS) R.drawable.ic_emoji else R.drawable.ic_clipboard

    /** Draws the number of mistakes with the wavy line that spell checkers use. */
    private fun drawMistakes(canvas: Canvas) {
        val left = width - panelButtonWidth - reviewWidth
        if (presses.values.any { it.isReview }) drawPressed(canvas, left, left + reviewWidth)
        label.color = palette.text
        label.typeface = MEDIUM
        label.textSize = 17 * density
        val x = left + reviewWidth / 2
        val text = if (mistakes > MOST_MISTAKES) "$MOST_MISTAKES+" else mistakes.toString()
        canvas.drawCentered(text, x, stripHeight / 2 - 2 * density, label)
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
            val space = slotWidth - 12 * density
            // A little smaller is easier to read than a gap in the word. Letters are not exactly as wide as computed.
            label.textSize *= (0.97f * space / label.measureText(shown)).coerceIn(SMALLEST_SUGGESTION, 1f)
            val text = TextUtils.ellipsize(shown, label, space, TextUtils.TruncateAt.MIDDLE)
            canvas.drawCentered(text.toString(), left + slotWidth / 2, stripHeight / 2, label)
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
                canvas.drawCentered(show(action.char), x, y, label)
                key.held?.takeIf { look.showsHeld }?.let {
                    label.color = palette.faint
                    label.textSize = 10 * density
                    val inset = if (look.shape == KeyShape.ROUND) 9 else 7
                    canvas.drawCentered(it.toString(), bounds.right - inset * density, bounds.top + 9 * density, label)
                }
            }
            is KeyAction.GoTo -> if (action.page.isPanel) {
                icons.draw(canvas, iconOf(action.page), x, y, color)
            } else {
                label.color = color
                label.typeface = MEDIUM
                label.textSize = 14 * density
                canvas.drawCentered(nameOf(action.page), x, y, label)
                if (key.heldPage != null && look.showsHeld) drawPadHint(canvas)
            }
            KeyAction.Shift -> {
                val icon = when (shift) {
                    Shift.State.OFF -> R.drawable.ic_shift
                    Shift.State.ONCE -> R.drawable.ic_shift_on
                    Shift.State.LOCKED -> R.drawable.ic_shift_locked
                }
                icons.draw(canvas, icon, x, y, color)
            }
            KeyAction.Back -> {
                label.color = color
                label.typeface = MEDIUM
                label.textSize = 14 * density
                canvas.drawCentered(backLabel, x, y, label)
            }
            KeyAction.Backspace -> icons.draw(canvas, R.drawable.ic_backspace, x, y, color)
            KeyAction.Enter -> icons.draw(canvas, enterIcon, x, y, color)
            KeyAction.NextLanguage -> icons.draw(canvas, R.drawable.ic_language, x, y, color)
            KeyAction.Space -> if (page == Page.NUMBER_PAD) {
                icons.draw(canvas, R.drawable.ic_space, x, y, color)
            } else if (hasLanguageKey) {
                label.color = palette.faint
                label.typeface = Typeface.DEFAULT
                label.textSize = 14 * density
                canvas.drawCentered(language.ownName, x, y, label)
            }
        }
    }

    /** Draws a tiny number pad into the corner of the key in [bounds]. */
    private fun drawPadHint(canvas: Canvas) {
        fill.color = palette.faint
        val inset = if (look.shape == KeyShape.ROUND) 13 else 7
        for (row in 0..2) for (column in 0..2) {
            val x = bounds.right - (inset + 3.5f * column) * density
            canvas.drawCircle(x, bounds.top + (6 + 3.5f * row) * density, 1.1f * density, fill)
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
        canvas.drawCentered(show(char), x, bounds.centerY(), label)
    }

    private fun show(char: Char) = if (shift == Shift.State.OFF) char.toString() else char.toCapital().toString()

    private fun nameOf(page: Page) = when (page) {
        Page.SYMBOLS -> "?123"
        Page.MORE_SYMBOLS -> "=\\<"
        else -> "ABC"
    }

    private companion object {
        // sizes in dp
        const val STRIP_HEIGHT = 48
        const val UNDO_WIDTH = 48
        const val REVIEW_WIDTH = 48
        const val PANEL_BUTTON_WIDTH = 48
        const val BOTTOM_PADDING = 4
        const val POPUP_CORNER = 12f
        const val SLIDE_SLACK = 8

        const val SMALLEST_SUGGESTION = 0.8f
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
