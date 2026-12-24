// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.tapling

import io.github.cyberowl7.tapling.typing.Capitals
import io.github.cyberowl7.tapling.typing.FinishedWord
import io.github.cyberowl7.tapling.typing.Key
import io.github.cyberowl7.tapling.typing.PathPoint
import io.github.cyberowl7.tapling.typing.SuggestionEngine
import io.github.cyberowl7.tapling.typing.Suggestions
import io.github.cyberowl7.tapling.typing.Touch

/**
 * The Rust engine. Must be used by one thread at a time.
 *
 * @param words lines of a word, a tab, and its frequency, as in `words_en.txt`
 * @param context how often words follow each other, as in `context_en.bin`, or null to look only at the word itself
 */
class NativeEngine(words: String, context: ByteArray?) : SuggestionEngine, AutoCloseable {
    private var handle = create(words, context)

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

    /** Replaces the user's own words, which are never corrected. */
    fun setLearned(words: List<String>) {
        check(handle != 0L)
        setLearned(handle, words.joinToString("\n"))
    }

    override fun suggest(touches: List<Touch>, before: String, limit: Int): Suggestions {
        check(handle != 0L)
        val found = suggest(handle, typed(touches), xs(touches), ys(touches), times(touches), before, limit)
        return Suggestions(found.drop(1).filterNotNull(), correction = found[0])
    }

    override fun revise(words: List<FinishedWord>, before: String): List<String?> {
        check(handle != 0L)
        val touches = words.flatMap { it.touches }
        val points = words.flatMap { word -> word.touches.map { PathPoint(it.x, it.y, it.timeMs) } + word.path }
        return revise(
            handle,
            Array(words.size) { words[it].shown },
            typed(touches),
            IntArray(words.size) { words[it].touches.size },
            IntArray(words.size) { words[it].path.size },
            FloatArray(points.size) { points[it].x },
            FloatArray(points.size) { points[it].y },
            LongArray(points.size) { points[it].timeMs },
            before,
        ).toList()
    }

    override fun glide(path: List<PathPoint>, capitals: Capitals, before: String, limit: Int): List<String> {
        check(handle != 0L)
        val xs = FloatArray(path.size) { path[it].x }
        val ys = FloatArray(path.size) { path[it].y }
        val times = LongArray(path.size) { path[it].timeMs }
        return glide(handle, xs, ys, times, capitals.ordinal, before, limit).toList()
    }

    override fun knows(word: String): Boolean {
        check(handle != 0L)
        return knows(handle, word)
    }

    private fun typed(touches: List<Touch>) = touches.joinToString("") { it.typed.toString() }
    private fun xs(touches: List<Touch>) = FloatArray(touches.size) { touches[it].x }
    private fun ys(touches: List<Touch>) = FloatArray(touches.size) { touches[it].y }
    private fun times(touches: List<Touch>) = LongArray(touches.size) { touches[it].timeMs }

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private companion object {
        init {
            System.loadLibrary("tapling")
        }

        @JvmStatic
        external fun create(words: String, context: ByteArray?): Long

        @JvmStatic
        external fun destroy(handle: Long)

        @JvmStatic
        external fun setKeyboard(handle: Long, letters: String, xs: FloatArray, ys: FloatArray, keyWidth: Float, keyHeight: Float)

        @JvmStatic
        external fun setLearned(handle: Long, words: String)

        /** Returns the correction, or null if there is none, and then the words to offer. */
        @JvmStatic
        external fun suggest(
            handle: Long, typed: String, xs: FloatArray, ys: FloatArray, times: LongArray, before: String, limit: Int,
        ): Array<String?>

        /**
         * Returns for each word what it should be, or null if it can stay.
         *
         * @param typed the characters of all taps
         * @param tapCounts how many of the points are taps of each word, which come first
         * @param pathCounts how many of the points are the path of each word
         */
        @JvmStatic
        external fun revise(
            handle: Long, shown: Array<String>, typed: String, tapCounts: IntArray, pathCounts: IntArray,
            xs: FloatArray, ys: FloatArray, times: LongArray, before: String,
        ): Array<String?>

        @JvmStatic
        external fun glide(
            handle: Long, xs: FloatArray, ys: FloatArray, times: LongArray, capitals: Int, before: String, limit: Int,
        ): Array<String>

        @JvmStatic
        external fun knows(handle: Long, word: String): Boolean
    }
}
