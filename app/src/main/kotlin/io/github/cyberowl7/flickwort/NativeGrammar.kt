// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.AssetFileDescriptor
import io.github.cyberowl7.flickwort.typing.TextChange
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class FixKind { SPELLING, GRAMMAR, ORDER, MARKS }

/**
 * Something to fix in a text, from [start] to [end], which are the same if something is only missing.
 *
 * @param choices what to put there, best first. The first one is empty if something is only too much.
 * @param isCertain whether the first one is likely enough to be put there without a look at it
 */
data class Fix(val start: Int, val end: Int, val choices: List<String>, val kind: FixKind, val isCertain: Boolean)

/**
 * Finds mistakes that need a look at the whole sentence, in all languages at once. Several threads can ask at the same time.
 *
 * @param data the network that does it, as in `grammar.bin`. It is not copied into memory, so it must not be compressed. It
 *   can be closed as soon as this is there.
 */
class NativeGrammar(data: AssetFileDescriptor) : AutoCloseable {
    private var handle = create(data.parcelFileDescriptor.fd, data.startOffset, data.length)
    private val lock = ReentrantReadWriteLock()

    /**
     * Finds all mistakes in [text], also the ones in the spelling, in order. The first one of [engines] has the language that
     * is most likely. Takes a while for a long text.
     */
    fun proofread(engines: List<NativeEngine>, text: String): List<Fix> =
        ask(engines) { handles -> proofread(handle, handles, text.wellFormed()) }

    /** Finds the words that are certainly wrong in the last sentence of [text], which ends with a finished word or a mark. */
    fun mend(engines: List<NativeEngine>, text: String, ends: Boolean): List<TextChange> =
        ask(engines) { handles -> mend(handle, handles, text.wellFormed(), ends) }.map { TextChange(it.start, it.end, it.choices[0]) }

    /**
     * Sorts the [words] that are offered for the one being typed after [before]: "like" comes before "likes" if only that
     * fits the sentence.
     */
    fun prefer(engines: List<NativeEngine>, before: String, words: List<String>): List<String> = NativeEngine.reading(engines) { handles ->
        lock.read {
            if (handle == 0L || handles.isEmpty()) words else prefer(handle, handles, before.wellFormed(), words.toTypedArray()).asList()
        }
    }

    private inline fun ask(engines: List<NativeEngine>, find: (LongArray) -> Array<Any>): List<Fix> {
        val result = NativeEngine.reading(engines) { handles ->
            lock.read { if (handle == 0L || handles.isEmpty()) return emptyList() else find(handles) }
        }
        val numbers = (result[0] as IntArray).asList()
        val strings = (result[1] as Array<*>).filterIsInstance<String>()
        var next = 0
        return numbers.chunked(NUMBERS_PER_FIX) { (start, end, kind, isCertain, count) ->
            next += count
            Fix(start, end, strings.subList(next - count, next), FixKind.entries[kind], isCertain != 0)
        }
    }

    override fun close() = lock.write {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private companion object {
        init {
            System.loadLibrary("flickwort")
        }

        const val NUMBERS_PER_FIX = 5

        /** Returns zero if that part of [file] is something else. */
        @JvmStatic
        private external fun create(file: Int, start: Long, length: Long): Long

        @JvmStatic
        private external fun destroy(handle: Long)

        /**
         * Returns an [IntArray] with the start, the end, the kind, whether the first choice is certain, and the number of
         * choices of each fix, and an array with all the choices.
         */
        @JvmStatic
        private external fun proofread(handle: Long, engines: LongArray, text: String): Array<Any>

        /** Returns the same as [proofread]. */
        @JvmStatic
        private external fun mend(handle: Long, engines: LongArray, text: String, ends: Boolean): Array<Any>

        @JvmStatic
        private external fun prefer(handle: Long, engines: LongArray, before: String, words: Array<String>): Array<String>
    }
}
