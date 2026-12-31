// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.util.Log
import io.github.cyberowl7.flickwort.typing.KeyboardLayout
import io.github.cyberowl7.flickwort.typing.Language
import io.github.cyberowl7.flickwort.typing.Page
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

/** Shares the engines between the keyboard and the spell checker, because each has to be loaded. */
class EngineStore private constructor(private val context: Context) {
    private class Shared(val engine: NativeEngine) {
        var users = 0

        /** The word packs that the engine has. */
        var packs = emptySet<WordPack>()
    }

    private val assets = context.assets
    private val preferences = Preferences(context)
    private val shared = HashMap<Language, Shared>()
    private val closer = Executors.newSingleThreadExecutor()

    /** Whether the engines treat rude words like all others. */
    private var allowsRude = preferences.allowsRudeWords

    /** The languages that the user prefers to others, the favorite first, or none. */
    private var ladder = ladder()

    init {
        // this lives as long as the app, so it never stops listening. Like closing, it must not wait on the main thread
        preferences.listen {
            closer.execute {
                applyPreferences()
                applyPacks()
            }
        }
    }

    @Synchronized
    private fun applyPreferences() {
        if (allowsRude != preferences.allowsRudeWords) {
            allowsRude = !allowsRude
            shared.values.forEach { it.engine.allowRude(allowsRude) }
        }
        val newLadder = ladder()
        if (newLadder != ladder) {
            ladder = newLadder
            shared.forEach { (language, shared) -> shared.engine.setRank(rank(language)) }
        }
    }

    @Synchronized
    private fun applyPacks() = shared.forEach { (language, shared) -> usePacks(language, shared) }

    /** Gives an engine the packs that are turned on for its [language]. This reads files if there are others now. */
    private fun usePacks(language: Language, shared: Shared) {
        val packs = preferences.packs(language.base)
        if (packs == shared.packs) return
        try {
            shared.engine.setPacks(packs.joinToString("") { pack -> assets.open(pack.file(language)).use { it.reader().readText() } })
            shared.packs = packs
        } catch (error: IOException) {
            Log.e(TAG, "no word packs for ${language.code}", error)
        }
    }

    private fun ladder() = if (preferences.ranksLanguages) preferences.ladder.filter { it.speech == null } else emptyList()

    /** How many languages the user prefers to this one. */
    private fun rank(language: Language) = ladder.indexOf(language).coerceAtLeast(0)

    /**
     * Returns the engine of [language], until [giveBack] is called once for it. This reads files, so it is not
     * for the main thread. Returns null if the engine can't be loaded.
     */
    @Synchronized
    fun borrow(language: Language): NativeEngine? {
        val entry = shared[language] ?: Shared(load(language) ?: return null).also {
            usePacks(language, it)
            shared[language] = it
        }
        entry.users++
        return entry.engine
    }

    /** Can be called from any thread, because it never waits for an engine that is being loaded. */
    fun giveBack(language: Language) = closer.execute {
        synchronized(this) {
            val entry = shared[language] ?: return@execute
            if (--entry.users > 0) return@execute
            shared -= language
            entry.engine.close()
        }
    }

    private fun load(language: Language): NativeEngine? = try {
        val open = { kind: String -> Edition.openData(context, "${kind}_${language.base.code}.bin") }
        val engine = open("words").use { words ->
            words ?: throw FileNotFoundException("its words are not on the phone")
            open("context").use { context -> open("net").use { net -> NativeEngine(words, context, net) } }
        }
        // until the keyboard is on the screen, which may never happen if only the spell checker is used
        val layout = KeyboardLayout(Page.LETTERS, WIDTH, HEIGHT, language = language)
        engine.setKeyboard(layout.keys, layout.columnWidth, layout.rowHeight)
        engine.allowRude(allowsRude)
        engine.setRank(rank(language))
        engine
    } catch (error: Exception) {
        Log.e(TAG, "no suggestions for ${language.code}", error)
        null
    } catch (error: UnsatisfiedLinkError) {
        Log.e(TAG, "no suggestions for ${language.code}", error)
        null
    }

    companion object {
        private const val TAG = "Flickwort"
        private const val WIDTH = 1000f
        private const val HEIGHT = 580f

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var store: EngineStore? = null

        @Synchronized
        fun of(context: Context) = store ?: EngineStore(context.applicationContext).also { store = it }
    }
}

/** Opens a file that is in the app and not compressed there, or returns null if there is none with this name. */
fun openAsset(context: Context, name: String): AssetFileDescriptor? =
    if (name in context.assets.list("").orEmpty()) context.assets.openFd(name) else null
