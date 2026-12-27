// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Intent
import android.graphics.Paint
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputMethodManager
import android.os.Process
import androidx.annotation.RequiresApi
import io.github.cyberowl7.flickwort.typing.Background
import io.github.cyberowl7.flickwort.typing.Capitals
import io.github.cyberowl7.flickwort.typing.ClipOffer
import io.github.cyberowl7.flickwort.typing.Emoji
import io.github.cyberowl7.flickwort.typing.EmojiFinder
import io.github.cyberowl7.flickwort.typing.EmojiGroup
import io.github.cyberowl7.flickwort.typing.Key
import io.github.cyberowl7.flickwort.typing.KeyAction
import io.github.cyberowl7.flickwort.typing.KeyTarget
import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.LanguageLock
import io.github.cyberowl7.flickwort.typing.Learner
import io.github.cyberowl7.flickwort.typing.OwnField
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.PathPoint
import io.github.cyberowl7.flickwort.typing.RecentEmojis
import io.github.cyberowl7.flickwort.typing.Shift
import io.github.cyberowl7.flickwort.typing.Spacing
import io.github.cyberowl7.flickwort.typing.Touch
import io.github.cyberowl7.flickwort.typing.TypingSession
import io.github.cyberowl7.flickwort.typing.readEmojis
import io.github.cyberowl7.flickwort.typing.toCapital
import java.util.concurrent.Executors

/** The keyboard, as Android sees it. */
class FlickwortService : InputMethodService(), KeyboardView.Listener {
    private val preferences by lazy { Preferences(this) }
    private val store by lazy { EngineStore.of(this) }
    private val memory by lazy { WordMemory.of(this) }
    private val shortcuts by lazy { ShortcutMemory.of(this) }
    private val report by lazy { ReportMemory.of(this) }
    private val mainThread = Handler(Looper.getMainLooper())
    private val shift = Shift()

    private var languages = listOf(Language.ENGLISH)
    private var language = Language.ENGLISH

    /** What the user writes in, if Flickwort finds that out. The keys stay those of [language], which can be another one. */
    private val lock = LanguageLock()

    /** The only language that counts, or null while a word can be in any of them. */
    private val spoken: Language?
        get() = when (preferences.languageChoice) {
            LanguageChoice.FOUND -> lock.language?.takeIf { it in engines }
            LanguageChoice.MIXED -> null
            LanguageChoice.PICKED -> language
        }

    /** The engines of all [languages] that are ready, so that switching takes no time. */
    private val engines = HashMap<Language, NativeEngine>()
    private val requested = HashSet<Language>()
    private val loader = Executors.newSingleThreadExecutor()
    private val engine get() = engines[language]

