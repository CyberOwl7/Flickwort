// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * How often the user writes which words after each other. Lives as long as the app, so it is never closed.
 *
 * Whoever holds this and engines at the same time asks for this first, so that two threads never wait for each other.
 *
 * @param stored what [toString] returned the last time
 */
class NativeHabits(stored: String = "") {
    private val handle = read(stored)
    private val lock = ReentrantReadWriteLock()

    /** Learns from [text], but only the [words] that the user typed in it, and only those that [engines] know. */
    fun study(engines: List<NativeEngine>, text: String, words: List<String>) = lock.write {
        NativeEngine.reading(engines) { study(handle, it, text, words.joinToString("\n")) }
    }

    fun forget(words: List<String>) = lock.write { forget(handle, words.joinToString("\n")) }

    /** Passes the handle to [ask], while nobody can change the habits. */
    fun <T> reading(ask: (Long) -> T): T = lock.read { ask(handle) }

    override fun toString() = lock.read { store(handle) }

    private companion object {
        init {
            System.loadLibrary("flickwort")
        }

        @JvmStatic
        private external fun read(stored: String): Long

        @JvmStatic
        private external fun store(handle: Long): String

        /** @param words one per line */
        @JvmStatic
        private external fun study(handle: Long, engines: LongArray, text: String, words: String)

        /** @param words one per line */
        @JvmStatic
        private external fun forget(handle: Long, words: String)
    }
}
