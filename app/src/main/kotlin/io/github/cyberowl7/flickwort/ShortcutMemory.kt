// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import io.github.cyberowl7.flickwort.typing.Shortcut
import io.github.cyberowl7.flickwort.typing.Shortcuts

/** Keeps the user's shortcuts on the phone, for the keyboard and the settings screen. Only for the main thread. */
class ShortcutMemory private constructor(context: Context) {
    private val stored = StoredText(context, "shortcuts.txt")
    private var shortcuts: Shortcuts? = null
    private val listeners = mutableSetOf<() -> Unit>()

    /** In alphabetical order. */
    val all get() = shortcuts?.all.orEmpty()

    /** Whether the shortcuts are known, so that they can change. */
    val isLoaded get() = shortcuts != null

    /** Reads the shortcuts if that is possible by now, which it is not before the phone was unlocked once. */
    fun load() {
        if (shortcuts != null) return
        shortcuts = Shortcuts(stored.read() ?: return)
        listeners.forEach { it() }
    }

    fun expand(typed: String) = shortcuts?.expand(typed)

    operator fun get(name: String): Shortcut? = shortcuts?.get(name)

    /** Adds a shortcut, or changes the one that was called [old]. */
    fun put(name: String, text: String, old: String?) = change { it.put(name, text, old) }

    fun remove(name: String) = change { it.remove(name) }

    /** Calls [listener] whenever [all] changes, until [stopListening]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun stopListening(listener: () -> Unit) {
        listeners -= listener
    }

    private fun change(change: (Shortcuts) -> Unit) {
        val shortcuts = shortcuts ?: return
        change(shortcuts)
        stored.write(shortcuts.toString())
        listeners.forEach { it() }
    }

    companion object {
        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var shared: ShortcutMemory? = null

        fun of(context: Context) = shared ?: ShortcutMemory(context.applicationContext).also { shared = it }
    }
}
