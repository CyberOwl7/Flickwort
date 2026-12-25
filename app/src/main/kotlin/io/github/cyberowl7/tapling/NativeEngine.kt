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

    /**
     * The engines of the other languages that the user types in. Every word can be in any of them, and the text tells which
     * one is likely. They must have the same keyboard as this one, and must not be closed before they are taken out.
     */
    var others: List<NativeEngine> = emptyList()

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
        val found = suggest(handles(), typed(touches), xs(touches), ys(touches), times(touches), before, limit)
        return Suggestions(found.drop(1).filterNotNull(), correction = found[0])
    }

    override fun revise(words: List<FinishedWord>, before: String): List<String?> {
        val touches = words.flatMap { it.touches }
        val points = words.flatMap { word -> word.touches.map { PathPoint(it.x, it.y, it.timeMs) } + word.path }
        return revise(
            handles(),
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
        val xs = FloatArray(path.size) { path[it].x }
        val ys = FloatArray(path.size) { path[it].y }
        val times = LongArray(path.size) { path[it].timeMs }
        return glide(handles(), xs, ys, times, capitals.ordinal, before, limit).toList()
    }

    override fun knows(word: String) = knows(handles(), word)

    private fun handles(): LongArray {
        val all = listOf(this) + others
        check(all.none { it.handle == 0L })
        return LongArray(all.size) { all[it].handle }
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
            handles: LongArray, typed: String, xs: FloatArray, ys: FloatArray, times: LongArray, before: String, limit: Int,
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
            handles: LongArray, shown: Array<String>, typed: String, tapCounts: IntArray, pathCounts: IntArray,
            xs: FloatArray, ys: FloatArray, times: LongArray, before: String,
        ): Array<String?>

        @JvmStatic
        external fun glide(
            handles: LongArray, xs: FloatArray, ys: FloatArray, times: LongArray, capitals: Int, before: String, limit: Int,
        ): Array<String>

        @JvmStatic
        external fun knows(handles: LongArray, word: String): Boolean
    }
}
