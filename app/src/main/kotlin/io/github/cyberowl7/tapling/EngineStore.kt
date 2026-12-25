// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import io.github.cyberowl7.tapling.typing.KeyboardLayout
import io.github.cyberowl7.tapling.typing.Language
import io.github.cyberowl7.tapling.typing.Page
import java.util.concurrent.Executors

/** Shares the engines between the keyboard and the spell checker, because each takes a lot of memory. */
class EngineStore private constructor(context: Context) {
    private class Shared(val engine: NativeEngine) {
        var users = 0
    }

    private val assets = context.assets
    private val shared = HashMap<Language, Shared>()
    private val closer = Executors.newSingleThreadExecutor()

    /**
     * Returns the engine of [language], until [giveBack] is called once for it. Loading can take a second, so this is not
     * for the main thread. Returns null if the engine can't be loaded.
     */
    @Synchronized
    fun borrow(language: Language): NativeEngine? {
        val entry = shared[language] ?: Shared(load(language) ?: return null).also { shared[language] = it }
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
        val files = assets.list("").orEmpty()
        val read = { name: String -> name.takeIf { it in files }?.let { assets.open(it).use { file -> file.readBytes() } } }
        val engine = NativeEngine(
            assets.open("words_${language.code}.txt").use { it.reader().readText() },
            read("context_${language.code}.bin"),
            read("net_${language.code}.bin"),
        )
        // until the keyboard is on the screen, which may never happen if only the spell checker is used
        val layout = KeyboardLayout(Page.LETTERS, WIDTH, HEIGHT, language = language)
        engine.setKeyboard(layout.keys, layout.columnWidth, layout.rowHeight)
        engine
    } catch (error: Exception) {
        Log.e(TAG, "no suggestions for ${language.code}", error)
        null
    } catch (error: UnsatisfiedLinkError) {
        Log.e(TAG, "no suggestions for ${language.code}", error)
        null
    }

    companion object {
        private const val TAG = "Tapling"
        private const val WIDTH = 1000f
        private const val HEIGHT = 580f

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var store: EngineStore? = null

        @Synchronized
        fun of(context: Context) = store ?: EngineStore(context.applicationContext).also { store = it }
    }
}
