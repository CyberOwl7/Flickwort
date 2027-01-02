// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AnimationUtils
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withTranslation
import androidx.core.view.ViewCompat
import io.github.cyberowl7.flickwort.typing.Gestures
import io.github.cyberowl7.flickwort.typing.HeldChoices
import io.github.cyberowl7.flickwort.typing.HighTaps
import io.github.cyberowl7.flickwort.typing.Key
import io.github.cyberowl7.flickwort.typing.KeyAction
import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.PathPoint
import io.github.cyberowl7.flickwort.typing.Shift
import io.github.cyberowl7.flickwort.typing.Slides
import io.github.cyberowl7.flickwort.typing.Split
import io.github.cyberowl7.flickwort.typing.StrayTouches
import io.github.cyberowl7.flickwort.typing.Stroke
import io.github.cyberowl7.flickwort.typing.WordPlaces
import io.github.cyberowl7.flickwort.typing.toCapital
import kotlin.math.abs
import kotlin.math.min

/**
 * Draws the keyboard and the suggestions above it, and turns touches into key presses.
 *
 * @param isPicture whether it only shows how the keyboard looks, so that screen readers need not go through all keys
 */
@SuppressLint("ViewConstructor") // only made in code
class KeyboardView(context: Context, private val listener: Listener, isPicture: Boolean = false) : View(context) {
    /** All places are told as if the keys were not split, see [KeyboardLayout.joined]. */
    interface Listener : EmojiSearchPanel.Listener, ClipboardPanel.Listener, CheckPanel.Listener, TranslationPanel.Listener, EditPanel.Listener {
        /** [key] was tapped at [x], [y], measured from the top left of the keys. */
        fun onTap(key: Key, x: Float, y: Float, timeMs: Long)

        /** [key], which is backspace, is still held, so it does the same again. */
        fun onRepeat(key: Key) = Unit

        /** [key] was held. Returns whether that did something, so that letting go must not count as a tap. */
        fun onHold(key: Key): Boolean

        /** [char] was picked from what [key] offers while it is held. */
        fun onPickHeld(key: Key, char: Char) = Unit

        fun onPick(suggestion: String)

        /** Whether the user can hide [suggestion] for good by holding it. */
        fun canHide(suggestion: String): Boolean = false

        fun onHide(suggestion: String) = Unit

        /** The undo button was tapped, or is still being held. */
        fun onUndo()

        /** The button that checks the text was tapped, or the number of mistakes that is there instead. */
        fun onCheck() = Unit

        /** The same button was held. Returns whether that did something. */
        fun onHoldCheck(): Boolean = false

        /** The arrow next to the suggestions was tapped, which shows the tools in their place or takes them away. */
        fun onToggleTools() = Unit

        /** The button for the [panels] was tapped, which opens the first one, or held, which opens the second one. */
        fun onOpenPanel(panel: Page) = Unit

        override fun onEmoji(emoji: String) = Unit
        override fun onTone(tone: Int) = Unit
        override fun onSearch() = Unit
        override fun onLeaveSearch(toText: Boolean) = Unit
        override fun onPaste(choice: PasteChoice) = Unit
        override fun onPin(choice: PasteChoice) = Unit
        override fun onForget(choice: PasteChoice) = Unit
        override fun onForgetAll() = Unit
        override fun onFix(fix: Fix, choice: Int) = Unit
        override fun onFixAll() = Unit
        override fun onKeep(fix: Fix) = Unit
        override fun onUseTranslation() = Unit
        override fun onTranslateInto(code: String) = Unit
        override fun onOtherSource() = Unit
        override fun onSwitchTranslator() = Unit
        override fun onTranslateWhileTyping() = Unit
        override fun onTranslationMessage() = Unit
        override fun onEdit(action: EditAction) = Unit
        override fun onHoldEdit(action: EditAction) = false
        override fun onEditOn(action: EditAction, steps: Int) = Unit
        override fun onEditOnEnd() = Unit

        /** The copied text above the keys was tapped, or the button next to it, which only [closes] it. */
        fun onOffer(choice: PasteChoice, closes: Boolean) = Unit

        /** A finger glided along [path], measured from the top left of the keys. */
        fun onGlide(path: List<PathPoint>) = Unit

        /** The same while the finger is still gliding, if that can become several words. More is added to [path] later. */
        fun onGlideOn(path: List<PathPoint>) = Unit

        /** The finger does not finish its glide. */
        fun onGlideCancelled() = Unit

        /**
         * A finger starts to slide sideways from [key], the space bar or backspace. Returns false if it can't.
         *
         * @param holdsShift whether another finger is on the shift key
         */
        fun onSlideStart(key: Key, holdsShift: Boolean): Boolean = false

        /** The slide is now [steps] characters to the right or words to the left, which is a [change] since the last call. */
        fun onSlide(key: Key, steps: Int, change: Int) = Unit

        fun onSlideEnd(key: Key, isCancelled: Boolean) = Unit

        /** A button next to narrow keys was tapped, to move them to [side]. */
        fun onSide(side: Side) = Unit

        /** The button to put the keys into two halves was tapped, or the one to put them together again. */
        fun onSplit(isSplit: Boolean) = Unit

        /** The keys were placed for the first time, or have moved. */
        fun onLayout(layout: KeyboardLayout)
    }

    private val reader: TouchReader? = if (isPicture) null else TouchReader(this, object : TouchReader.Source {
        override fun spoken() = this@KeyboardView.spoken()
        override fun canScroll(forward: Boolean) = panel?.canScroll(forward) == true
        override fun scroll(forward: Boolean) = panel?.scrollPage(forward) ?: Unit
    })
    private val density = resources.displayMetrics.density
    private val stripHeight = STRIP_HEIGHT * density

    /** Where the keys begin. The emoji search has two strips above them. */
    private val keysTop get() = if (isSearching) 2 * stripHeight else stripHeight
    private var bottomInset = 0

    private val isLandscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Whether the keys can be on one side only. Sideways, phones are held with both hands. */
    val canBeNarrow get() = !isLandscape
    private val side get() = if (canBeNarrow && !isSplit) look.side else Side.BOTH

    private val screen get() = WideScreen.of(resources.configuration)

    /** Whether the user wants the keys in two halves on this screen. */
    var wantsSplit = false
        set(value) {
            if (value == field) return
            field = value
            placeKeys()
        }
    private val canSplit get() = screen != null && width >= WideScreen.LEAST_WIDTH * density
    val isSplit get() = wantsSplit && canSplit

    /** The space that the user wants between the keys and the edges of the screen that they are at. */
    private val edge get() = look.edge * density

    /**
     * The width of the keys and of what is above them. If they are on one [side], there are buttons next to them. Every
     * place in this class is measured from [keysLeft], except where it says otherwise.
     */
    private val keysWidth get() = if (side == Side.BOTH) (width - 2 * edge).coerceAtLeast(0f) else min(width * NARROW, MOST_NARROW * density)
    private val keysLeft get() = if (side == Side.RIGHT) width - edge - keysWidth else edge

    /** Where the buttons next to narrow keys are, measured from the left of the whole keyboard. */
    private val besideLeft get() = if (side == Side.LEFT) keysLeft + keysWidth else 0f
    private val besideRight get() = if (side == Side.LEFT) width.toFloat() else keysLeft

    /** The space below the keys that is not the navigation bar. Sideways, phones have none to spare, and thumbs reach all of them. */
    private val bottomPadding get() = (BOTTOM_PADDING + if (screen == WideScreen.PHONE_SIDEWAYS) 0 else look.lift) * density
    private val keysHeight get() = height - keysTop - bottomPadding - bottomInset
    private var layout: KeyboardLayout? = null

    var palette = KeyboardTheme.SAPLING.light
        private set
    private var look = Look()

    /** How much larger than usual text is. */
    val textScale get() = look.textSize.scale(resources.configuration.fontScale)

    /** What a text size of 1 is in pixels. */
    private val textUnit get() = density * textScale
    var painter = KeyPainter(palette, look)
        private set

    /** Called when the [palette] or the shape of the keys has changed. */
    var onLook: () -> Unit = {}

    var suggestions: List<String> = emptyList()
        set(value) {
            hiding = null
            change(field, value) { field = it }
        }

    /** The suggestion that was held, while the strip asks whether to hide it. */
    private var hiding: String? = null
        set(value) = change(field, value) { field = it }

    /** A text that was just copied, which takes the place of the suggestions. */
    var offer: PasteChoice? = null
        set(value) {
            if (value != null) hiding = null
            change(field, value) { field = it }
        }

