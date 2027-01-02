// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration

/** How far the user is with setting up Flickwort. */
enum class Setup { ENABLE, CHOOSE, DONE }

/** The screens of Flickwort, and [parent], the one that leads there. */
enum class Screen(val parent: Screen?) {
    HOME(null),
    APPEARANCE(HOME),
    LANGUAGES(HOME),
    WORD_PACKS(LANGUAGES),
    TYPING(HOME),
    LEARNED_WORDS(TYPING),
    SHORTCUTS(TYPING),
    REPORT(TYPING),
    TOOLS(HOME),
    TRANSLATION(HOME),
    GESTURES(HOME),
    TOUCH(HOME),
    TIPS(HOME),
    ABOUT(HOME),
    GPL(ABOUT),
    LIBRARY_LICENSES(ABOUT),
    WORD_LICENSES(ABOUT);

    val depth: Int get() = if (parent == null) 0 else parent.depth + 1
}

/** Setting up Flickwort, and its settings. */
class MainActivity : ComponentActivity() {
    private var setup by mutableStateOf(Setup.ENABLE)
    private var checksSpelling by mutableStateOf<Boolean?>(null)

    /** The screen that the keyboard wants to show. */
    private var asked by mutableStateOf<Screen?>(null)
    private val inputMethods by lazy { getSystemService(InputMethodManager::class.java) }

    /** The keyboard picker can close a moment before the choice is stored. */
    private val choiceObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            setup = findSetup()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup = findSetup()
        Edition.start(this)
        val preferences = Preferences(this)
        val memory = WordMemory.of(this)
        val shortcuts = ShortcutMemory.of(this)
        val report = ReportMemory.of(this)
        if (savedInstanceState == null) asked = askedScreen(intent)
        setContent {
            var look by remember { mutableStateOf(preferences.look) }
            var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
            LaunchedEffect(asked) {
                asked?.let { screen = it }
                asked = null
            }
            val isDark = look.brightness.isDark(LocalConfiguration.current)
            DisposableEffect(isDark) {
                // the icons of the system bars have to follow Flickwort's brightness, not the phone's
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark }
                enableEdgeToEdge(style, style)
                onDispose {}
            }
            val back = { screen = screen.parent ?: Screen.HOME }
            BackHandler(screen != Screen.HOME, back)
            val states = rememberSaveableStateHolder() // keeps how far a screen was scrolled
            FlickwortTheme(remember(look, isDark) { look.palette(this, isDark) }, isDark) {
                Surface(Modifier.fillMaxSize()) {
                    AnimatedContent(
                        screen,
                        transitionSpec = {
                            val direction = if (targetState.depth < initialState.depth) -1 else 1
                            (fadeIn() + slideInHorizontally { direction * it / 8 }) togetherWith fadeOut()
                        },
                    ) { shown ->
                        states.SaveableStateProvider(shown) {
                            when (shown) {
                                Screen.HOME -> HomePage(setup, preferences, look, ::enable, inputMethods::showInputMethodPicker) {
                                    screen = it
                                }
                                Screen.APPEARANCE -> AppearancePage(
                                    preferences,
                                    look,
                                    isDark,
                                    onChange = {
                                        look = it
                                        preferences.look = it
                                    },
                                    back,
                                )
                                Screen.LANGUAGES -> LanguagesPage(preferences, back) { screen = it }
                                Screen.WORD_PACKS -> WordPacksPage(preferences, back)
                                Screen.TYPING -> TypingPage(preferences, memory, shortcuts, report, checksSpelling, back) {
                                    screen = it
                                }
                                Screen.LEARNED_WORDS -> LearnedWordsPage(memory, back)
                                Screen.SHORTCUTS -> ShortcutsPage(shortcuts, back)
                                Screen.REPORT -> ReportPage(preferences, report, back)
                                Screen.TOOLS -> ToolsPage(preferences, back)
                                Screen.TRANSLATION -> TranslationPage(preferences, back)
                                Screen.GESTURES -> GesturesPage(preferences, back)
                                Screen.TOUCH -> TouchPage(preferences, back)
                                Screen.TIPS -> TipsPage(back)
                                Screen.ABOUT -> AboutPage(preferences, back) { screen = it }
                                Screen.GPL -> LicensesPage(R.string.license, listOf("gpl"), back)
                                Screen.LIBRARY_LICENSES -> LicensesPage(R.string.library_licenses, listOf("libraries", "apache"), back)
                                Screen.WORD_LICENSES -> LicensesPage(
                                    R.string.word_list_licenses,
                                    listOf("scowl", "frequencies", "packs", "context", "mistakes", "german", "dutch", "spanish", "russian", "afrikaans", "glides", "emojis", "translation"),
                                    back,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        asked = askedScreen(intent)
    }

    private fun askedScreen(intent: Intent): Screen? {
        // any app can start this, also with something that can't be read
        val name = runCatching { intent.getStringExtra(SCREEN) }.getOrNull()
        return Screen.entries.find { it.name == name }
    }

    override fun onStart() {
        super.onStart()
        val choice = Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD)
        contentResolver.registerContentObserver(choice, false, choiceObserver)
        setup = findSetup()
        checksSpelling = SpellChecker.isChosen(this)
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(choiceObserver)
        super.onStop()
    }

    /** Also called when the keyboard picker or Android's settings are closed. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        setup = findSetup()
        checksSpelling = SpellChecker.isChosen(this)
    }

    private fun enable() {
        runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            .recoverCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun findSetup(): Setup {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return when {
            inputMethods.enabledInputMethodList.none { it.packageName == packageName } -> Setup.ENABLE
            current?.substringBefore('/') != packageName -> Setup.CHOOSE
            else -> Setup.DONE
        }
    }

    companion object {
        private const val SCREEN = "screen"

        /** Shows [screen], or the last one if that is null. */
        fun open(context: Context, screen: Screen?): Intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(SCREEN, screen?.name)
    }
}
