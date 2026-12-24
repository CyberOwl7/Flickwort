// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import io.github.cyberowl7.tapling.typing.Key
import io.github.cyberowl7.tapling.typing.SuggestionEngine
import io.github.cyberowl7.tapling.typing.Touch

/**
 * The Rust engine. Must be used by one thread at a time.
 *
 * @param words lines of a word, a tab, and its size level, as in `words_en.txt`
 */
class NativeEngine(words: String) : SuggestionEngine, AutoCloseable {
    private var handle = create(words)

    override fun setKeyboard(keys: List<Key>, keyWidth: Float, keyHeight: Float) {
        check(handle != 0L)
        val letters = keys.filter { it.letter != null }
        setKeyboard(
            handle,
            letters.joinToString("") { it.letter.toString() },
            FloatArray(letters.size) { letters[it].centerX },
            FloatArray(letters.size) { letters[it].centerY },
            keyWidth,
            keyHeight,
        )
    }

    override fun suggest(touches: List<Touch>, before: String, limit: Int): List<String> {
        check(handle != 0L)
        return suggest(
            handle,
            touches.joinToString("") { it.typed.toString() },
            FloatArray(touches.size) { touches[it].x },
            FloatArray(touches.size) { touches[it].y },
            LongArray(touches.size) { touches[it].timeMs },
            before,
            limit,
        ).asList()
    }

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private companion object {
        init {
            System.loadLibrary("tapling")
        }

        @JvmStatic
        external fun create(words: String): Long

        @JvmStatic
        external fun destroy(handle: Long)

        @JvmStatic
        external fun setKeyboard(handle: Long, letters: String, xs: FloatArray, ys: FloatArray, keyWidth: Float, keyHeight: Float)

        @JvmStatic
        external fun suggest(
            handle: Long, typed: String, xs: FloatArray, ys: FloatArray, times: LongArray, before: String, limit: Int,
        ): Array<String>
    }
}