    /** Whether the first suggestion will replace the word. The second one is then what was typed. */
    var showsCorrection = false
        set(value) = change(field, value) { field = it }

    /** Whether there is an undo button next to the suggestions. */
    var hasUndo = true
        set(value) {
            change(field, value) { field = it }
            tellPlaces()
        }

    /** Where the tools are. */
    var toolPlace = ToolPlace.OFF
        set(value) {
            change(field, value) { field = it }
            tellPlaces()
        }

    /** Whether the tools are in place of the suggestions now, if that is their [toolPlace]. */
    var isShowingTools = false
        set(value) {
            if (value) hiding = null
            change(field, value) { field = it }
            tellPlaces()
        }
    private val hasToolsInStrip get() = isShowingTools && toolPlace == ToolPlace.STRIP

    /** Whether there is something to undo. If not, the button is dimmed. */
    var canUndo = false
        set(value) = change(field, value) { field = it }

    /** Whether there is a button to check the text. */
    var hasCheck = false
        set(value) = change(field, value) { field = it }

    /** How many mistakes are in the text. If there are any, the number takes the place of the button. */
    var mistakes = 0
        set(value) = change(field, value) { field = it }

    /** Whether logins from a password manager are in place of the suggestions and the mistakes. */
    var hasLogins = false
        set(value) {
            hiding = null
            change(field, value) { field = it }
        }

    /** Called with where in the whole view logins can be, or null while something else is there, whenever that changes. */
    var onLoginPlace: (Rect?) -> Unit = {}
    private var loginPlace: Rect? = null

    /** The same for the tools. A bar of their own is above this view, so its top is negative. */
    var onToolPlace: (Rect?) -> Unit = {}
    private var toolRect: Rect? = null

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

    /** What screen readers call the key with that icon. */
    var enterTitle = R.string.say_enter
    var vibrates = true
    var clicks = false
    var holdTime = HoldTime.NORMAL
        set(value) {
            field = value
            emojis.holdMs = value.ms
            emojiSearch.holdMs = value.ms
            edit.holdMs = value.ms
        }
    var gestures = Gestures()

    /** Whether what is typed must stay secret, so that no large copy of the pressed letter may be shown. */
    var hidesPresses = false
    var page = Page.LETTERS
        private set

    /** Whether the keys type into the [emojiSearch], which takes the place of the suggestions. */
    var isSearching = false
        set(value) {
            if (value == field) return
            cancelPresses()
            field = value
            emojiSearch.reset()
            requestLayout()
            placeKeys()
        }

    /** Whether the key to leave a panel goes to the letters. It goes to numbers otherwise. */
    var goesBackToLetters = true
        set(value) = change(field, value) {
            field = it
            emojiSearch.backLabel = backLabel
        }
    private val backLabel get() = if (goesBackToLetters) nameOf(Page.LETTERS) else "123"
    private var leftOfSpace = ','
    private var language = Language.ENGLISH
    private var hasLanguageKey = false
    private var hasOpeningMarks = false
    private var languageLabel = language.ownName

    private val panelHost = object : Panel.Host {
        override fun redraw() {
            postInvalidateOnAnimation()
            reader?.update()
        }

        override fun onTouched(isHold: Boolean) = giveFeedback(isHold)
    }

    private fun vibrate(feedback: Int) {
        if (vibrates) performHapticFeedback(feedback)
    }

