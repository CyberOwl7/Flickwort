// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.AssetFileDescriptor
import android.content.res.Configuration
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
import io.github.cyberowl7.flickwort.typing.Move
import io.github.cyberowl7.flickwort.typing.OwnField
import io.github.cyberowl7.flickwort.typing.Page
import io.github.cyberowl7.flickwort.typing.PathPoint
import io.github.cyberowl7.flickwort.typing.RecentEmojis
import io.github.cyberowl7.flickwort.typing.Shift
import io.github.cyberowl7.flickwort.typing.Spacing
import io.github.cyberowl7.flickwort.typing.SpeakingEngine
import io.github.cyberowl7.flickwort.typing.SuggestionEngine
import io.github.cyberowl7.flickwort.typing.TextChange
import io.github.cyberowl7.flickwort.typing.Touch
import io.github.cyberowl7.flickwort.typing.TypingSession
import io.github.cyberowl7.flickwort.typing.beforeArticle
import io.github.cyberowl7.flickwort.typing.readEmojis
import io.github.cyberowl7.flickwort.typing.startsWithApostrophe
import io.github.cyberowl7.flickwort.typing.toCapital
import java.util.concurrent.Executors

/** The keyboard, as Android sees it. */
class FlickwortService : InputMethodService(), KeyboardView.Listener, ToolStrip.Listener, PreviewStrip.Listener {
    private val preferences by lazy { Preferences(this) }
    private val store by lazy { EngineStore.of(this) }
    private val memory by lazy { WordMemory.of(this) }
    private val shortcuts by lazy { ShortcutMemory.of(this) }
    private val report by lazy { ReportMemory.of(this) }
    private val mainThread = Handler(Looper.getMainLooper())
    private val shift = Shift()

    private var languages = listOf(Language.ENGLISH)
    private var language = Language.ENGLISH

    /** What the user writes in, if Flickwort finds that out. The keys stay those for [language], which can be another one. */
    private val lock = LanguageLock()

    /** The only language that counts, or null while a word can be in any of them. */
    private val spoken: Language?
        get() = when (preferences.languageChoice) {
            LanguageChoice.FOUND -> lock.language?.takeIf { it in engines && it.sharesLettersWith(language) }
            LanguageChoice.MIXED -> null
            LanguageChoice.PICKED -> language
        }

    /** The engines of all [languages] that are ready, so that switching takes no time. */
    private val engines = HashMap<Language, NativeEngine>()
    private val requested = HashSet<Language>()
    private val loader = Executors.newSingleThreadExecutor()
    private val engine get() = engines[language]

    /** What to turn every word into right away. Null if the user types normally and [preview] shows what becomes of it. */
    private val typedSpeech get() = language.speech.takeUnless { preferences.previewsSpeech }

    /** Those that turn what is typed into something else, for the languages that have a [Language.speech]. */
    private val speakingEngines = HashMap<Language, SpeakingEngine>()

    /** The engine that types in text fields. */
    private val typingEngine: SuggestionEngine? get() = speakingEngines[language]?.takeIf { typedSpeech != null } ?: engine