    /** Where the engine works while the keys go on. */
    private val thinker = Executors.newSingleThreadExecutor { work ->
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) // the next key may need the answer
            work.run()
        }
    }
    private val background = object : Background {
        override fun run(work: Runnable, then: () -> Unit) = thinker.execute {
            work.run()
            mainThread.post(then)
        }

        override fun onSuggestions() = showSuggestions()
        override fun onDraft() = showDraft()
        override fun onTyped() = refresh()
    }
    private var isDestroyed = false

    /** The text that was last searched for its language. */
    private var judged: String? = null

    /** Null until it is loaded. */
    private var marks: NativeMarks? = null
    private var commas: NativeCommas? = null

    private val clipboard by lazy { Clipboard(this, { preferences.remembersClips }, { preferences.offersClips }, ::onCopied) }

    /** A text that was just copied, until the user pastes it or types something else. */
    private var offer: PasteChoice? = null

    /** The type of the text field that it was looked for in. */
    private var offeredType = InputType.TYPE_NULL
    private val endOffer = Runnable { dropOffer() }

    /** The emojis that this phone can show. Empty until they are loaded. */
    private var emojis: List<EmojiGroup> = emptyList()
    private val storedEmojis by lazy { StoredText(this, "recent_emojis.txt") }

    /** Null as long as the stored ones can't be read. */
    private var recentEmojis: RecentEmojis? = null

    /** Null until someone opens the emojis, because most of the time nobody searches. */
    private var emojiFinder: EmojiFinder? = null
    private var wantsFinder = false

    /** The emoji search, while it is open. */
    private var search: EmojiSearch? = null

    /** Typing in the emoji search. */
    private class EmojiSearch(val field: OwnField, val session: TypingSession, val recent: List<String>) {
        /** What the emojis on the screen were found for, or null if there are none yet. */
        var shown: String? = null
        var found: List<Emoji>? = null
    }

    /** Whether the app asks to remember nothing, for example in private tabs. */
    private var isPrivate = false

    /** Whether the phone was locked when the last text field was opened. Then nothing may tell what its owner writes. */
    private var isLocked = false

    /** Looks for mistakes, with the current language first. */
    private val proofreader by lazy {
        Proofreader(this) { languages.sortedByDescending { it == (spoken ?: language) }.mapNotNull(engines::get) }
    }

    /** Whether the review began at the end of the text, so that the cursor goes back there after it. */
    private var reviewsFromEnd = false
    private var keyboard: KeyboardView? = null
    private var draftPopup: DraftPopup? = null
    private var logins: LoginStrip? = null
    private var letters: KeyboardLayout? = null

    private var rules = FieldRules.of(InputType.TYPE_NULL)
    private var enterAction = EnterAction.KEY_PRESS

    /** The text field, or null if the app only takes key presses. */
    private var target: ConnectionTarget? = null
    private var keyTarget: KeyTarget? = null
    private var session: TypingSession? = null

    /** Where the keys type: in the text field, or in the emoji search. */
    private val typing get() = search?.session ?: session

    override fun onCreate() {
        super.onCreate()
        memory.load()
        shortcuts.load()
        report.load()
        memory.listen(useLearnedWords)
        preferences.listen(showPreferences)
        applyLanguages()
        clipboard.start()
        loader.execute(::loadMarks)
        loader.execute(::loadEmojis)
    }

    /** Settings can change while the keyboard is open below them. */
    private val showPreferences: () -> Unit = {
        keyboard?.let(::applyPreferences)
        useLock()
        useHabits()
        clipboard.update()
        if (!preferences.offersClips) dropOffer()
    }

    private val useLearnedWords = {
        engines.values.forEach(::teach)
        useHabits()
    }

    private fun teach(engine: NativeEngine) {
        engine.setLearned(memory.words)
        engine.setHidden(unofferedWords(memory.words, memory.hidden, isLocked))
    }

    /**
     * Lets what the user writes decide what is offered, unless they don't want that, this is no text field for prose, or
     * someone else may be typing on the locked phone.
     */
    private fun useHabits() {
        val habits = memory.habits.takeIf { rules.isProse && preferences.offersNext && !isLocked }
        engines.values.forEach { it.habits = habits }
    }

    private val learner by lazy {
        object : Learner by memory {
            override fun study(text: String, words: List<String>) = memory.study(engines.values.toList(), text, words)
        }
    }

    /** Follows the language settings: loads the words that are needed, shows the right keys and goes on typing. */
    private fun applyLanguages() {
        val oldLanguage = language
        languages = preferences.languages
        language = preferences.language
        // the current one first, because it is needed right away
        (listOf(language) + languages).filter(requested::add).forEach(::load)
        val unused = requested - languages.toSet()
        requested -= unused
        val closing = unused.filter { engines.remove(it) != null }
        connectEngines()
        keyboard?.let(::showLanguage)
        if (language != oldLanguage) switchSessions()
        // only now, because the session has used the old engine until here
        closing.forEach(store::giveBack)
    }

    /** Goes on with the engine of the current language. */
    private fun switchSessions() {
        session?.switchTo(engine, letters)
        search?.session?.switchTo(engine, letters)
    }

    /** Lets only the language that is [spoken] answer, or all of them. The current one always says where the letters are. */
    private fun connectEngines() {
        val spoken = spoken
        for ((language, engine) in engines) {
            val all = listOf(engine) + (languages - language).mapNotNull(engines::get)
            engine.speakers = if (spoken == null) all else listOf(engines[spoken] ?: engine)
            engine.resting = all - engine.speakers.toSet()
        }
    }

    /** The user goes on in the same words, but other languages may count from now on. */
    private fun useLock() {
        val before = engine?.speakers
        connectEngines()
        keyboard?.let(::showLanguage)
        if (engine?.speakers == before) return
        session?.changeLanguages()
        search?.session?.changeLanguages()
    }

    private fun showLanguage(view: KeyboardView) {
        val shown = spoken?.let(::listOf) ?: languages
        view.setLanguage(language, switches = languages.size > 1, label = shown.joinToString(" · ") { it.ownName })
    }

    /** Finds out which language the user writes in, unless that is known already. */
    private fun findLanguage() {
        if (preferences.languageChoice != LanguageChoice.FOUND || languages.size < 2) return
        val text = lock.text?.takeIf { it != judged } ?: return
        judged = text
        val asked = languages.mapNotNull { language -> engines[language]?.let { language to it } }
        if (asked.size < languages.size) return
        thinker.execute {
            val found = NativeEngine.settled(asked.map { it.second }, text) ?: return@execute
            val language = asked.first { it.second == found }.first
            mainThread.post {
                // the words can have changed since, but it is still the same language unless the keyboard was closed
                if (!isDestroyed && language in languages && lock.settle(language)) {
                    useLock()
                    refresh()
                }
            }
        }
    }

    /** The user has pressed the language key: the next one after the one that they had until now. */
    private fun nextLanguage() {
        val next = languages[(languages.indexOf(spoken ?: language) + 1) % languages.size]
        lock.pick(next)
        useLock() // the keys may be the right ones already
        preferences.language = next
        keyboard?.show(Page.LETTERS)
        applyLanguages()
    }

    private fun load(language: Language) = loader.execute {
        val loaded = store.borrow(language) ?: return@execute // typing works without suggestions
        mainThread.post { useEngine(language, loaded) }
    }

    private fun useEngine(language: Language, loaded: NativeEngine) {
        // the language can have been turned off, or off and on again, since loading began
        if (isDestroyed || language !in requested || language in engines) return store.giveBack(language)
        engines[language] = loaded
        teach(loaded)
        useHabits()
        letters?.let(::onLayout)
        connectEngines()
        if (language == this.language) switchSessions()
        refresh()
    }

    private fun loadMarks() {
        val (loadedMarks, loadedCommas) = try {
            assets.openFd("marks.bin").use(::NativeMarks) to assets.openFd("commas.bin").use(::NativeCommas)
        } catch (error: Exception) {
            Log.e(TAG, "no question marks and commas", error)
            return
        } catch (error: UnsatisfiedLinkError) {
            Log.e(TAG, "no question marks and commas", error)
            return
        }
        mainThread.post {
            if (isDestroyed) {
                loadedMarks.close()
                loadedCommas.close()
            } else {
                marks = loadedMarks
                commas = loadedCommas
            }
        }
    }

    override fun onDestroy() {
        isDestroyed = true
        session?.leave()
        report.store()
        session = null
        memory.stopListening(useLearnedWords)
        preferences.stopListening(showPreferences)
        loader.shutdown()
        thinker.shutdown()
        proofreader.close()
        clipboard.stop()
        mainThread.removeCallbacks(endOffer)
        engines.keys.forEach(store::giveBack)
        engines.clear()
        marks?.close()
        marks = null
        commas?.close()
        commas = null
        super.onDestroy()
    }

    // the window

    override fun onCreateInputView(): View {
        endSearch()
        val view = KeyboardView(this, this)
        draftPopup?.hide()
        draftPopup = DraftPopup(view)
        // before Android 11, the window leaves room for the navigation bar itself
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.window?.setDecorFitsSystemWindows(false)
            view.setOnApplyWindowInsetsListener { _, insets ->
                // with gesture navigation, Android counts its bar with the arrow and the keyboard button as a caption bar,
                // which is taller than the navigation bar
                view.setBottomInset(insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.captionBar()).bottom)
                insets
            }
        }
        keyboard = view
        applyPreferences(view)
        showLanguage(view)
        val frame = KeyboardFrame(view)
        logins = frame.logins
        return frame
    }

    private fun applyPreferences(view: KeyboardView) {
        val look = preferences.look
        val isDark = look.brightness.isDark(resources.configuration)
        view.setLook(look, isDark)
        view.vibrates = preferences.vibrate
        view.clicks = preferences.clicks
        view.holdTime = preferences.holdTime
        view.gestures = preferences.gestures.let { it.copy(glides = it.glides && rules.glides) }
        val window = window.window ?: return
        @Suppress("DEPRECATION") // still needed before Android 15
        window.navigationBarColor = view.palette.backgroundEnd
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val lightBars = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (isDark) 0 else lightBars, lightBars)
            val bar = WindowInsets.Type.captionBar()
            if (look.hidesBar && Look.CAN_HIDE_BAR) window.insetsController?.hide(bar) else window.insetsController?.show(bar)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isDark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /** Never cover the app with a big text box in landscape. */
    override fun onEvaluateFullscreenMode() = false

    // the text field

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        startSession(attribute)
    }

    private fun startSession(info: EditorInfo) {
        rules = FieldRules.of(info.inputType)
        val wasLocked = isLocked
        isLocked = isPhoneLocked(this)
        if (isLocked != wasLocked) useLearnedWords() else useHabits()
        enterAction = if (rules.wantsKeyPresses) EnterAction.KEY_PRESS else EnterAction.of(info.imeOptions, rules.isMultiLine)
        target = if (rules.wantsKeyPresses) null else ConnectionTarget(info, { currentInputConnection }, ::sendDownUpKeyEvents)
        keyTarget = if (rules.wantsKeyPresses) keyTarget() else null
        proofreader.startField()
        keyboard?.mistakes = 0
        session?.leave()
        // some apps ask not to learn from what is typed, for example in private tabs
        isPrivate = info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        val maySeeWords = rules.isProse && !isPrivate && !isLocked
        session = TypingSession(
            target ?: keyTarget ?: return,
            engine,
            rules.suggests,
            corrects = { rules.corrects && preferences.corrects },
            makesPeriods = { rules.isProse && preferences.doubleSpacePeriod },
            learner = learner.takeIf { maySeeWords },
            wantsCapital = ::wantsCapitalAfter,
            remembersSteps = !rules.isPassword && !rules.wantsKeyPresses,
            offersNext = { rules.isProse && preferences.offersNext },
            isQuestion = ::isQuestion,
            missingCommas = ::missingCommas,
            letters = { letters },
            glides = rules.glides,
            spacing = rules.spacing,
            background = background,
            // like the clipboard, they are nobody's business while the phone is locked
            shortcuts = { if (isLocked) null else shortcuts.expand(it) },
            expands = { rules.isProse },
            reporter = report.takeIf { maySeeWords && preferences.keepsReport },
            language = lock.takeIf { rules.isProse },
        )
    }

    /** Whether a period behind [text] becomes a question mark. On the number pad it belongs to a number. */
    private fun isQuestion(text: String) = rules.corrects && preferences.choosesMarks &&
        keyboard?.page != Page.NUMBER_PAD && marks?.isQuestion(text) == true

    /** Where commas belong in [text], if the user wants them and words may be changed here. */
    private fun missingCommas(text: String) =
        if (rules.corrects && preferences.addsCommas) commas?.missing(text).orEmpty() else emptyList()

    private fun keyTarget() = KeyTarget(
        write = { currentInputConnection?.commitText(it, 1) },
        pressBackspace = { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) },
        pressArrow = { isLeft -> sendDownUpKeyEvents(if (isLeft) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT) },
    )

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        memory.load() // the phone may have been unlocked since
        shortcuts.load()
        report.load()
        val view = keyboard ?: return
        applyPreferences(view)
        applyLanguages()
        clipboard.update()
        if (recentEmojis == null) recentEmojis = storedEmojis.read()?.let(::RecentEmojis)
        view.panels = panels()
        view.backLabel = if (rules.page == Page.LETTERS) "ABC" else "123"
        view.hidesPresses = rules.isPassword
        view.hasUndo = !rules.isPassword && !rules.wantsKeyPresses
        view.enterIcon = enterAction.icon
        // an app can restart typing at any moment, which should not take the user back to the letters
        if (!restarting || !rules.takesEmojis) endSearch()
        if (!restarting || view.page.isFor(rules.page).not()) {
            shift.reset()
            view.show(rules.page, rules.leftOfSpace)
        }
        session?.start()
        // Not when the app only restarts typing, because the user may have gone on without it. Browsers also say that when
        // the user goes from one field of a website to another.
        if (!restarting || info.inputType != offeredType) findOffer()
        offeredType = info.inputType
        refresh()
    }

    /** Whether this page can be on screen in a text field that starts with [first]. */
    private fun Page.isFor(first: Page) =
        this == first || isPanel && this in panels() || this in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS) || first == Page.LETTERS && this == Page.NUMBER_PAD

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        keyboard?.cancelPresses()
        draftPopup?.hide()
        endSearch()
        session?.finish()
        report.store()
        proofreader.cancel()
    }

    /** The next text can be in another language. */
    override fun onWindowHidden() {
        super.onWindowHidden()
        lock.release()
        judged = null
        useLock()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        logins?.clear()
        session?.leave()
        report.store()
        session = null
        target = null
        keyTarget = null
    }

    // the user's password manager, since Android 11

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest {
        val look = preferences.look
        return LoginStrip.request(this, look.palette(this, look.brightness.isDark(resources.configuration)))
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        logins?.show(response.inlineSuggestions) ?: return false
        return true
    }

    override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, composingStart: Int, composingEnd: Int) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, composingStart, composingEnd)
        if (target?.onSelection(oldStart, oldEnd, start, end) != true) return
        session?.finish()
        if (start == end) session?.revisit()
        refresh()
    }

    /** Shows what follows from the text before the cursor. */
    private fun refresh() {
        if (typing?.isWaiting == true) return // the text will change in a moment, and this comes again
        if (search != null) return showSearch()
        shift.follow(wantsCapital())
        val view = keyboard ?: return
        view.shift = shift.state
        showSuggestions()
        view.canUndo = session?.canUndo == true
        findLanguage()
        countMistakes()
    }

    private fun showSuggestions() {
        val view = keyboard ?: return
        view.suggestions = session?.suggestions.orEmpty()
        view.showsCorrection = session?.correction != null
        // someone could look at the screen, and what goes into a password field is most likely a password
        view.offer = offer?.takeIf(::isWelcome)?.let { if (rules.isPassword) it.copy(isSecret = true) else it }
    }

    private val checksSpelling get() = preferences.checksEverywhere && rules.checksSpelling

    /** Shows how many mistakes there are, once the user pauses. */
    private fun countMistakes() {
        if (!checksSpelling) {
            proofreader.cancel()
            keyboard?.mistakes = 0
            return
        }
        // the selected mistake is the next answer
        if (session?.isReviewing == true) return
        proofreader.check(waits = true, read = { target?.wholeText() }) { whole, mistakes ->
            // the last word may not be finished
            keyboard?.mistakes = mistakes.count { !(session?.isInWord == true && it.end == whole.offset + whole.cursor) }
        }
    }

    override fun onReview() {
        val target = target ?: return
        val session = session ?: return
        if (session.isReviewing) {
            proofreader.keep(target.selectedText())
        } else {
            session.finish()
            reviewsFromEnd = target.wholeText().let { it != null && it.cursor == it.text.length }
        }
        reviewNext()
    }

    /** Selects the next mistake after the cursor, or the first one if there are none left behind it. */
    private fun reviewNext() = proofreader.check(waits = false, read = { target?.wholeText() }) { whole, mistakes ->
        val session = session ?: return@check
        val cursor = whole.offset + whole.cursor
        val next = mistakes.find { it.start >= cursor } ?: mistakes.firstOrNull()
        keyboard?.mistakes = mistakes.size
        if (next != null) {
            session.review(next.start, next.end, next.suggestions)
        } else if (reviewsFromEnd) {
            session.endReview(whole.offset + whole.text.length)
        } else {
            session.endReview(cursor)
        }
        refresh()
    }

    private fun wantsCapital(): Boolean {
        val inputType = capitalizedType() ?: return false
        return currentInputConnection?.getCursorCapsMode(inputType).let { it != null && it != 0 }
    }

    /** The same for a [text] that is not in the text field yet. */
    private fun wantsCapitalAfter(text: String): Boolean {
        val inputType = capitalizedType() ?: return false
        return TextUtils.getCapsMode(text, text.length, inputType and CAPITAL_FLAGS) != 0
    }

    /** The type of the text field, if capitals can come by themselves there. */
    private fun capitalizedType() = currentInputEditorInfo?.inputType?.takeIf {
        preferences.capitalizes && it and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
    }

    // the keys

    override fun onLayout(layout: KeyboardLayout) {
        if (layout.page != Page.LETTERS) return
        val hasMoved = letters.let { it != null && it.width != layout.width }
        letters = layout
        engines.values.forEach { it.setKeyboard(layout.keys, layout.columnWidth, layout.rowHeight) }
        if (hasMoved) {
            session?.moveKeys(layout)
            search?.session?.moveKeys(layout)
        }
    }

    override fun onSide(side: Side) {
        preferences.look = preferences.look.copy(side = side)
    }

    override fun onTap(key: Key, x: Float, y: Float, timeMs: Long) {
        val session = typing ?: return
        if (key.action is KeyAction.Type || key.action == KeyAction.Space || key.action == KeyAction.Enter) skipOffer()
        session.settle() // what the last key did can change whether this one types a capital
        when (val action = key.action) {
            is KeyAction.Type -> type(session, action.char, x, y, timeMs)
            is KeyAction.GoTo -> if (action.page.isPanel) openPanel(action.page) else keyboard?.show(action.page)
            KeyAction.Back -> keyboard?.show(rules.page)
            KeyAction.NextLanguage -> nextLanguage()
            KeyAction.Shift -> {
                shift.tap(timeMs)
                keyboard?.shift = shift.state
                return // the user's choice comes before the text field's
            }
            KeyAction.Backspace -> session.backspace()
            KeyAction.Space -> {
                session.space(timeMs, x, y)
                // numbers often come in groups, so the pad stays
                if (rules.page == Page.LETTERS && keyboard?.page != Page.NUMBER_PAD) keyboard?.show(Page.LETTERS)
            }
            KeyAction.Enter -> if (search != null) pickFirst() else enter(session)
        }
        refresh()
    }

    private fun type(session: TypingSession, char: Char, x: Float, y: Float, timeMs: Long) {
        // on the other pages, the place says nothing about the letters
        val isOnLetters = keyboard?.page == Page.LETTERS
        val touch = Touch(if (isOnLetters) x else Float.NaN, if (isOnLetters) y else Float.NaN, timeMs, char)
        val isRefused = if (rules.page == Page.NUMBER && char in DECIMAL_MARKS) refusal() else null
        session.type(if (shift.isOn) touch.copy(typed = char.toCapital()) else touch)
        if (isRefused?.invoke() == true) session.type(touch.copy(typed = DECIMAL_MARKS.first { it != char }))
        shift.onTyped()
    }

    /**
     * Returns a way to find out whether the app has ignored what is typed next. Many number fields only take a period or
     * only a comma, whichever the user is used to. Null if the app doesn't say what is in the field, or if there is a
     * decimal mark already, because then neither fits.
     */
    private fun refusal(): (() -> Boolean)? {
        val target = target ?: return null
        val text = target.wholeText()?.text ?: return null
        if (text.any { it in DECIMAL_MARKS }) return null
        return { target.wholeText()?.text?.none { it in DECIMAL_MARKS } == true }
    }

    private fun enter(session: TypingSession) {
        val customAction = currentInputEditorInfo?.takeIf { it.actionLabel != null }?.actionId
        val action = customAction ?: enterAction.editorAction
        if (enterAction == EnterAction.NEW_LINE && customAction == null) return session.newLine()
        session.finish()
        keyTarget?.forget()
        if (action != null) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    override fun onHold(key: Key): Boolean {
        val held = key.held
        val heldPage = key.heldPage
        val action = key.action
        when {
            held != null -> onPickHeld(key, held)
            // a text field for numbers has its own pad to go back to
            heldPage != null -> keyboard?.show(if (rules.page.isPad) rules.page else heldPage)
            action == KeyAction.Enter -> return switchSide()
            action == KeyAction.Space -> getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            action == KeyAction.Type(rules.leftOfSpace) && rules.page == Page.LETTERS -> return openSettings()
            else -> return false
        }
        return true
    }

    /** Makes the keys narrow for one hand, or wide again. */
    private fun switchSide(): Boolean {
        if (keyboard?.canBeNarrow != true) return false
        onSide(if (preferences.look.side == Side.BOTH) preferences.lastSide else Side.BOTH)
        return true
    }

    override fun onPickHeld(key: Key, char: Char) {
        skipOffer()
        typing?.type(Touch(key.centerX, key.centerY, 0, char))
        shift.onTyped()
        refresh()
    }

    override fun onGlide(path: List<PathPoint>) {
        val session = typing ?: return
        skipOffer()
        session.settle()
        session.glide(path, capitals(), onWord = shift::onTyped)
    }

    override fun onGlideOn(path: List<PathPoint>) {
        typing?.draw(path, capitals())
    }

    override fun onGlideCancelled() {
        typing?.dropDraft()
    }

    private fun showDraft() {
        val view = keyboard ?: return
        val (text, settled) = typing?.draftText ?: ("" to 0)
        draftPopup?.show(text, settled, view.palette)
    }

    private fun capitals() = when (shift.state) {
        Shift.State.OFF -> Capitals.NONE
        Shift.State.ONCE -> Capitals.FIRST
        Shift.State.LOCKED -> Capitals.ALL
    }

    override fun onSlideStart(key: Key, holdsShift: Boolean): Boolean {
        if (key.action == KeyAction.Backspace) return typing?.startSlide(deletes = true) == true
        // not with the capital that starts a sentence, because there most people only want to move the cursor
        val selects = holdsShift || shift.isChosen
        if (typing?.startSlide(selects = selects) != true) return false
        if (selects) shift.onTyped()
        return true
    }

    override fun onSlide(key: Key, steps: Int, change: Int) {
        if (key.action == KeyAction.Space) typing?.slideCursor(steps) else typing?.slideWords(steps)
    }

    override fun onSlideEnd(key: Key, isCancelled: Boolean) {
        if (isCancelled) typing?.cancelSlide() else typing?.endSlide()
        refresh()
    }

    private fun openSettings(): Boolean {
        if (isPhoneLocked(this)) return false
        requestHideSelf(0)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    override fun onPick(suggestion: String) {
        val isReviewing = session?.isReviewing == true
        session?.pick(suggestion)
        shift.onTyped()
        refresh()
        if (isReviewing) reviewNext()
    }

    override fun canHide(suggestion: String) = memory.isLoaded && !isLocked && session?.canHide(suggestion) == true

    override fun onHide(suggestion: String) {
        memory.hide(suggestion)
        session?.hide(suggestion)
        refresh()
    }

    override fun onUndo() {
        session?.undo()
        refresh()
    }

    // emojis and the clipboard

    /** Runs in the background, because asking for every emoji takes a while. */
    private fun loadEmojis() {
        val paint = Paint()
        val loaded = assets.open("emojis.txt").bufferedReader().useLines { readEmojis(it, paint::hasGlyph) }
        mainThread.post {
            emojis = loaded
            if (keyboard?.page == Page.EMOJIS) showEmojis()
        }
    }

    /** What can be opened here. What was copied is nobody's business while the phone is locked. */
    private fun panels(): List<Page> {
        return listOfNotNull(Page.EMOJIS.takeIf { rules.takesEmojis }, Page.CLIPBOARD.takeIf { !isPhoneLocked(this) })
    }

    override fun onOpenPanel(panel: Page) {
        if (panel in panels()) openPanel(panel) // the phone may have been locked since
    }

    private fun openPanel(page: Page) {
        keyboard?.show(page)
        if (page == Page.EMOJIS) showEmojis() else showClips()
        if (page == Page.EMOJIS) loadFinder()
    }

    /** The recent emojis, which are only for the owner of the phone. */
    private fun recentForOwner() = recentEmojis?.takeIf { Page.CLIPBOARD in panels() }?.all.orEmpty()

    private fun showEmojis() {
        keyboard?.emojis?.show(emojis, recentForOwner(), preferences.emojiTone)
    }

    /** Gets ready for a search, unless that has begun already. */
    private fun loadFinder() {
        if (wantsFinder) return
        wantsFinder = true
        loader.execute {
            mainThread.post {
                val shown = emojis // loaded by now, because the loader does one thing after the other
                if (!isDestroyed) loader.execute { useFinder(EmojiFinder(shown, Language.entries.associateWith(::readEmojiWords))) }
            }
        }
    }

    private fun useFinder(loaded: EmojiFinder) = mainThread.post {
        emojiFinder = loaded
        if (search != null) showSearch()
    }

    private fun readEmojiWords(language: Language) = assets.open("emoji_words_${language.code}.txt").bufferedReader().readLines()

    override fun onSearch() {
        val field = OwnField()
        val session = TypingSession(
            field, engine, suggests = false, remembersSteps = false, letters = { letters }, glides = true, spacing = Spacing.WORDS,
            background = background,
        )
        search = EmojiSearch(field, session, recentForOwner())
        shift.reset()
        keyboard?.isSearching = true
        keyboard?.show(Page.LETTERS)
        refresh()
    }

    /** Shows what was typed into the emoji search, and the emojis for that. Before anything is typed, these are the recent ones. */
    private fun showSearch() {
        val search = search ?: return
        val view = keyboard ?: return
        shift.follow(false)
        view.shift = shift.state
        val query = search.field.text
        val isNew = query != search.shown
        if (isNew) {
            search.found = if (query.isBlank()) search.recent.map { Emoji(listOf(it)) } else emojiFinder?.find(query, languages, search.recent)
            search.shown = query.takeIf { search.found != null }
        }
        view.emojiSearch.show(search.field, search.found, preferences.emojiTone, isNew)
    }

    /** Types the best emoji that was found and goes back to the text. Without a query, it only goes back. */
    private fun pickFirst() {
        val search = search ?: return
        if (search.field.text.isNotBlank()) onEmoji(search.found?.firstOrNull()?.inTone(preferences.emojiTone) ?: return)
        onLeaveSearch(toText = true)
    }

    override fun onLeaveSearch(toText: Boolean) {
        endSearch()
        if (toText) keyboard?.show(rules.page) else openPanel(Page.EMOJIS)
        refresh()
    }

    private fun endSearch() {
        search?.session?.leave()
        search = null
        keyboard?.isSearching = false
    }

    override fun onEmoji(emoji: String) {
        offer = null
        session?.insert(emoji)
        shift.onTyped()
        refresh()
        val recent = recentEmojis?.takeIf { !isPrivate } ?: return
        recent.use(emoji) // shown the next time, so that nothing moves below the finger
        storedEmojis.write(recent.toString())
    }

    override fun onTone(tone: Int) {
        preferences.emojiTone = tone
        if (search != null) showSearch() else showEmojis()
    }

    private fun showClips() {
        val keyboard = keyboard?.takeIf { it.page == Page.CLIPBOARD } ?: return
        val emptyText = if (preferences.remembersClips) R.string.clipboard_empty else R.string.clipboard_empty_off
        keyboard.clipboard.show(clipboard.choices(), emptyText)
    }

    override fun onPaste(choice: PasteChoice) {
        if (choice.text == clipboard.offered()?.text) clipboard.closeOffer()
        offer = null
        session?.insert(choice.text)
        refresh()
    }

    /** Copying can happen while the keyboard is open, also in the text field itself. */
    private fun onCopied() {
        showClips()
        if (!isInputViewShown) return // it is looked for when the keyboard opens
        findOffer()
        showSuggestions()
    }

    /** Looks for a text that was just copied. */
    private fun findOffer() {
        mainThread.removeCallbacks(endOffer)
        offer = if (isPhoneLocked(this)) null else clipboard.offered()
        if (offer != null) mainThread.postDelayed(endOffer, clipboard.offerTimeLeft())
    }

    /** Whether to show [offer] at the cursor. In a word, what it could be is more useful, and the same for a mistake. */
    private fun isWelcome(offer: PasteChoice): Boolean {
        if (session?.isInWord == true || session?.isReviewing == true) return false
        val target = target
        if (target?.hasSelection() == true && target.selectedText() == offer.text) return false // it was copied right here
        val before = target?.textBefore(ClipOffer.COMPARED).orEmpty()
        return ClipOffer.fits(offer.text, rules.page, before, rules.wantsKeyPresses)
    }

    private fun dropOffer() {
        if (offer == null) return
        offer = null
        showSuggestions()
    }

    /** The user goes on without the text. It comes back with the next text field. */
    private fun skipOffer() {
        if (search == null) offer = null
    }

    override fun onOffer(choice: PasteChoice, closes: Boolean) {
        clipboard.closeOffer()
        offer = null
        // the phone may have been locked since
        if (!closes && !isPhoneLocked(this)) session?.insert(choice.text)
        refresh()
    }

    override fun onPin(choice: PasteChoice) {
        clipboard.setPinned(choice, !choice.isPinned)
        showClips()
    }

    override fun onForget(choice: PasteChoice) {
        clipboard.forget(choice)
        showClips()
    }

    override fun onForgetAll() {
        clipboard.forgetUnpinned()
        showClips()
    }

    private companion object {
        const val TAG = "Flickwort"
        const val DECIMAL_MARKS = ".,"
        const val CAPITAL_FLAGS = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
}