    /** Lets the user feel and hear that something other than a key was tapped or held. */
    fun giveFeedback(isHold: Boolean) {
        vibrate(if (isHold) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.KEYBOARD_TAP)
        if (clicks && !isHold) audio.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, SYSTEM_VOLUME)
    }

    val emojis = EmojiPanel(context, panelHost, listener)
    val emojiSearch = EmojiSearchPanel(context, panelHost, listener)
    val clipboard = ClipboardPanel(context, panelHost, listener)
    val check = CheckPanel(context, panelHost, listener)
    val translation = TranslationPanel(context, panelHost, listener)
    val edit = EditPanel(context, panelHost, listener)

    /** What is above the last row of keys now, or above all of them, if it is not other keys or the suggestions. */
    private val panel
        get() = when {
            isSearching -> emojiSearch
            page == Page.EMOJIS -> emojis
            page == Page.CLIPBOARD -> clipboard
            page == Page.CHECK -> check
            page == Page.TRANSLATE -> translation
            page == Page.EDIT -> edit
            else -> null
        }

    /** Whether the undo button stays where it is above the [panel]. The emojis need its place, and the text editing has its own. */
    private val keepsUndo get() = !isSearching && page != Page.EMOJIS && page != Page.EDIT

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

    /** When keys were let go that still glow a little. A quick tap would hardly show otherwise. */
    private val released = HashMap<Key, Long>()

    /** When the last finger landed on a key. */
    private var lastKeyMs = 0L

    /** A finger on the keyboard. */
    private class Press(
        var key: Key?,
        val suggestion: Int,
        val isUndo: Boolean,
        val isCheck: Boolean,
        val isPanelButton: Boolean,
        val isToolButton: Boolean,
        var x: Float,
        var y: Float,
        val stroke: Stroke?,
    ) {
        val startX = x
        val startY = y

        /** What the finger is about to do if it moved on from a letter. */
        var kind = Stroke.Kind.TAP

        /** What the finger can pick now that it has held the key, and the one it is at. */
        var choices: HeldChoices? = null
        var choice = 0

        /** Where the finger was when the [choices] appeared, or is as long as there are none. */
        var heldX = x

        /** Whether it is on the question about [hiding] a suggestion, and whether that is the "yes". */
        var isAnswer = false
        var isYes = false

        /** The copied text that it is on, and whether it is on the button that closes it. */
        var offer: PasteChoice? = null
        var isClosing = false

        /** Where a button next to narrow keys moves them, or null if it is not on one. */
        var side: Side? = null

        /** Whether it is on the button that splits the keys or puts them together. */
        var isSplitButton = false

        /** How far it slid from the space bar or backspace, or null if it does not slide. */
        var slid: Int? = null

        /** The press already did what it does, so letting go does nothing. */
        var isUsed = false
        var timer: Runnable? = null

        /** How often a held key was repeated. */
        var repeats = 0
    }

    init {
        contentDescription = resources.getString(R.string.keyboard)
        isHapticFeedbackEnabled = true
        if (reader != null) ViewCompat.setAccessibilityDelegate(this, reader)
    }

    private inline fun <T> change(old: T, new: T, set: (T) -> Unit) {
        set(new)
        if (old == new) return
        invalidate()
        reader?.update()
    }

    fun setLook(look: Look, isDark: Boolean) {
        val palette = look.palette(context, isDark)
        if (look == this.look && palette == this.palette) return
        if (look.rowHeight != this.look.rowHeight || look.showsNumberRow != this.look.showsNumberRow || look.lift != this.look.lift) requestLayout()
        // on a low screen, the keyboard can stay as high as it was while its keys move
        val hasMoved = look.side != this.look.side || look.textSize != this.look.textSize || look.edge != this.look.edge ||
            look.lift != this.look.lift || look.showsNumberRow != this.look.showsNumberRow
        this.look = look
        this.palette = palette
        painter = KeyPainter(palette, look)
        if (hasMoved) placeKeys()
        invalidate()
        onLook()
    }

    fun show(page: Page, leftOfSpace: Char = this.leftOfSpace) {
        if (page == this.page && leftOfSpace == this.leftOfSpace) return
        cancelPresses()
        this.page = page
        this.leftOfSpace = leftOfSpace
        if (!isSearching) panel?.reset()
        placeKeys()
        // read aloud when it changes
        if (reader != null) ViewCompat.setAccessibilityPaneTitle(this, resources.getString(titleOf(page)))
    }

    /**
     * Shows the keys of [language], and one to go to the next if the user [switches] between languages.
     *
     * @param label what the space bar says then
     * @param opens whether to offer the marks that Spanish sentences start with, also on the keys of other languages
     */
    fun setLanguage(
        language: Language,
        switches: Boolean,
        label: String = language.ownName,
        opens: Boolean = language == Language.SPANISH,
    ) {
        if (label != languageLabel) {
            languageLabel = label
            invalidate()
        }
        if (language == this.language && switches == hasLanguageKey && opens == hasOpeningMarks) return
        this.language = language
        emojiSearch.backLabel = backLabel
        hasLanguageKey = switches
        hasOpeningMarks = opens
        placeKeys()
    }

    /** Android only tells a new view about the navigation bar if it asks, as after a change to dark while the keyboard is closed. */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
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
        released.clear()
        panelPointer = null
        panel?.cancel()
        for (press in cancelled) {
            stopTimer(press)
            val key = press.key
            if (press.slid != null && key != null) listener.onSlideEnd(key, isCancelled = true)
            if (press.kind == Stroke.Kind.GLIDE && !press.isUsed) listener.onGlideCancelled()
        }
        tellPlaces()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wanted = look.rowHeight * density * if (screen == WideScreen.PHONE_SIDEWAYS) LANDSCAPE_SCALE else 1f
        val rows = KeyboardLayout.rows(look.showsNumberRow)
        val rest = stripHeight + bottomPadding
        val rowHeight = Look.fittingRow(wanted, rows, rest, resources.configuration.screenHeightDp * density)
        val height = keysTop + rowHeight * rows + bottomPadding + bottomInset
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = placeKeys()

    private fun placeKeys() {
        cancelPresses()
        val height = keysHeight
        if (width == 0 || height <= 0) return
        val split = if (isSplit) Split(WIDEST_SPLIT_KEY * density, LEAST_GAP * density) else null
        val layout = KeyboardLayout(page, keysWidth, height, leftOfSpace, language, hasLanguageKey, panels, look.showsNumberRow, hasOpeningMarks, split)
        this.layout = layout
        listener.onLayout(layout.joined)
        panel?.place(keysWidth, stripHeight, if (isSearching) keysTop else keysTop + layout.lastRowTop, textScale)
        icons.scale = iconScale(textScale)
        tellPlaces()
        invalidate()
    }

    private fun tellPlaces() {
        // what a held key offers is drawn right there
        val isCovered = panel != null || presses.values.any { it.choices != null }
        val left = (keysLeft + leftButtonsWidth).toInt()
        val right = (keysLeft + keysWidth - panelButtonWidth - splitButtonWidth).toInt()
        val place = if (isCovered || width == 0) null else Rect(left, 0, right, stripHeight.toInt())
        val logins = place.takeIf { !hasToolsInStrip }
        val tools = when {
            // also before the width is known, so that there is room from the start
            toolPlace == ToolPlace.BAR -> Rect(keysLeft.toInt(), -(ToolStrip.BAR_HEIGHT * density).toInt(), (keysLeft + keysWidth).toInt(), 0)
            else -> place.takeIf { hasToolsInStrip }
        }
        reader?.update()
        if (logins != loginPlace) {
            loginPlace = logins
            onLoginPlace(logins)
        }
        if (tools != toolRect) {
            toolRect = tools
            onToolPlace(tools)
        }
    }

    override fun onDetachedFromWindow() {
        cancelPresses()
        super.onDetachedFromWindow()
    }

    // touch

    @SuppressLint("ClickableViewAccessibility") // keys are not clicks on this view
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val left = keysLeft // a touch can change it
        event.offsetLocation(-left, 0f)
        handleTouch(event)
        event.offsetLocation(left, 0f)
        tellPlaces()
        return true
    }

    private fun handleTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                if (isStray(event.getX(index), event.getY(index))) return
                // when typing fast, the next finger lands before the last one lifts
                // (a copy, because finishing a press can change the page, which forgets all presses)
                presses.values.toList().forEach { finish(it, event.eventTime) }
                finishPanel()
                if (isBeside(event.getX(index))) {
                    pressBeside(event.getPointerId(index), event.getX(index), event.getY(index))
                    return
                }
                val x = event.getX(index).coerceIn(0f, keysWidth - 1)
                if (isOnPanel(x, event.getY(index), event.eventTime)) {
                    panelPointer = event.getPointerId(index)
                    panel?.down(event, x, event.getY(index))
                } else {
                    press(event.getPointerId(index), x, event.getY(index), event.eventTime)
                }
            }
            MotionEvent.ACTION_MOVE -> for (index in 0 until event.pointerCount) {
                if (event.getPointerId(index) == panelPointer) panel?.move(event, event.getX(index), event.getY(index))
                val press = presses[event.getPointerId(index)] ?: continue
                press.stroke?.takeIf { !press.isUsed }?.let { stroke ->
                    // Android delivers several places at once
                    for (past in 0 until event.historySize) {
                        val y = event.getHistoricalY(index, past) - keysTop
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
                    glow(it)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> cancelPresses()
        }
    }

    /** Handles a finger that went down next to narrow keys. */
    private fun pressBeside(pointer: Int, x: Float, y: Float) {
        val side = sideAt(y) ?: return
        val press = Press(null, -1, isUndo = false, isCheck = false, isPanelButton = false, isToolButton = false, x, y - keysTop, stroke = null)
        press.side = side
        presses[pointer] = press
        giveFeedback(isHold = false)
        invalidate()
    }

    /** Whether [x] is next to narrow keys, and not only a little beside the outermost ones. */
    private fun isBeside(x: Float) = when (side) {
        Side.BOTH -> false
        Side.LEFT -> x >= keysWidth + SLIDE_SLACK * density
        Side.RIGHT -> x < -SLIDE_SLACK * density
    }

    /** Whether a finger went down where the user wanted space, too far from the keys to be meant for one. */
    private fun isStray(x: Float, y: Float): Boolean {
        if (isBeside(x)) return false
        val beside = maxOf(-x, x - keysWidth)
        val below = y - keysTop - keysHeight
        return StrayTouches.isStray(beside / density, below / density, BOTTOM_PADDING + bottomInset / density)
    }

    /** What the button at [y] next to narrow keys does. The upper one makes them wide, the lower one moves them over. */
    private fun sideAt(y: Float): Side? = besideButtons().entries.find { y in it.value }?.key

    /** The buttons next to narrow keys, and where they are from top to bottom. */
    private fun besideButtons(): Map<Side, ClosedFloatingPointRange<Float>> {
        val height = BESIDE_HEIGHT * density
        val middle = keysTop + keysHeight / 2
        val other = if (side == Side.LEFT) Side.RIGHT else Side.LEFT
        return mapOf(Side.BOTH to middle - height..middle, other to middle..middle + height)
    }

    /** Whether the [panel] handles touches at [x], [y]. */
    private fun isOnPanel(x: Float, y: Float, timeMs: Long): Boolean {
        val layout = layout ?: return false
        if (isSearching) return y < keysTop && !isForLetter(layout, x, y, timeMs)
        if (panel == null || keepsUndo && y < stripHeight && x < undoWidth) return false
        return page == Page.EDIT || y < keysTop + layout.lastRowTop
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
        val isOnStrip = y < keysTop && (hiding != null || !isForLetter(layout, x, y, timeMs))
        // hands that hold a tablet can touch the space between the halves
        val key = if (isOnStrip || layout.isInGap(x, y - keysTop)) null else layout.keyAt(x, y - keysTop)
        val stroke = key?.takeIf { it.letter != null || it.held != null }
            ?.let { Stroke(layout, it, gestures, PathPoint(x, y - keysTop, timeMs)) }
        val isUndo = isOnStrip && canUndo && x < undoWidth
        val isToolButton = isOnStrip && x >= undoWidth && x < leftButtonsWidth
        val isPanelButton = isOnStrip && x >= keysWidth - panelButtonWidth
        val isSplitButton = isOnStrip && !isPanelButton && x >= keysWidth - panelButtonWidth - splitButtonWidth
        val isCheck = isOnStrip && !isPanelButton && !isSplitButton && x >= keysWidth - rightButtonsWidth
        val isAnswer = isOnStrip && !isUndo && !isToolButton && !isCheck && !isSplitButton && !isPanelButton && hiding != null
        val offer = shownOffer?.takeIf { isOnStrip && !isAnswer && isOnMiddle(x) }
        val suggestion = if (isOnStrip && !isAnswer) suggestionAt(x) else -1
        val press = Press(key, suggestion, isUndo, isCheck, isPanelButton, isToolButton, x, y - keysTop, stroke)
        press.isAnswer = isAnswer
        press.isYes = isAnswer && x < answerEdge
        press.offer = offer
        press.isClosing = offer != null && x >= keysWidth - rightButtonsWidth - CLOSE_WIDTH * density
        press.isSplitButton = isSplitButton
        if (!isAnswer) hiding = null
        presses[pointer] = press
        if (key != null) lastKeyMs = timeMs
        val doesSomething = key != null || press.suggestion >= 0 || isUndo || isToolButton || isCheck || isSplitButton || isPanelButton || isAnswer || offer != null
        if (doesSomething) vibrate(HapticFeedbackConstants.KEYBOARD_TAP)
        if (clicks && doesSomething) audio.playSoundEffect(soundOf(key), SYSTEM_VOLUME)
        if (isUndo) startTimer(press, repeatDelayMs) { repeatUndo(press) }
        if (isPanelButton) startTimer(press, holdTime.ms) { holdPanelButton(press) }
        if (isCheck) startTimer(press, holdTime.ms) { holdCheck(press) }
        // never shorter than elsewhere in Android, because a slow tap must still pick the word
        if (suggestion >= 0) startTimer(press, longHoldMs) { askToHide(press) }
        when (key?.action) {
            null -> Unit
            KeyAction.Shift -> use(press, timeMs)
            KeyAction.Backspace -> {
                // the finger may be about to slide, and that must not delete a letter first
                if (!gestures.deletesWords) use(press, timeMs)
                startTimer(press, repeatDelayMs) { repeat(press) }
            }
            // never shorter than elsewhere in Android, because a slow tap must still send the message
            KeyAction.Enter -> startTimer(press, longHoldMs) { hold(press) }
            else -> startTimer(press, holdTime.ms) { hold(press) }
        }
        invalidate()
    }

    /** Whoever needs more time to lift a finger must not lose text to it. */
    private val repeatDelayMs get() = maxOf(holdTime.ms, REPEAT_DELAY_MS)

    private val longHoldMs get() = maxOf(holdTime.ms, ViewConfiguration.getLongPressTimeout().toLong())

    private fun hold(press: Press) {
        val key = press.key ?: return
        val choices = layout?.let { HeldChoices.of(it, key, isCapital = shift != Shift.State.OFF) }
        if (choices != null) press.choices = choices else if (listener.onHold(join(key))) press.isUsed = true else return
        vibrate(HapticFeedbackConstants.LONG_PRESS)
        tellPlaces()
        invalidate()
    }

    private fun holdCheck(press: Press) {
        if (!listener.onHoldCheck()) return
        press.isUsed = true
        vibrate(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun holdPanelButton(press: Press) {
        val panel = panels.getOrNull(1) ?: return
        press.isUsed = true
        vibrate(HapticFeedbackConstants.LONG_PRESS)
        listener.onOpenPanel(panel)
    }

    /** Asks before a suggestion is hidden for good, because a finger can rest on it by accident. */
    private fun askToHide(press: Press) {
        val suggestion = suggestions.getOrNull(press.suggestion)?.takeIf(listener::canHide) ?: return
        press.isUsed = true
        hiding = suggestion
        vibrate(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Whether a tap above the keys was meant for the letter below it. */
    private fun isForLetter(layout: KeyboardLayout, x: Float, y: Float, timeMs: Long): Boolean {
        if (layout.isInGap(x, 0f)) return false
        if (layout.keyAt(x, 0f).letter == null) return false // a digit is rarely meant, so it could be anything
        val isEmpty = panel == null && shownOffer == null && suggestionAt(x) < 0 && isOnMiddle(x)
        return HighTaps.isForLetter((keysTop - y) / density, timeMs - lastKeyMs, isEmpty)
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
        press.repeats++
        // letter by letter, a long text would take forever
        if (press.repeats > LETTERS_BEFORE_WORDS && key.action == KeyAction.Backspace && deleteWord(join(key))) {
            vibrate(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            return startTimer(press, WORD_REPEAT_MS) { repeat(press) }
        }
        listener.onRepeat(join(key))
        startTimer(press, REPEAT_MS) { repeat(press) }
    }

    private fun repeatUndo(press: Press) {
        press.isUsed = true
        if (!canUndo) return
        listener.onUndo()
        vibrate(HapticFeedbackConstants.KEYBOARD_TAP)
        startTimer(press, UNDO_REPEAT_MS) { repeatUndo(press) }
    }

    private fun move(press: Press, x: Float, y: Float, timeMs: Long) {
        val old = press.key ?: return
        if (press.isUsed) return
        press.choices?.let { choices ->
            val choice = choices.indexAt(x - press.heldX)
            if (choice == press.choice) return
            press.choice = choice
            vibrate(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
            return invalidate()
        }
        press.heldX = x
        if (opensPage(press, old, x, y - keysTop)) return
        if (press.slid != null || startsSlide(press, old, x, y - keysTop)) return slide(press, old, x)
        if (press.stroke != null) {
            press.stroke.moveTo(PathPoint(x, y - keysTop, timeMs))
            press.kind = press.stroke.kindAt(timeMs)
            if (press.kind != Stroke.Kind.TAP) {
                stopTimer(press)
                if (press.kind == Stroke.Kind.GLIDE && gestures.glidesOn) listener.onGlideOn(press.stroke.joinedPath)
                return invalidate()
            }
        }
        val slack = SLIDE_SLACK * density
        val stays = x > old.left - slack && x < old.right + slack &&
            y - keysTop > old.top - slack && y - keysTop < old.bottom + slack
        if (stays) return // keep the point that was hit first, because it says most about what was meant
        val key = layout?.keyAt(x, y - keysTop) ?: return
        if (key == old || key.action == KeyAction.Shift || key.action == KeyAction.Backspace) return
        press.key = key
        press.x = x
        press.y = y - keysTop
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
        vibrate(HapticFeedbackConstants.LONG_PRESS)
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
        if (!listener.onSlideStart(key, holdsShift = presses.values.any { it.key?.action == KeyAction.Shift })) return false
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
        vibrate(HapticFeedbackConstants.TEXT_HANDLE_MOVE)
    }

    private fun finish(press: Press, timeMs: Long) {
        stopTimer(press)
        if (press.isUsed) return
        val key = press.key
        val stroke = press.stroke
        val kind = stroke?.kindAt(timeMs)
        val choices = press.choices
        if (key != null && choices != null) {
            press.isUsed = true
            listener.onPickHeld(join(key), choices.chars[press.choice])
        } else if (key != null && press.slid != null) {
            press.isUsed = true
            listener.onSlideEnd(key, isCancelled = false)
        } else if (key != null && stroke != null && kind == Stroke.Kind.GLIDE) {
            press.isUsed = true
            listener.onGlide(stroke.joinedPath)
        } else if (key != null && kind == Stroke.Kind.FLICK) {
            press.isUsed = true
            listener.onHold(join(key))
        } else if (key != null) {
            use(press, timeMs)
        } else {
            press.isUsed = true
            when {
                press.side != null -> press.side?.let(listener::onSide)
                press.isUndo -> listener.onUndo()
                press.isToolButton -> listener.onToggleTools()
                press.isCheck -> listener.onCheck()
                press.isSplitButton -> listener.onSplit(!isSplit)
                press.isPanelButton -> panels.firstOrNull()?.let(listener::onOpenPanel)
                // it can have changed below the finger
                press.offer != null -> press.offer?.takeIf { it == shownOffer }?.let { listener.onOffer(it, press.isClosing) }
                press.isAnswer -> hiding?.let {
                    hiding = null
                    if (press.isYes) listener.onHide(it)
                }
                else -> suggestions.getOrNull(press.suggestion)?.let(listener::onPick)
            }
        }
    }

    /** Lets the key of a tap go back to its color slowly, unless the user has turned animations off. */
    private fun glow(press: Press) {
        val key = press.key ?: return
        if (press.kind == Stroke.Kind.TAP && ValueAnimator.areAnimatorsEnabled()) released[key] = AnimationUtils.currentAnimationTimeMillis()
    }

    private fun use(press: Press, timeMs: Long) {
        press.isUsed = true
        press.key?.let { tap(press, it, timeMs) }
    }

    private fun tap(press: Press, key: Key, timeMs: Long) =
        listener.onTap(join(key), layout?.join(press.x, press.y) ?: press.x, press.y, timeMs)

    private fun join(key: Key) = layout?.join(key) ?: key

    private fun startTimer(press: Press, delayMs: Long, action: () -> Unit) {
        val timer = Runnable(action)
        press.timer = timer
        handler.postDelayed(timer, delayMs)
    }

    private fun stopTimer(press: Press) {
        press.timer?.let(handler::removeCallbacks)
        press.timer = null
    }

    // The best suggestion is in the middle, where it is easiest to reach. Undo is at the left end, and next to it the arrow
    // for the tools. At the right end is the button for the panels, before it the one to split the keys on a wide screen, and
    // before that the one for the check. Above split keys, the two best ones are where the thumbs are.

    private val buttonWidth get() = (if (keysWidth >= LEAST_WIDE * density) BUTTON_WIDTH else NARROW_BUTTON_WIDTH) * density
    private val undoWidth get() = if (hasUndo) buttonWidth else 0f
    private val toolButtonWidth get() = if (toolPlace != ToolPlace.STRIP) 0f else if (canSplit) buttonWidth else TOOL_BUTTON_WIDTH * density
    private val leftButtonsWidth get() = undoWidth + toolButtonWidth
    private val checkWidth get() = if ((hasCheck || mistakes > 0) && !hasLogins && !hasToolsInStrip) buttonWidth else 0f
    private val panelButtonWidth get() = if (panels.isNotEmpty()) buttonWidth else 0f
    private val splitButtonWidth get() = if (canSplit && side == Side.BOTH && page.canBeSplit) buttonWidth else 0f
    private val rightButtonsWidth get() = checkWidth + splitButtonWidth + panelButtonWidth

    /** Whether three suggestions would be too narrow to read, so that there are only two. */
    private val hasTwoSlots get() = layout?.isSplit != true && suggestionsWidth < 3 * LEAST_SLOT * textUnit
    private val suggestionsWidth get() = keysWidth - leftButtonsWidth - rightButtonsWidth

    /** Where the suggestions are, and what that depends on. */
    private class Strip(val basis: List<Any?>, val order: List<Int>, val edges: List<Float>, val scales: List<Float>)

    private var lastStrip: Strip? = null

    /** Where each suggestion is now. The words are only measured again when something has changed. */
    private val strip: Strip
        get() {
            val basis = listOf(suggestions, showsCorrection, layout, leftButtonsWidth, rightButtonsWidth, textUnit)
            return lastStrip?.takeIf { it.basis == basis } ?: placeSuggestions(basis).also { lastStrip = it }
        }

    private fun placeSuggestions(basis: List<Any?>): Strip {
        layout?.takeIf { it.isSplit }?.let {
            val edges = listOf(leftButtonsWidth, it.halfWidth, keysWidth - it.halfWidth, keysWidth - rightButtonsWidth)
            return Strip(basis, SPLIT_STRIP_ORDER, edges, listOf(1f, 1f, 1f))
        }
        // such as the long text of a shortcut
        if (suggestions.size == 1) return Strip(basis, listOf(0), listOf(leftButtonsWidth, keysWidth - rightButtonsWidth), listOf(1f))
        // a third word that can't be read is worth less than room for the first two
        for (order in if (hasTwoSlots) listOf(SHORT_STRIP_ORDER) else listOf(STRIP_ORDER, SHORT_STRIP_ORDER)) {
            val widths = order.map { index -> if (index in suggestions.indices) measureSuggestion(index) else 0f }
            val places = WordPlaces.of(widths, order.indexOf(0), suggestionsWidth, SUGGESTION_MARGIN * density, LEAST_TAP * density)
            if (places != null) return Strip(basis, order, places.edges.map { leftButtonsWidth + it }, places.scales)
        }
        val edges = SHORT_SLOT_EDGES.map { leftButtonsWidth + it * suggestionsWidth }
        return Strip(basis, SHORT_STRIP_ORDER, edges, listOf(WordPlaces.SMALLEST, WordPlaces.SMALLEST_BEST))
    }

    private fun measureSuggestion(index: Int): Float {
        styleSuggestion(index)
        return label.measureText(textOfSuggestion(index)) / SAFE_WIDTH
    }

    private fun styleSuggestion(index: Int) {
        label.typeface = if (index == 0) MEDIUM else Typeface.DEFAULT
        label.textSize = 17 * textUnit
    }

    private fun textOfSuggestion(index: Int): String {
        val line = suggestions[index].replace('\n', ' ') // a shortcut can stand for more than one
        return if (showsCorrection && index == 1) resources.getString(R.string.typed_word, line) else line
    }

    /** Where the button ends that hides a suggestion, and the one begins that keeps it. */
    private val answerEdge get() = leftButtonsWidth + YES_SHARE * (keysWidth - leftButtonsWidth - rightButtonsWidth)

    /** The copied text, unless logins or the tools are there instead. */
    private val shownOffer get() = offer.takeIf { !hasLogins && !hasToolsInStrip }

    /** Whether [x] is between the buttons above the keys. */
    private fun isOnMiddle(x: Float) = x >= leftButtonsWidth && x < keysWidth - rightButtonsWidth

    private fun suggestionAt(x: Float): Int {
        if (panel != null || hasLogins || hasToolsInStrip || shownOffer != null || !isOnMiddle(x)) return -1
        val order = strip.order
        val slot = order.indices.first { x < strip.edges[it + 1] || it == order.lastIndex }
        return order[slot].takeIf { it < suggestions.size } ?: -1
    }

    // for people who don't see the keys

    override fun dispatchHoverEvent(event: MotionEvent) = reader?.dispatchHoverEvent(event) == true || super.dispatchHoverEvent(event)

    /** Everything on the keyboard for a screen reader, from the top left of the view. */
    private fun spoken(): List<Spoken> {
        val layout = layout ?: return emptyList()
        val panel = panel
        val undo = if (hasUndo && keepsUndo) say("undo", R.string.say_undo, 0f, undoWidth, isEnabled = canUndo, onTap = listener::onUndo) else null
        val above = if (panel != null) listOfNotNull(undo) + panel.spoken() else listOfNotNull(undo) + spokenStrip()
        val inKeys = above + layout.keys.map { sayKey(layout, it) }
        inKeys.forEach { it.place.offset(keysLeft, 0f) }
        if (side == Side.BOTH) return inKeys
        return inKeys + besideButtons().map { (side, place) ->
            val text = when (side) {
                Side.BOTH -> R.string.say_wide
                Side.LEFT -> R.string.say_to_left
                Side.RIGHT -> R.string.say_to_right
            }
            Spoken(side, RectF(besideLeft, place.start, besideRight, place.endInclusive), resources.getString(text)) { listener.onSide(side) }
        }
    }

    private fun say(id: Any, text: String, left: Float, right: Float, isEnabled: Boolean = true, holdText: Int? = null, onHold: (() -> Unit)? = null, onTap: () -> Unit) =
        Spoken(id, RectF(left, 0f, right, stripHeight), text, isEnabled = isEnabled, holdText = holdText?.let(resources::getString), onHold = onHold) {
            giveFeedback(isHold = false)
            onTap()
        }

    private fun say(id: Any, text: Int, left: Float, right: Float, isEnabled: Boolean = true, holdText: Int? = null, onHold: (() -> Unit)? = null, onTap: () -> Unit) =
        say(id, resources.getString(text), left, right, isEnabled, holdText, onHold, onTap)

    /** What is above the keys while there is no [panel]. The logins and the tools are views of their own. */
    private fun spokenStrip(): List<Spoken> {
        val items = ArrayList<Spoken>()
        if (toolButtonWidth > 0) items += say("tools", if (hasToolsInStrip) R.string.say_no_tools else R.string.say_tools, undoWidth, leftButtonsWidth, onTap = listener::onToggleTools)
        val right = keysWidth - rightButtonsWidth
        val hiding = hiding
        val offer = shownOffer
        when {
            hasToolsInStrip || hasLogins -> Unit
            hiding != null -> {
                items += say("yes", resources.getString(R.string.hide_word, hiding), leftButtonsWidth, answerEdge) {
                    this.hiding = null
                    listener.onHide(hiding)
                }
                items += say("no", R.string.hide_word_not, answerEdge, right) { this.hiding = null }
            }
            offer != null -> {
                val text = if (offer.isSecret) resources.getString(R.string.clipboard_secret) else resources.getString(R.string.say_paste, offer.preview)
                val closeLeft = right - CLOSE_WIDTH * density
                items += say("offer", text, leftButtonsWidth, closeLeft) { listener.onOffer(offer, false) }
                items += say("close", R.string.say_close, closeLeft, right) { listener.onOffer(offer, true) }
            }
            else -> strip.order.forEachIndexed { slot, index ->
                val word = suggestions.getOrNull(index) ?: return@forEachIndexed
                val text = when {
                    showsCorrection && index == 0 -> resources.getString(R.string.say_correction, word)
                    showsCorrection && index == 1 -> resources.getString(R.string.say_typed, word)
                    else -> word
                }
                val hide = if (listener.canHide(word)) ({ this.hiding = word }) else null
                items += say("suggestion" to index, text, strip.edges[slot], strip.edges[slot + 1], holdText = R.string.say_hide, onHold = hide) { listener.onPick(word) }
            }
        }
        if (checkWidth > 0) {
            val text = if (mistakes == 0) resources.getString(R.string.check) else resources.getQuantityString(R.plurals.check_count, mistakes, mistakes)
            items += say("check", text, right, right + checkWidth, holdText = R.string.translate, onHold = { listener.onHoldCheck() }, onTap = listener::onCheck)
        }
        val panelLeft = keysWidth - panelButtonWidth
        if (splitButtonWidth > 0) items += say("split", if (isSplit) R.string.say_join else R.string.split, panelLeft - splitButtonWidth, panelLeft) { listener.onSplit(!isSplit) }
        panels.firstOrNull()?.let { first ->
            val second = panels.getOrNull(1)
            items += say("panel", titleOf(first), panelLeft, keysWidth, holdText = second?.let(::titleOf), onHold = second?.let { { listener.onOpenPanel(it) } }) {
                listener.onOpenPanel(first)
            }
        }
        return items
    }

    private fun titleOf(page: Page) = when (page) {
        Page.LETTERS -> R.string.say_letters
        Page.SYMBOLS -> R.string.say_symbols
        Page.MORE_SYMBOLS -> R.string.say_more_symbols
        Page.EMOJIS -> R.string.say_emojis
        Page.CLIPBOARD -> R.string.clipboard
        Page.CHECK -> R.string.check
        Page.TRANSLATE -> R.string.translate
        Page.EDIT -> R.string.edit
        else -> R.string.say_number_pad
    }

    private fun sayKey(layout: KeyboardLayout, key: Key): Spoken {
        val action = key.action
        val tap = { listener.onTap(join(key), layout.join(key.centerX, key.centerY), key.centerY, SystemClock.uptimeMillis()) }
        val text = when (action) {
            is KeyAction.Type -> show(action.char)
            is KeyAction.GoTo -> resources.getString(titleOf(action.page))
            KeyAction.Shift -> resources.getString(
                when (shift) {
                    Shift.State.OFF -> R.string.say_shift
                    Shift.State.ONCE -> R.string.say_shift_on
                    Shift.State.LOCKED -> R.string.say_shift_locked
                },
            )
            KeyAction.Back -> resources.getString(R.string.say_leave_panel)
            KeyAction.Backspace -> resources.getString(R.string.say_backspace)
            KeyAction.Enter -> resources.getString(if (isSearching) R.string.say_done else enterTitle)
            KeyAction.NextLanguage -> resources.getString(R.string.say_language)
            KeyAction.Space -> resources.getString(R.string.say_space).let { if (hasLanguageKey) "$it, $languageLabel" else it }
        }
        val hold = { listener.onHold(join(key)); Unit }
        val (holdText, onHold) = when {
            key.held != null -> key.held.toString() to hold
            key.heldPage != null -> resources.getString(R.string.say_number_pad) to hold
            // twice at once, which is what locks it
            action == KeyAction.Shift && shift != Shift.State.LOCKED -> resources.getString(R.string.say_shift_lock) to { tap(); tap() }
            action == KeyAction.Backspace -> resources.getString(R.string.say_delete_word) to { deleteWord(join(key)); Unit }
            action == KeyAction.Enter && canBeNarrow -> resources.getString(R.string.say_one_hand) to hold
            action == KeyAction.Space -> resources.getString(R.string.say_switch_keyboard) to hold
            action == KeyAction.Type(leftOfSpace) && page == Page.LETTERS -> resources.getString(R.string.say_settings) to hold
            else -> null to null
        }
        val accents = HeldChoices.of(layout, key, isCapital = shift != Shift.State.OFF)?.chars.orEmpty().filter { it != key.held }
        val isRight = layout.isSplit && key.centerX > keysWidth / 2
        return Spoken(
            Triple(action, isRight, "key"),
            RectF(key.left, key.top + keysTop, key.right, key.bottom + keysTop),
            text,
            isKey = true,
            holdText = holdText,
            onHold = onHold,
            more = accents.map { char -> char.toString() to { listener.onPickHeld(join(key), char) } },
        ) {
            giveFeedback(isHold = false)
            tap()
        }
    }

    /** Returns whether the text field allows that. */
    private fun deleteWord(backspace: Key): Boolean {
        if (!listener.onSlideStart(backspace, holdsShift = false)) return false
        listener.onSlide(backspace, 1, 1)
        listener.onSlideEnd(backspace, isCancelled = false)
        return true
    }

    // drawing

    override fun onDraw(canvas: Canvas) {
        painter.drawBackground(canvas, width.toFloat(), height.toFloat())
        if (side != Side.BOTH) drawBeside(canvas)
        canvas.withTranslation(keysLeft) { drawKeys(this) }
    }

    /** Draws the buttons next to narrow keys, measured from the left of the whole keyboard. */
    private fun drawBeside(canvas: Canvas) {
        val left = besideLeft
        val right = besideRight
        for ((side, place) in besideButtons()) {
            if (presses.values.any { it.side == side }) drawPressed(canvas, left, right, place.start, place.endInclusive)
            val icon = when (side) {
                Side.BOTH -> R.drawable.ic_wide
                Side.LEFT -> R.drawable.ic_to_left
                Side.RIGHT -> R.drawable.ic_to_right
            }
            icons.draw(canvas, icon, (left + right) / 2, (place.start + place.endInclusive) / 2, palette.faint)
        }
    }

    private fun drawKeys(canvas: Canvas) {
        if (hasUndo && keepsUndo) drawUndo(canvas)
        val panel = panel
        if (panel != null) {
            panel.draw(canvas, painter, palette)
        } else {
            if (toolButtonWidth > 0) drawToolButton(canvas)
            if (checkWidth > 0) drawCheckButton(canvas)
            if (splitButtonWidth > 0) drawSplitButton(canvas)
            if (panels.isNotEmpty()) drawPanelButton(canvas)
            val hiding = hiding
            val offer = shownOffer
            when {
                hasToolsInStrip || hasLogins -> Unit // these are views of their own
                hiding != null -> drawQuestion(canvas, hiding)
                offer != null -> drawOffer(canvas, offer)
                else -> drawSuggestions(canvas)
            }
        }
        val layout = layout ?: return
        val pressed = presses.values.filter { it.kind != Stroke.Kind.GLIDE }.mapNotNull { it.key }
        val now = AnimationUtils.currentAnimationTimeMillis()
        released.values.removeAll { now - it >= GLOW_MS }
        val shownPage = KeyAction.GoTo(page)
        for (key in layout.keys) {
            val glow = released[key]?.let { 1 - (now - it) / GLOW_MS } ?: 0f
            drawKey(canvas, layout, key, key in pressed || key.action == shownPage, glow)
        }
        if (released.isNotEmpty()) postInvalidateOnAnimation()
        presses.values.lastOrNull { !it.isUsed && it.kind != Stroke.Kind.GLIDE }?.let { press ->
            val choices = press.choices
            when {
                // also in passwords, because nobody could pick without seeing them
                choices != null -> drawChoices(canvas, layout, press.key ?: return@let, choices, press.choice)
                look.showsPopups && !hidesPresses -> drawPopup(canvas, layout, press)
            }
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

    private fun drawToolButton(canvas: Canvas) {
        if (presses.values.any { it.isToolButton }) drawPressed(canvas, undoWidth, leftButtonsWidth)
        val icon = if (hasToolsInStrip) R.drawable.ic_tools_close else R.drawable.ic_tools
        icons.draw(canvas, icon, undoWidth + toolButtonWidth / 2, stripHeight / 2, palette.faint)
    }

    private fun drawPanelButton(canvas: Canvas) {
        val left = keysWidth - panelButtonWidth
        if (presses.values.any { it.isPanelButton }) drawPressed(canvas, left, keysWidth)
        icons.draw(canvas, iconOf(panels.first()), left + panelButtonWidth / 2, stripHeight / 2, palette.faint)
    }

    private fun drawSplitButton(canvas: Canvas) {
        val left = keysWidth - panelButtonWidth - splitButtonWidth
        if (presses.values.any { it.isSplitButton }) drawPressed(canvas, left, left + splitButtonWidth)
        icons.draw(canvas, if (isSplit) R.drawable.ic_join else R.drawable.ic_split, left + splitButtonWidth / 2, stripHeight / 2, palette.faint)
    }

    private fun iconOf(panel: Page) = when (panel) {
        Page.EMOJIS -> R.drawable.ic_emoji
        Page.CHECK -> R.drawable.ic_check_text
        Page.TRANSLATE -> R.drawable.ic_translate
        Page.EDIT -> R.drawable.ic_edit_text
        else -> R.drawable.ic_clipboard
    }

    /** Draws the button that checks the text, or the number of mistakes with the wavy line that spell checkers use. */
    private fun drawCheckButton(canvas: Canvas) {
        val left = keysWidth - rightButtonsWidth
        if (presses.values.any { it.isCheck }) drawPressed(canvas, left, left + checkWidth)
        if (mistakes == 0) return icons.draw(canvas, R.drawable.ic_check_text, left + checkWidth / 2, stripHeight / 2, palette.faint)
        label.color = palette.text
        label.typeface = MEDIUM
        label.textSize = 17 * textUnit
        val x = left + checkWidth / 2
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

    /** Highlights a button that is not a key, or a part of the strip above the keys. */
    private fun drawPressed(canvas: Canvas, left: Float, right: Float, top: Float = 0f, bottom: Float = stripHeight) {
        fill.color = palette.pressed
        bounds.set(left, top, right, bottom)
        bounds.inset(4 * density, 4 * density)
        val corner = look.shape.corner * density
        canvas.drawRoundRect(bounds, corner, corner, fill)
    }

    private fun drawSuggestions(canvas: Canvas) {
        val pressed = presses.values.mapNotNull { press -> press.suggestion.takeIf { press.key == null } }
        val (order, edges, scales) = strip.run { Triple(order, edges, scales) }
        for ((slot, index) in order.withIndex()) {
            val word = suggestions.getOrNull(index) ?: continue
            val left = edges[slot]
            val slotWidth = edges[slot + 1] - left
            if (slot > 0 && order[slot - 1] in suggestions.indices) drawDivider(canvas, left)
            if (index in pressed) drawPressed(canvas, left, left + slotWidth)
            label.color = when {
                index != 0 -> palette.faint
                showsCorrection -> palette.accentText
                else -> palette.text
            }
            styleSuggestion(index)
            label.textSize *= scales[slot]
            val space = slotWidth - SUGGESTION_MARGIN * density
            // what a shortcut stands for is known by its beginning
            val cut = if (' ' in word || '\n' in word) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
            canvas.drawCentered(fit(textOfSuggestion(index), space, cut, WordPlaces.SMALLEST / scales[slot]), left + slotWidth / 2, stripHeight / 2, label)
        }
    }

    /** Makes the [label] a little smaller if [text] is wider than [space], and returns what of it is to be drawn. */
    private fun fit(text: String, space: Float, cut: TextUtils.TruncateAt, smallest: Float = WordPlaces.SMALLEST): String {
        // A little smaller is easier to read than a gap in the word. Letters are not exactly as wide as computed.
        label.textSize *= (SAFE_WIDTH * space / label.measureText(text)).coerceIn(smallest, 1f)
        return TextUtils.ellipsize(text, label, space, cut).toString()
    }

    /** Draws a short line between two suggestions, to show where one ends. */
    private fun drawDivider(canvas: Canvas, x: Float) {
        fill.color = ColorUtils.setAlphaComponent(palette.faint, DIVIDER_ALPHA)
        canvas.drawRect(x - density / 2, stripHeight / 2 - 9 * density, x + density / 2, stripHeight / 2 + 9 * density, fill)
    }

    /** Draws a text to paste like a key, so that nobody takes it for a word that is suggested. */
    private fun drawOffer(canvas: Canvas, choice: PasteChoice) {
        val left = leftButtonsWidth
        val right = keysWidth - rightButtonsWidth
        val closeLeft = right - CLOSE_WIDTH * density
        val press = presses.values.find { it.offer != null }
        bounds.set(left, 0f, right, stripHeight)
        bounds.inset(4 * density, 6 * density)
        val y = stripHeight / 2 + painter.drawKey(canvas, bounds, KeyKind.LETTER, press?.isClosing == false, density)
        icons.draw(canvas, R.drawable.ic_clipboard, left + 24 * density, y, palette.accentText)
        label.color = if (choice.isSecret) palette.faint else palette.text
        label.typeface = Typeface.DEFAULT
        label.textSize = 15 * textUnit
        val text = if (choice.isSecret) resources.getString(R.string.clipboard_secret) else choice.preview
        val start = left + 42 * density
        val shown = TextUtils.ellipsize(text, label, closeLeft - start, TextUtils.TruncateAt.END).toString()
        label.textAlign = Paint.Align.LEFT
        canvas.drawCentered(shown, start, y, label)
        label.textAlign = Paint.Align.CENTER
        val x = (closeLeft + right) / 2 - 2 * density
        if (press?.isClosing == true) {
            fill.color = palette.pressed
            canvas.drawCircle(x, y, 16 * density, fill)
        }
        icons.draw(canvas, R.drawable.ic_remove, x, y, palette.faint)
    }

    /** Asks whether to hide [word], in place of the suggestions. */
    private fun drawQuestion(canvas: Canvas, word: String) {
        val middle = answerEdge
        val answers = listOf(resources.getString(R.string.hide_word, word) to leftButtonsWidth..middle, resources.getString(R.string.hide_word_not) to middle..keysWidth - rightButtonsWidth)
        for ((index, answer) in answers.withIndex()) {
            val (text, place) = answer
            val isYes = index == 0
            if (presses.values.any { it.isAnswer && it.isYes == isYes }) drawPressed(canvas, place.start, place.endInclusive)
            label.color = if (isYes) palette.accentText else palette.faint
            label.typeface = MEDIUM
            label.textSize = 17 * textUnit
            val space = place.endInclusive - place.start - 12 * density
            canvas.drawCentered(fit(text, space, TextUtils.TruncateAt.MIDDLE), (place.start + place.endInclusive) / 2, stripHeight / 2, label)
        }
    }

    private fun drawKey(canvas: Canvas, layout: KeyboardLayout, key: Key, isPressed: Boolean, glow: Float) {
        val action = key.action
        bounds.set(key.left, key.top + keysTop, key.right, key.bottom + keysTop)
        painter.inset(bounds, density)
        // capitals until further notice should not go unnoticed
        val kind = if (action == KeyAction.Shift && shift == Shift.State.LOCKED) KeyKind.ENTER else action.kind
        val x = key.centerX
        val y = key.centerY + keysTop + painter.drawKey(canvas, bounds, kind, isPressed, density, glow)
        val color = painter.labelColor(kind, isPressed)
        when (action) {
            is KeyAction.Type -> {
                label.color = color
                label.typeface = Typeface.DEFAULT
                // where that would cover the letter, the letter is more important
                val held = key.held?.takeIf { look.showsHeld && bounds.width() >= LEAST_FOR_HELD * density }
                // smaller on narrow keys, to leave the corner to what is held
                val widest = (WIDEST_LETTER * textScale).coerceAtMost(WIDEST_LARGE_LETTER)
                val most = if (held == null) MOST_OF_ROW else MOST_BELOW_HELD
                // more space than usual between the keys leaves less to the letters
                val spaceX = (key.right - key.left - bounds.width() - USUAL.keyGap * density).coerceAtLeast(0f)
                val spaceY = (key.bottom - key.top - bounds.height() - USUAL.rowGap * density).coerceAtLeast(0f)
                label.textSize = minOf(
                    (layout.rowHeight - spaceY) * (0.42f * textScale).coerceAtMost(most), 24 * textUnit, (key.right - key.left - spaceX) * widest,
                )
                // a large letter moves out of the way
                val down = if (held == null) 0f else (label.textSize - 24 * density).coerceAtLeast(0f) * 0.4f
                canvas.drawCentered(show(action.char), x, y + down, label)
                held?.let {
                    label.color = palette.faint
                    label.textSize = 10 * density * (1 + (textScale - 1) * HELD_GROWTH)
                    val inset = if (look.shape == KeyShape.ROUND) 9 else 7
                    canvas.drawCentered(it.toString(), bounds.right - inset * density, bounds.top + 9 * density, label)
                }
            }
            is KeyAction.GoTo -> if (action.page.isPanel) {
                icons.draw(canvas, iconOf(action.page), x, y, color)
            } else {
                label.color = color
                label.typeface = MEDIUM
                drawName(canvas, nameOf(action.page), x, y)
                if (key.heldPage != null && look.showsHeld && hasRoomForPadHint) drawPadHint(canvas)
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
                drawName(canvas, backLabel, x, y)
            }
            KeyAction.Backspace -> icons.draw(canvas, R.drawable.ic_backspace, x, y, color)
            KeyAction.Enter -> icons.draw(canvas, if (isSearching) R.drawable.ic_done else enterIcon, x, y, color)
            KeyAction.NextLanguage -> icons.draw(canvas, R.drawable.ic_language, x, y, color)
            KeyAction.Space -> if (page.isPad) {
                icons.draw(canvas, R.drawable.ic_space, x, y, color)
            } else if (hasLanguageKey) {
                label.color = palette.faint
                label.typeface = Typeface.DEFAULT
                drawName(canvas, languageLabel, x, y)
            }
        }
    }

    /** Draws what the key in [bounds] says if it is not a letter, smaller if it has no room. */
    private fun drawName(canvas: Canvas, name: String, x: Float, y: Float) {
        label.textSize = 14 * textUnit
        val room = bounds.width() - 2 * NAME_MARGIN * density
        label.textSize *= (room / label.measureText(name)).coerceAtMost(1f)
        canvas.drawCentered(name, x, y, label)
    }

    private val hasRoomForPadHint get() = bounds.width() >= LEAST_BESIDE_PAD * density || bounds.height() >= LEAST_BELOW_PAD * density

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
        canvas.saveLayerAlpha(-keysLeft, 0f, width - keysLeft, height.toFloat(), TRAIL_ALPHA)
        for (index in path.lastIndex downTo 1) {
            val fresh = 1 - (now - path[index].timeMs) / TRAIL_MS
            if (fresh <= 0) break
            trail.strokeWidth = 7 * fresh * density
            val (from, to) = path[index - 1] to path[index]
            canvas.drawLine(from.x, from.y + keysTop, to.x, to.y + keysTop, trail)
        }
        canvas.restore()
    }

    private fun drawPopup(canvas: Canvas, layout: KeyboardLayout, press: Press) {
        val key = press.key ?: return
        if ((hasLogins || hasToolsInStrip) && key.top == 0f) return // it would be behind them
        val typed = (key.action as? KeyAction.Type)?.char ?: return
        val char = if (press.kind == Stroke.Kind.FLICK) key.held ?: typed else typed
        val halfWidth = layout.rowHeight * 0.45f
        val x = key.centerX.coerceIn(halfWidth + 2 * density, keysWidth - halfWidth - 2 * density)
        drawBubble(canvas, layout, key, x - halfWidth, x + halfWidth)
        label.color = palette.text
        label.typeface = Typeface.DEFAULT
        label.textSize = min(28 * textUnit, bounds.height() * 0.8f)
        canvas.drawCentered(show(char), x, bounds.centerY(), label)
    }

    /** Draws the background of what is shown above [key], and leaves its place in [bounds]. */
    private fun drawBubble(canvas: Canvas, layout: KeyboardLayout, key: Key, left: Float, right: Float) {
        val height = min(layout.rowHeight, stripHeight + 6 * density)
        val bottom = key.top + keysTop - 2 * density
        bounds.set(left, (bottom - height).coerceAtLeast(0f), right, bottom)
        fill.color = palette.popup
        fill.setShadowLayer(3 * density, 0f, density, 0x55000000)
        val corner = min(look.shape.corner, POPUP_CORNER) * density
        canvas.drawRoundRect(bounds, corner, corner, fill)
        fill.clearShadowLayer()
    }

    /** Shows what [key] offers while it is held, with the [chosen] one marked. */
    private fun drawChoices(canvas: Canvas, layout: KeyboardLayout, key: Key, choices: HeldChoices, chosen: Int) {
        val half = choices.width / 2
        val ends = listOf(choices.centerOf(0), choices.centerOf(choices.chars.lastIndex))
        drawBubble(canvas, layout, key, (ends.min() - half).coerceAtLeast(0f), (ends.max() + half).coerceAtMost(keysWidth))
        val y = bounds.centerY()
        val top = bounds.top
        val bottom = bounds.bottom
        for ((index, char) in choices.chars.withIndex()) {
            val x = choices.centerOf(index)
            if (index == chosen) {
                fill.color = palette.accent
                bounds.set(x - half, top, x + half, bottom)
                bounds.inset(2 * density, 4 * density)
                val corner = min(look.shape.corner, POPUP_CORNER) * density
                canvas.drawRoundRect(bounds, corner, corner, fill)
            }
            label.color = if (index == chosen) palette.onAccent else palette.text
            label.typeface = Typeface.DEFAULT
            label.textSize = min(22 * textUnit, choices.width * 0.8f)
            canvas.drawCentered(char.toString(), x, y, label)
        }
    }

    private fun show(char: Char) = if (shift == Shift.State.OFF) char.toString() else char.toCapital().toString()

    private fun nameOf(page: Page) = when (page) {
        Page.SYMBOLS -> "?123"
        Page.MORE_SYMBOLS -> "=\\<"
        else -> if (language == Language.RUSSIAN) "АБВ" else "ABC"
    }

    private companion object {
        val USUAL = Look()

        // sizes in dp
        const val STRIP_HEIGHT = 48
        const val BUTTON_WIDTH = 48

        /** The arrow for the tools gets less, so that the suggestions keep their room. */
        const val TOOL_BUTTON_WIDTH = 30
        const val CLOSE_WIDTH = 44

        /** The least that a suggestion needs, which is as much as most words take. */
        const val LEAST_SLOT = 60

        /** The least width of a suggestion that fingers hit, and what each has around its word. */
        const val LEAST_TAP = 40
        const val SUGGESTION_MARGIN = 12

        /** Letters are not exactly as wide as computed. */
        const val SAFE_WIDTH = 0.97f
        const val BOTTOM_PADDING = 4

        /** The width of the buttons above keys that are not [LEAST_WIDE], to leave more to the suggestions. */
        const val NARROW_BUTTON_WIDTH = 40
        const val LEAST_WIDE = 350

        /** The height of the buttons next to narrow keys. */
        const val BESIDE_HEIGHT = 64

        /** How much of the width narrow keys take, and the most they take on a wide screen. */
        const val NARROW = 0.78f
        const val MOST_NARROW = 340

        /** The most that a column of split keys takes, so that thumbs reach all of a half, and the least between the halves. */
        const val WIDEST_SPLIT_KEY = 52
        const val LEAST_GAP = 90
        const val NAME_MARGIN = 1.5f

        /** The least width of a key that has room for what is held next to its letter. */
        const val LEAST_FOR_HELD = 24

        /** The least size of a key with room for the tiny number pad, either next to its name or above it. */
        const val LEAST_BESIDE_PAD = 48
        const val LEAST_BELOW_PAD = 42
        const val POPUP_CORNER = 12f
        const val SLIDE_SLACK = 8

        const val LANDSCAPE_SCALE = 40f / 54

        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 50L

        /** How many letters a held backspace deletes before it goes on by words, and how often then. */
        const val LETTERS_BEFORE_WORDS = 30
        const val WORD_REPEAT_MS = 200L

        /** Slow enough to stop in time, because a step can be a whole word. */
        const val UNDO_REPEAT_MS = 250L
        const val DIMMED_ALPHA = 90
        const val DIVIDER_ALPHA = 70
        const val GLOW_MS = 140f

        /** The most of the width of a key that the size of its letter can be. */
        const val WIDEST_LETTER = 0.68f
        const val WIDEST_LARGE_LETTER = 0.95f

        /** The same for the height of a row, and for the letter below what is held. */
        const val MOST_OF_ROW = 0.6f
        const val MOST_BELOW_HELD = 0.56f

        /** How much what is held grows with the letters. It has little room in its corner. */
        const val HELD_GROWTH = 0.6f

        const val MOST_MISTAKES = 99
        const val MISTAKE_ON_LIGHT = 0xFFC5221F.toInt()
        const val MISTAKE_ON_DARK = 0xFFF28B82.toInt()

        const val TRAIL_MS = 450f
        const val TRAIL_ALPHA = 170

        /** Leaves the volume to Android, which also keeps the sounds off on a muted phone. */
        const val SYSTEM_VOLUME = -1f

        val STRIP_ORDER = listOf(1, 0, 2)
        val SHORT_STRIP_ORDER = listOf(1, 0)
        val SPLIT_STRIP_ORDER = listOf(0, 2, 1)

        /** Where the places of two suggestions begin and end that are too long for any size. */
        val SHORT_SLOT_EDGES = listOf(0f, 0.43f, 1f)

        /** How much of the room for suggestions the button takes that hides one. The rest is for keeping it. */
        const val YES_SHARE = 2 / 3f
        val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
}
