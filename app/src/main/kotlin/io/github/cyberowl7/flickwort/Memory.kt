// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Something that the phone remembers for the keyboard and the settings screen. Only for the main thread. */
abstract class Memory {
    private val listeners = mutableSetOf<() -> Unit>()

    /** Reads what is stored if that is possible by now, which it is not before the phone was unlocked once. */
    abstract fun load()

    /** Calls [listener] whenever something changes, until [stopListening]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun stopListening(listener: () -> Unit) {
        listeners -= listener
    }

    protected fun tellListeners() = listeners.forEach { it() }
}

/** What [read] takes from [memory], kept up to date. */
@Composable
fun <M : Memory, T> latest(memory: M, read: (M) -> T): T {
    var value by remember {
        memory.load()
        mutableStateOf(read(memory))
    }
    DisposableEffect(memory) {
        val update = { value = read(memory) }
        memory.listen(update)
        onDispose { memory.stopListening(update) }
    }
    return value
}