    /** Where the engine works while the keys go on. */
    private val thinker = Executors.newSingleThreadExecutor { work ->
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) // the next key may need the answer
            work.run()
        }
    }
    private val background = object : Background {
        override fun run(work: Runnable, then: () -> Unit) {
            if (isDestroyed) return
            thinker.execute {
                work.run()
                mainThread.post(then)
            }
        }

        override fun onSuggestions() = showSuggestions()
        override fun onDraft() = showDraft()
        override fun onTyped() = refresh()
    }
    private var isDestroyed = false

    /** The text that was last searched for its language. */
    private var judged: String? = null

    /** What reads whole sentences in each language. Null is for the ones that several languages share. */
    private val networks = HashMap<Language?, SentenceNetworks>()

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
        val engines = {
            languages.filter { it.speech == null }.sortedByDescending { it == (spoken ?: language) }.mapNotNull(engines::get)
        }
        // where people don't write sentences, only the words count
        Proofreader(this, engines, readsSentences = { rules.isProse }, speech = { typedSpeech })
    }

    private val translator by lazy { TextTranslator(this, preferences, { (spoken ?: language).base }, onChange = ::showTranslation) }
    private var hasTranslator = false

    /** What the text becomes, above the keys while the user types. */
    private val preview by lazy {
        hasPreview = true
        LivePreview(
            this, preferences, { (spoken ?: language).base }, { languages.map { it.base }.distinct() },
            read = { target?.wholeText() }, ::onPreview,
        )
    }
    private var hasPreview = false

    /** Whether the user has opened the preview. */
    private var wantsPreview = false

    /** Whether they have closed the one that a language for fun opens by itself. */
    private var hasClosedPreview = false

    /** Whether the preview is only open until it has changed the text once. */
    private var isQuick = false

    /** The text that is being translated, while that is on the screen. */
    private var translated: TranslatedText? = null

    /** What to translate, and from where to where it is in the text field. The [place] is null if it was copied. */
    private class TranslatedText(val text: String, val place: IntRange?)

    /** The text that [fixes] are for, while they are on the screen. */
    private var checked: WholeText? = null
    private var fixes: List<Fix> = emptyList()
    private var keyboard: KeyboardView? = null
    private var draftPopup: DraftPopup? = null
    private var logins: LoginStrip? = null
    private var tools: ToolStrip? = null
    private var previewStrip: PreviewStrip? = null

    /** Whether the user has opened the tools or closed them. Null while they only follow the selection. */
    private var wantsTools: Boolean? = null

    /** Whether what is selected was already selected when the text field was opened, which some apps do with all of it. */
    private var isPreselected = false

    /** Whether the next move in the text editing begins to select. */
    private var startsSelection = false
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
        loader.execute { loadNetworks(null) }
        loader.execute(::loadEmojis)
        Edition.start(this)
    }

    /** Settings can change while the keyboard is open below them. */
    private val showPreferences: () -> Unit = {
        val oldKeys = letters?.language
        keyboard?.let(::applyPreferences)
        useLock()
        if (typesSpeech != (typedSpeech != null)) {
            typesSpeech = typedSpeech != null
            switchSessions()
        }
        letters?.takeIf { it.language != oldKeys }?.let { keys ->
            session?.moveKeys(keys)
            search?.session?.moveKeys(keys)
        }
        useHabits()
        clipboard.update()
        if (!preferences.offersClips) dropOffer()
        showTools()
        if (keyboard?.page == Page.TRANSLATE) showTranslation()
        followPreview()
    }

    /** Whether the words were changed right away until now. */
    private var typesSpeech = false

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
        // the space bar and the language key follow the user's order too
        languages = if (preferences.ranksLanguages) preferences.ladder else preferences.languages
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
        session?.switchTo(typingEngine, letters)
        search?.session?.switchTo(engine, letters)
    }

    /**
     * Lets only the language that is [spoken] answer, or all that are written with the same letters. The current one always
     * says where the letters are.
     */
    private fun connectEngines() {
        val spoken = spoken
        speakingEngines.keys.retainAll(engines.keys)
        for ((language, engine) in engines) {
            val (same, others) = (languages - language).partition { it.sharesLettersWith(language) }
            val all = listOf(engine) + same.mapNotNull(engines::get)
            engine.speakers = if (spoken == null || !spoken.sharesLettersWith(language)) all else listOf(engines[spoken] ?: engine)
            engine.resting = all + others.mapNotNull(engines::get) - engine.speakers.toSet()
            engine.networks = networks[language.base.takeIf { it !in SentenceNetworks.TOGETHER }]
            language.speech?.let { speakingEngines.getOrPut(language) { SpeakingEngine(engine, it) } }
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
        val shown = spoken?.let(::listOf) ?: languages.filter { it.sharesLettersWith(language) }
        view.setLanguage(
            preferences.keysFor(language),
            switches = languages.size > 1,
            label = shown.joinToString(" · ") { it.ownName },
            opens = Language.SPANISH in languages && language.sharesLettersWith(Language.SPANISH),
        )
    }

    /** Finds out which language the user writes in, unless that is known already. Only those that these keys can write count. */
    private fun findLanguage() {
        if (preferences.languageChoice != LanguageChoice.FOUND) return
        val possible = languages.filter { it.sharesLettersWith(language) }
        if (possible.size < 2) return
        val text = lock.text?.takeIf { it != judged } ?: return
        judged = text
        val asked = possible.mapNotNull { language -> engines[language]?.let { language to it } }
        if (asked.size < possible.size) return
        thinker.execute {
            val found = NativeEngine.settled(asked.map { it.second }, text) ?: return@execute
            val language = asked.first { it.second == found }.first
            mainThread.post {
                // the words can have changed since, but it is still the same language unless the keyboard was closed
                if (!isDestroyed && language in languages && language.sharesLettersWith(this.language) && lock.settle(language)) {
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
        hasClosedPreview = false
        if (language.speech != null) wantsPreview = false // or it would stay after the one that was only for fun
        useLanguage(next)
        keyboard?.show(Page.LETTERS)
    }

    private fun useLanguage(language: Language) {
        preferences.language = language
        applyLanguages()
        typesSpeech = typedSpeech != null
    }

    private fun load(language: Language) = loader.execute {
        val loaded = store.borrow(language)
        if (loaded != null && language.base !in SentenceNetworks.TOGETHER) loadNetworks(language)
        mainThread.post {
            // typing works without suggestions, and the words may still be downloaded
            if (loaded == null) requested -= language else useEngine(language, loaded)
        }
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

    /** Loads the networks that only know [language], if there are any, or the ones that several languages share. */
    private fun loadNetworks(language: Language?) {
        val end = if (language == null) ".bin" else "_${language.code}.bin"
        fun <T> load(kind: String, use: (AssetFileDescriptor) -> T): T? = Edition.openData(this, kind + end)?.use(use)
        val loaded = try {
            SentenceNetworks(load("marks", ::NativeMarks), load("commas", ::NativeCommas), load("grammar", ::NativeGrammar))
        } catch (error: Exception) {
            Log.e(TAG, "no marks and grammar", error)
            return
        } catch (error: LinkageError) {
            Log.e(TAG, "no marks and grammar", error)
            return
        }
        mainThread.post {
            if (isDestroyed || loaded.grammar == null || language in networks) return@post loaded.close()
            networks[language] = loaded
            connectEngines()
        }
    }

    override fun onDestroy() {
        isDestroyed = true
        endSearch()
        session?.leave()
        report.store()
        session = null
        memory.stopListening(useLearnedWords)
        preferences.stopListening(showPreferences)
        loader.shutdown()
        thinker.shutdown()
        proofreader.close()
        if (hasTranslator) translator.close()
        hasTranslator = false // Android closes the keyboard only after this, which would let it rest again
        if (hasPreview) preview.close()
        hasPreview = false
        clipboard.stop()
        mainThread.removeCallbacks(endOffer)
        engines.values.forEach { it.networks = null } // the spell checker can still use them
        engines.keys.forEach(store::giveBack)
        engines.clear()
        networks.values.forEach(SentenceNetworks::close)
        networks.clear()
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
        tools = null // those of the old view
        previewStrip = null
        applyPreferences(view)
        showLanguage(view)
        val frame = KeyboardFrame(view, this, this)
        logins = frame.logins
        tools = frame.tools
        previewStrip = frame.preview
        applyToolPreferences(view)
        return frame
    }

    private fun applyPreferences(view: KeyboardView) {
        val look = preferences.look
        val isDark = look.brightness.isDark(resources.configuration)
        view.setLook(look, isDark)
        view.wantsSplit = preferences.isSplit(WideScreen.of(resources.configuration))
        view.vibrates = preferences.vibrate
        view.clicks = preferences.clicks
        view.holdTime = preferences.holdTime
        view.gestures = preferences.gestures.let { it.copy(glides = it.glides && rules.glides) }
        applyToolPreferences(view)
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

    private fun applyToolPreferences(view: KeyboardView) {
        val tools = tools ?: return
        tools.tools = preferences.tools
        tools.holdMs = preferences.holdTime.ms
        val isLow = WideScreen.of(resources.configuration) == WideScreen.PHONE_SIDEWAYS
        val place = preferences.toolPlace.takeIf { tools.tools.isNotEmpty() } ?: ToolPlace.OFF
        // phones have no room for another bar while they are sideways
        view.toolPlace = if (place == ToolPlace.BAR && isLow) ToolPlace.STRIP else place
    }

    /** Never cover the app with a big text box in landscape. */
    override fun onEvaluateFullscreenMode() = false

    // the text field

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        startSession(attribute)
    }

    private fun startSession(info: EditorInfo) {
        rules = FieldRules.of(info.inputType, info.imeOptions)
        val wasLocked = isLocked
        isLocked = isPhoneLocked(this)
        if (isLocked != wasLocked) useLearnedWords() else useHabits()
        enterAction = if (rules.wantsKeyPresses) EnterAction.KEY_PRESS else EnterAction.of(info.imeOptions, rules.isMultiLine)
        target = if (rules.wantsKeyPresses) null else ConnectionTarget(info, { currentInputConnection }, ::sendDownUpKeyEvents)
        keyTarget = if (rules.wantsKeyPresses) keyTarget() else null
        proofreader.startField()
        if (hasPreview) preview.startField()
        keyboard?.mistakes = 0
        session?.leave()
        // some apps ask not to learn from what is typed, for example in private tabs
        isPrivate = info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        val maySeeWords = rules.isProse && !isPrivate && !isLocked
        session = TypingSession(
            target ?: keyTarget ?: return,
            typingEngine,
            rules.suggests,
            corrects = { rules.corrects && preferences.corrects },
            makesPeriods = { rules.isProse && preferences.doubleSpacePeriod },
            learner = learner.takeIf { maySeeWords },
            wantsCapital = ::wantsCapitalAfter,
            remembersSteps = !rules.isPassword && !rules.wantsKeyPresses,
            offersNext = { rules.isProse && preferences.offersNext },
            isQuestion = ::isQuestion,
            missingCommas = ::missingCommas,
            mends = { preferences.mendsSentences },
            letters = { letters },
            glides = rules.glides,
            spacing = rules.spacing,
            background = background,
            // like the clipboard, they are nobody's business while the phone is locked
            shortcuts = { if (isLocked) null else shortcuts.expand(it) },
            expands = { rules.isProse },
            takesBack = { preferences.takesBack },
            reporter = report.takeIf { maySeeWords && preferences.keepsReport },
            language = lock.takeIf { rules.isProse },
        )
    }

    /** Whether a period behind [text] becomes a question mark. On the number pad it belongs to a number. */
    private fun isQuestion(text: String) = rules.corrects && preferences.choosesMarks &&
        keyboard?.page != Page.NUMBER_PAD && engine?.isQuestion(speakingEngines[language]?.takeIf { typedSpeech != null }?.meaningOf(text) ?: text) == true

    /** Where commas belong in [text], if the user wants them and words may be changed here. */
    private fun missingCommas(text: String): List<Int> {
        if (!rules.corrects || !preferences.addsCommas || typedSpeech != null) return emptyList()
        return engine?.missingCommas(text).orEmpty()
    }

    private fun keyTarget() = KeyTarget(
        write = { currentInputConnection?.commitText(it, 1) },
        pressBackspace = { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) },
        pressArrow = { sendDownUpKeyEvents(it.keyCode) },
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
        view.goesBackToLetters = rules.page == Page.LETTERS
        view.hidesPresses = rules.isPassword
        view.hasCheck = canCheck && rules.isProse && preferences.showsCheck
        view.hasUndo = !rules.isPassword && !rules.wantsKeyPresses
        view.enterIcon = enterAction.icon
        view.enterTitle = enterAction.title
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
        if (!restarting) {
            wantsTools = null
            startsSelection = false
            isPreselected = target?.hasSelection() == true
        }
        refresh()
    }

    /** Whether this page can be on screen in a text field that starts with [first]. */
    private fun Page.isFor(first: Page) =
        this == first || isPanel && this in panels() || (this == Page.CHECK || this == Page.TRANSLATE) && canCheck || this == Page.EDIT || this in listOf(Page.LETTERS, Page.SYMBOLS, Page.MORE_SYMBOLS) || first == Page.LETTERS && this == Page.NUMBER_PAD

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        keyboard?.cancelPresses()
        draftPopup?.hide()
        endSearch()
        session?.finish()
        report.store()
        proofreader.cancel()
        endTranslation()
        if (hasPreview) preview.stop()
        isQuick = false
        showPreview() // the next text field must not begin with this text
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
        showTools()
        view.canUndo = session?.canUndo == true
        showEditing()
        findLanguage()
        countMistakes()
        followPreview()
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
        if (keyboard?.page == Page.CHECK) {
            // for example because something was undone
            if (target?.wholeText()?.text != checked?.text) checkText()
            return
        }
        if (keyboard?.page == Page.TRANSLATE) return followText() else if (translated != null) endTranslation()
        if (!checksSpelling) {
            proofreader.cancel()
            keyboard?.mistakes = 0
            return
        }
        proofreader.check(waits = true, read = { target?.wholeText() }) { whole, found ->
            // the last word may not be finished
            keyboard?.mistakes = found.count { it.isMistake && !(session?.isInWord == true && it.end == whole.cursor) }
        }
    }

    /** Whether this counts, because it is certain or a word that does not exist. */
    private val Fix.isMistake get() = isCertain || kind == FixKind.SPELLING

    /** Whether the text can be checked here. Never in passwords and addresses. */
    private val canCheck get() = target != null && rules.checksSpelling

    override fun onCheck() {
        if (!canCheck) return
        session?.finish()
        keyboard?.show(Page.CHECK)
        checkText()
        refresh()
    }

    /** Finds what to fix, for the list that is on the screen. */
    private fun checkText() {
        val whole = target?.wholeText()
        checked = whole
        fixes = emptyList()
        if (whole == null || whole.text.isBlank()) {
            proofreader.cancel()
            return showFixes(if (whole == null) R.string.check_unreadable else R.string.check_empty)
        }
        showFixes(R.string.check_running)
        proofreader.check(waits = false, read = { target?.wholeText() }) { checked, found ->
            this.checked = checked
            fixes = found
            showFixes(R.string.check_done)
        }
    }

    /** @param message what to say if there is nothing to fix */
    private fun showFixes(message: Int) {
        val keyboard = keyboard ?: return
        keyboard.check.show(checked?.text.orEmpty(), fixes, message)
        if (checksSpelling) keyboard.mistakes = fixes.count { it.isMistake }
    }

    override fun onFix(fix: Fix, choice: Int) = fix(mapOf(fix to fix.choices[choice]))

    override fun onFixAll() = fix(fixes.filter { it.isCertain }.associateWith { it.choices[0] })

    override fun onKeep(fix: Fix) {
        proofreader.keep(fix, checked?.text ?: return)
        fixes -= fix
        showFixes(R.string.check_done)
    }

    /** Puts [chosen] into the text. The rest of the list stays, but it moves with the text. */
    private fun fix(chosen: Map<Fix, String>) {
        val checked = checked ?: return
        val whole = target?.wholeText()
        // the app can have changed the text
        if (whole?.text != checked.text || whole.offset != checked.offset) return checkText()
        val changes = fixes.mapNotNull { fix -> chosen[fix]?.let { TextChange(fix.start, fix.end, it) } }
        session?.fix(changes.map { it.copy(start = it.start + checked.offset, end = it.end + checked.offset) })
        val text = StringBuilder(checked.text)
        changes.reversed().forEach { text.replace(it.start, it.end, it.text) }
        this.checked = checked.copy(text = text.toString())
        fixes = fixes.filter { it !in chosen }.map { fix ->
            val moved = changes.filter { it.end <= fix.start }.sumOf { it.text.length - (it.end - it.start) }
            fix.copy(start = fix.start + moved, end = fix.end + moved)
        }
        showFixes(R.string.check_running)
        if (fixes.isEmpty()) checkText() // the right words can show what else is wrong
        refresh()
    }

    // the translation

    override fun onHoldCheck(): Boolean {
        if (!canCheck) return false
        openTranslation()
        return true
    }

    private fun openTranslation() {
        if (!canCheck) return
        session?.finish()
        hasTranslator = true
        translator.from = null
        keyboard?.show(Page.TRANSLATE)
        translate(textToTranslate())
        refresh()
    }

    /** What is selected, or all of the text. Null if the app doesn't say. */
    private fun textToTranslate(): TranslatedText? {
        val whole = target?.wholeText() ?: return null
        val place = if (whole.selected > 0) whole.cursor - whole.selected until whole.cursor else whole.text.indices
        return TranslatedText(whole.text.substring(place), place.first + whole.offset..place.last + whole.offset)
    }

    private fun translate(text: TranslatedText?) {
        mainThread.removeCallbacks(translateSoon)
        translated = text
        if (text == null || text.text.isBlank()) {
            translator.cancel()
            showTranslation()
        } else {
            translator.translate(text.text)
        }
    }

    private val translateSoon = Runnable { if (keyboard?.page == Page.TRANSLATE) translate(textToTranslate()) }

    /** Translates again once the user pauses if the text is another one, for example because something was undone. */
    private fun followText() {
        val old = translated
        val new = textToTranslate()
        if (old?.text == new?.text && old?.place == new?.place || old != null && old.place == null && new?.text.isNullOrBlank()) return
        translator.cancel()
        mainThread.removeCallbacks(translateSoon)
        mainThread.postDelayed(translateSoon, PAUSE_MS)
    }

    private fun endTranslation() {
        translated = null
        mainThread.removeCallbacks(translateSoon)
        if (hasTranslator) translator.rest()
    }

    /** What was copied, if the text field is empty and it is nobody's secret. */
    private fun copiedToTranslate() =
        clipboard.latest()?.takeIf { translated?.text?.isBlank() == true && !it.isSecret && !isPhoneLocked(this) }

    private fun showTranslation() {
        val view = keyboard?.takeIf { it.page == Page.TRANSLATE } ?: return
        val text = translated
        val state = translator.state.takeIf { !text?.text.isNullOrBlank() }
        val done = state as? TranslationState.Done
        val service = translator.service
        val message = when (state) {
            null -> copiedToTranslate()?.let { getString(R.string.translate_copied, it.preview.shortened()) }
                ?: getString(if (text == null) R.string.check_unreadable else R.string.translate_empty)
            is TranslationState.Failed -> getString(state.problem.message, service.title)
            else -> getString(R.string.translate_running)
        }
        val from = translator.source
        // most of the time, it is known in a moment, and then one of them has to go
        val isSearching = state == TranslationState.Running && from == null
        view.translation.show(
            TranslationPanel.Content(
                from,
                to = done?.to ?: translator.targets.firstOrNull { it != from && from != null },
                targets = if (isSearching) emptyList() else translator.chosenTargets.filter { it != from },
                text = done?.translation?.text,
                message,
                isCopied = text?.place == null,
                translator = service.title,
                otherTranslator = translator.otherService?.let { if (it is PhoneTranslator) getString(R.string.translate_here) else getString(R.string.translate_with, it.title) },
            ),
        )
    }

    private fun String.shortened() = if (length > MOST_COPIED) take(MOST_COPIED) + "…" else this

    override fun onUseTranslation() {
        val text = translated ?: return
        val done = translator.state as? TranslationState.Done ?: return
        val place = text.place
        if (place == null) {
            session?.insert(done.translation.text)
        } else {
            val whole = target?.wholeText() ?: return
            // the app can have changed the text
            val isThere = whole.text.regionMatches(place.first - whole.offset, text.text, 0, text.text.length)
            if (!isThere) return translate(textToTranslate())
            session?.fix(listOf(TextChange(place.first, place.last + 1, done.translation.text)), areFixes = false)
        }
        keyboard?.show(rules.page)
        endTranslation()
        lock.release() // the text is in another language now
        judged = null
        useLock()
        refresh()
    }

    override fun onTranslateInto(code: String) {
        preferences.recentTargets = listOf(code) + (preferences.recentTargets - code)
        translate(translated)
    }

    /** Takes the next language that the user has to do with. */
    override fun onOtherSource() {
        val choices = translator.chosenTargets
        translator.from = choices.getOrNull((choices.indexOf(translator.source) + 1) % choices.size.coerceAtLeast(1))
        translate(translated)
    }

    override fun onSwitchTranslator() {
        translator.switchService()
        translate(translated)
    }

    override fun onTranslationMessage() {
        val state = translator.state
        val copied = copiedToTranslate()
        when {
            copied != null -> translate(TranslatedText(copied.text, place = null))
            translated?.text.isNullOrBlank() -> translate(textToTranslate())
            state is TranslationState.Failed && state.problem.isForSettings -> openSettings(Screen.TRANSLATION)
            state is TranslationState.Failed -> translate(textToTranslate())
        }
    }

    override fun onTranslateWhileTyping() {
        val to = (translator.state as? TranslationState.Done)?.to
        keyboard?.show(rules.page)
        endTranslation()
        if (to != null) onPreviewInto(PreviewChoice(to))
        openPreview()
    }

    // the preview

    private val isPreviewing
        get() = !isDestroyed && canCheck && search == null && keyboard?.page != Page.TRANSLATE &&
            (wantsPreview || isQuick || language.speech != null && preferences.previewsSpeech && !hasClosedPreview)

    private fun openPreview() {
        if (!canCheck) return
        wantsPreview = true
        refresh()
    }

    /** The text may have changed, or whether there is a preview at all. */
    private fun followPreview() {
        val strip = previewStrip ?: return
        val isOpen = isPreviewing
        // the language comes first
        val speech = language.speech?.takeIf { preferences.previewsSpeech }
        if (isOpen && speech != null) preview.choice = PreviewChoice(null, speech.basics)
        if (isOpen != (strip.visibility == View.VISIBLE)) {
            strip.visibility = if (isOpen) View.VISIBLE else View.GONE
            if (isOpen) {
                strip.isLow = WideScreen.of(resources.configuration) == WideScreen.PHONE_SIDEWAYS
                showPreview()
            } else {
                strip.clear()
                if (hasPreview) preview.stop()
            }
        }
        if (isOpen) preview.follow()
    }

    private fun onPreview() {
        if (preview.isWanted && preview.isCurrent) return usePreview()
        showPreview()
    }

    private fun showPreview() {
        val strip = previewStrip?.takeIf { it.visibility == View.VISIBLE } ?: return
        val problem = preview.problem
        val message = when {
            problem != null -> getString(problem.message, preview.serviceTitle)
            preview.waits -> getString(R.string.preview_ask, preview.serviceTitle)
            preview.part == null || preview.isEmpty -> getString(R.string.preview_empty)
            else -> getString(R.string.translate_running)
        }
        val isFun = preview.choice.speech != null
        strip.show(
            PreviewStrip.Content(
                preview.choice, preview.targets, preview.result?.translation?.text, message,
                // what is only for fun takes no time, so it would only flicker
                isOld = !isFun && !preview.isCurrent, preview.online,
            ),
        )
    }

    override fun onPreviewInto(choice: PreviewChoice) {
        // the language has to fit to what is shown
        if (language.speech != null && language.speech != choice.speech) {
            val fitting = languages.find { it.speech != null && it.speech == choice.speech }
            wantsPreview = true
            switchFrom(fitting)
        }
        preview.choice = choice
        showPreview()
    }

    /** Leaves a language that is only for fun for [next], or for a normal one if that is null. */
    private fun switchFrom(next: Language?) {
        val other = next ?: languages.filter { it.speech == null }.let { normal -> normal.find { it == Language.ENGLISH } ?: normal.firstOrNull() } ?: return
        lock.pick(other)
        useLanguage(other)
        useLock()
    }

    override fun onUsePreview() {
        preview.want()
        showPreview()
    }

    /** Puts the preview into the text field. */
    private fun usePreview() {
        val part = preview.part ?: return
        val text = preview.result?.translation?.text ?: return
        session?.finish()
        if (target?.wholeText()?.text != part.whole.text) return preview.want() // what was finished just now has changed it
        val start = part.start + part.whole.offset
        if (text != part.text) session?.fix(listOf(TextChange(start, start + part.text.length, text)), areFixes = false)
        preview.onUsed(part, text)
        isQuick = false
        refresh()
    }

    override fun onPreviewMessage() {
        if (preview.problem?.isForSettings == true) openSettings(Screen.TRANSLATION) else preview.ask()
    }

    override fun onPreviewSettings() {
        openSettings(Screen.TRANSLATION)
    }

    override fun onClosePreview() {
        wantsPreview = false
        isQuick = false
        hasClosedPreview = true
        if (language.speech != null) switchFrom(null)
        refresh()
    }

    /** Changes what is there at once, in the way that was chosen last. Takes a moment if that is a translation. */
    private fun transform() {
        isQuick = !isPreviewing
        followPreview()
        preview.want()
        if (preview.isEmpty) openPreview() // there is nothing to change yet
        showPreview()
    }

    private fun wantsCapital(): Boolean {
        val inputType = capitalizedType() ?: return false
        val connection = currentInputConnection ?: return false
        // Android doesn't know that a sentence can start with "¿", or how a word can start with an apostrophe
        if (Language.SPANISH in languages || Language.AFRIKAANS in languages) {
            val before = connection.getTextBeforeCursor(CAPITAL_CONTEXT, 0)?.toString().orEmpty()
            if (Language.SPANISH in languages && (before.endsWith('¿') || before.endsWith('¡'))) return wantsCapitalAfter(before)
            if (Language.AFRIKAANS in languages) {
                if (startsWithApostrophe(before)) return false
                if (before.endsWith(' ') && beforeArticle(before) != null) return wantsCapitalAfter(before)
            }
        }
        return connection.getCursorCapsMode(inputType) != 0
    }

    /** The same for a [text] that is not in the text field yet. */
    private fun wantsCapitalAfter(text: String): Boolean {
        val inputType = capitalizedType() ?: return false
        val start = (if (Language.AFRIKAANS in languages) beforeArticle(text) else null) ?: text.trimEnd('¿', '¡')
        return TextUtils.getCapsMode(start, start.length, inputType and CAPITAL_FLAGS) != 0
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
        // the others keep their own letters until they are on the screen
        val shown = engines.filterKeys { it.sharesLettersWith(layout.language) }.values
        shown.forEach { it.setKeyboard(layout.keys, layout.columnWidth, layout.rowHeight) }
        if (hasMoved) {
            session?.moveKeys(layout)
            search?.session?.moveKeys(layout)
        }
    }

    override fun onSide(side: Side) {
        preferences.look = preferences.look.copy(side = side)
    }

    override fun onSplit(isSplit: Boolean) {
        preferences.setSplit(WideScreen.of(resources.configuration) ?: return, isSplit)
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

    override fun onRepeat(key: Key) {
        typing?.backspace(isHeld = true)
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
        if (isWaitingForPreview()) return preview.want()
        session.finish()
        keyTarget?.forget()
        if (action != null) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    /** Whether the preview has to go into the text field before the text is sent, so that nobody sends the other one by mistake. */
    private fun isWaitingForPreview(): Boolean {
        if (!isPreviewing) return false
        preview.update()
        return preview.problem == null && !preview.waits && !preview.isEmpty &&
            preview.part != null && !(preview.isCurrent && preview.result?.translation?.text == preview.part?.text)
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
        val keyboard = keyboard?.takeIf { it.canBeNarrow } ?: return false
        val isNarrow = preferences.look.side != Side.BOTH && !keyboard.isSplit
        if (keyboard.isSplit) onSplit(false)
        onSide(if (isNarrow) Side.BOTH else preferences.lastSide)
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

    private fun openSettings(screen: Screen? = null): Boolean {
        if (isPhoneLocked(this)) return false
        requestHideSelf(0)
        startActivity(MainActivity.open(this, screen))
        return true
    }

    override fun onPick(suggestion: String) {
        session?.pick(suggestion)
        shift.onTyped()
        refresh()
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

    // the tools

    /** Shows the tools while text is selected or the user wants them, and which ones do something now. */
    private fun showTools() {
        val view = keyboard ?: return
        val isSelected = target?.hasSelection() == true
        if (!isSelected) isPreselected = false
        if (!isSelected && wantsTools == false) wantsTools = null // they were only in the way of the last selection
        // in an address bar, all is selected at first, and what was copied is more useful there
        val follows = isSelected && !isPreselected && view.toolPlace == ToolPlace.STRIP && !view.hasLogins && (rules.isProse || view.offer == null)
        view.isShowingTools = wantsTools ?: follows
        if (view.toolPlace == ToolPlace.BAR || view.isShowingTools) tools?.usable = Tool.entries.filterTo(mutableSetOf(), ::canUse)
    }

    private fun canUse(tool: Tool) = when (tool) {
        // nothing may tell where the words of a password are
        Tool.SELECT, Tool.PREVIOUS_WORD, Tool.NEXT_WORD -> target != null && !rules.isPassword
        Tool.CUT, Tool.COPY -> target?.hasSelection() == true && !rules.isPassword
        Tool.SELECT_ALL, Tool.START, Tool.END -> target != null
        Tool.PASTE -> session != null && !isLocked && clipboard.hasAny
        Tool.TRANSLATE, Tool.PREVIEW, Tool.TRANSFORM -> canCheck
        Tool.EDIT -> session != null
    } && search == null

    override fun onToggleTools() {
        wantsTools = keyboard?.isShowingTools != true
        showTools()
    }

    override fun onTool(tool: Tool) {
        val session = session?.takeIf { canUse(tool) } ?: return
        when (tool) {
            Tool.SELECT -> if (!session.selectMore()) selectAll()
            Tool.SELECT_ALL -> selectAll()
            Tool.CUT -> cut()
            Tool.COPY -> copy(adds = false)
            Tool.PASTE -> paste()
            Tool.TRANSLATE -> openTranslation()
            Tool.PREVIEW -> if (isPreviewing) onClosePreview() else openPreview()
            Tool.TRANSFORM -> transform()
            Tool.EDIT -> openEditing()
            Tool.PREVIOUS_WORD -> move(Move.PREVIOUS_WORD)
            Tool.NEXT_WORD -> move(Move.NEXT_WORD)
            Tool.START -> move(Move.START)
            Tool.END -> move(Move.END)
        }
        refresh()
    }

    override fun onHoldTool(tool: Tool): Boolean {
        when (tool) {
            Tool.COPY -> copy(adds = true)
            Tool.PASTE -> onOpenPanel(Page.CLIPBOARD)
            else -> return false
        }
        refresh()
        return true
    }

    /** The app does this itself, because it may have more text than it tells. */
    private fun selectAll() {
        session?.finish()
        target?.useMenu(android.R.id.selectAll)
    }

    private fun cut() {
        session?.finish()
        val text = target?.styledSelection() ?: return target?.useMenu(android.R.id.cut) ?: Unit
        clipboard.copy(text, adds = false)
        session?.deleteSelection()
    }

    /** Copies what is selected, and lets go of it as the menus of apps do, so that the next key doesn't replace it. */
    private fun copy(adds: Boolean) {
        session?.finish()
        val text = target?.styledSelection() ?: return target?.useMenu(android.R.id.copy) ?: Unit
        clipboard.copy(text, adds)
        session?.unselect()
    }

    private fun paste() {
        if (isPhoneLocked(this)) return // since the text field was opened
        val latest = clipboard.latest()
        if (latest != null) return onPaste(latest)
        // a picture, which only the app knows what to do with
        session?.finish()
        target?.useMenu(android.R.id.paste)
    }

    private fun move(move: Move) {
        val selects = shift.isChosen
        session?.move(move, selects)
        if (selects) shift.onTyped()
    }

    // the text editing

    private fun openEditing() {
        session?.finish()
        startsSelection = false
        keyboard?.show(Page.EDIT)
        refresh()
    }

    /** Whether moving the cursor selects text. What is selected already always grows or shrinks. */
    private val isSelecting get() = startsSelection || target?.hasSelection() == true

    private fun showEditing() {
        val view = keyboard?.takeIf { it.page == Page.EDIT } ?: return
        // there is nowhere to go in an empty text field
        val isEmpty = target?.wholeText()?.text?.isEmpty() == true
        val usable = EditAction.entries.filterTo(mutableSetOf()) { action ->
            when (action) {
                EditAction.BACK -> true
                EditAction.UNDO -> view.canUndo
                EditAction.SELECT -> target != null && !isEmpty
                EditAction.SELECT_WORD, EditAction.PREVIOUS_WORD, EditAction.NEXT_WORD -> canUse(Tool.SELECT) && !isEmpty
                EditAction.SELECT_ALL -> canUse(Tool.SELECT_ALL) && !isEmpty
                EditAction.CUT -> canUse(Tool.CUT)
                EditAction.COPY -> canUse(Tool.COPY)
                EditAction.PASTE -> canUse(Tool.PASTE)
                else -> session != null && !isEmpty
            }
        }
        view.edit.show(usable, isSelecting, target?.hasSelection() == true, view.hasUndo)
    }

    override fun onEdit(action: EditAction) {
        val session = session ?: return
        when (action) {
            EditAction.BACK -> keyboard?.show(rules.page)
            EditAction.UNDO -> session.undo()
            EditAction.LEFT -> session.move(Move.PREVIOUS_CHARACTER, isSelecting)
            EditAction.RIGHT -> session.move(Move.NEXT_CHARACTER, isSelecting)
            // with a single line, an arrow key could lead to the next text field
            EditAction.UP -> session.move(if (target == null || rules.isMultiLine) Move.LINE_UP else Move.START, isSelecting)
            EditAction.DOWN -> session.move(if (target == null || rules.isMultiLine) Move.LINE_DOWN else Move.END, isSelecting)
            EditAction.PREVIOUS_WORD -> session.move(Move.PREVIOUS_WORD, isSelecting)
            EditAction.NEXT_WORD -> session.move(Move.NEXT_WORD, isSelecting)
            EditAction.START -> session.move(Move.START, isSelecting)
            EditAction.END -> session.move(Move.END, isSelecting)
            EditAction.SELECT -> {
                startsSelection = !isSelecting
                if (!startsSelection) session.unselect()
            }
            EditAction.SELECT_WORD -> if (!session.selectMore()) selectAll()
            EditAction.SELECT_ALL -> selectAll()
            EditAction.CUT -> cut()
            EditAction.COPY -> copy(adds = false)
            EditAction.PASTE -> paste()
            EditAction.BACKSPACE -> session.backspace()
        }
        if (action in EditAction.ENDS_SELECTION) startsSelection = false
        refresh()
    }

    override fun onHoldEdit(action: EditAction): Boolean {
        val tool = when (action) {
            EditAction.COPY -> Tool.COPY
            EditAction.PASTE -> Tool.PASTE
            else -> return false
        }
        startsSelection = false
        return onHoldTool(tool)
    }

    /** Like sliding along the space bar, because that asks the app much less than single moves. */
    override fun onEditOn(action: EditAction, steps: Int) {
        val session = session ?: return
        if (steps == 1) session.startSlide(selects = isSelecting)
        session.slideCursor(if (action == EditAction.LEFT) -steps else steps)
    }

    override fun onEditOnEnd() {
        session?.endSlide()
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
        if (page == Page.CHECK) return onCheck()
        if (page == Page.TRANSLATE) return openTranslation()
        if (page == Page.EDIT) return openEditing()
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
                if (!isDestroyed) loader.execute { useFinder(EmojiFinder(shown, Language.entries.filter { it.speech == null }.associateWith(::readEmojiWords))) }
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
            search.found = if (query.isBlank()) search.recent.map { Emoji(listOf(it)) } else emojiFinder?.find(query, languages.map { it.base }.distinct(), search.recent)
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
        showTools()
        showEditing()
    }

    /** Looks for a text that was just copied. */
    private fun findOffer() {
        mainThread.removeCallbacks(endOffer)
        offer = if (isPhoneLocked(this)) null else clipboard.offered()
        if (offer != null) mainThread.postDelayed(endOffer, clipboard.offerTimeLeft())
    }

    /** Whether to show [offer] at the cursor. In a word, what it could be is more useful. */
    private fun isWelcome(offer: PasteChoice): Boolean {
        if (session?.isInWord == true) return false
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
        if (search != null) return
        offer = null
        wantsTools = null // the user goes on writing, and needs the suggestions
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

        /** How much of the text before the cursor shows whether a sentence starts there. */
        const val CAPITAL_CONTEXT = 100

        /** How long to wait for more changes of the text before it is translated again. */
        const val PAUSE_MS = 700L

        /** How much of a copied text to show before it is translated. */
        const val MOST_COPIED = 120

        const val CAPITAL_FLAGS = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
            InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
}
