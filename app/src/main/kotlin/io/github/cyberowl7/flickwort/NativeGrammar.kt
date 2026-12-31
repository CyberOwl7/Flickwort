// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.AssetFileDescriptor
import io.github.cyberowl7.flickwort.typing.Language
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
 * Finds mistakes that need a look at the whole sentence, in all languages that its file is for. Several threads can ask at
 * the same time.
 *
 * @param data the network that does it, as in `grammar.bin` for several languages or `grammar_ru.bin` for one. It is not
 *   copied into memory, so it must not be compressed. It can be closed as soon as this is there.
 */
class NativeGrammar(data: AssetFileDescriptor) : AutoCloseable {
    private var handle = create(data.parcelFileDescriptor.fd, data.startOffset, data.length)
    private val lock = ReentrantReadWriteLock()

    override fun close() = lock.write {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    companion object {
        init {
            System.loadLibrary("flickwort")
        }

        private const val NUMBERS_PER_FIX = 5

        /**
         * Finds all mistakes in [text], also the ones in the spelling, in order. The first one of [engines] has the language
         * that is most likely. Takes a while for a long text.
         */
        fun proofread(engines: List<NativeEngine>, text: String): List<Fix> =
            ask(engines) { grammars, handles -> proofread(grammars, handles, text.wellFormed()) }

        /** Finds the words that are certainly wrong in the last sentence of [text], which ends with a finished word or a mark. */
        fun mend(engines: List<NativeEngine>, text: String, ends: Boolean): List<TextChange> =
            ask(engines) { grammars, handles -> mend(grammars, handles, text.wellFormed(), ends) }
                .map { TextChange(it.start, it.end, it.choices[0]) }

        /**
         * Sorts the [words] that are offered for the one being typed after [before]: "like" comes before "likes" if only that
         * fits the sentence.
         */
        fun prefer(engines: List<NativeEngine>, before: String, words: List<String>): List<String> =
            reading(engines) { grammars, handles ->
                if (handles.isEmpty()) words else prefer(grammars, handles, before.wellFormed(), words.toTypedArray()).asList()
            }

        private inline fun ask(engines: List<NativeEngine>, find: (LongArray, LongArray) -> Array<Any>): List<Fix> {
            val result = reading(engines) { grammars, handles -> if (handles.isEmpty()) return emptyList() else find(grammars, handles) }
            val numbers = (result[0] as IntArray).asList()
            val strings = (result[1] as Array<*>).filterIsInstance<String>()
            var next = 0
            return numbers.chunked(NUMBERS_PER_FIX) { (start, end, kind, isCertain, count) ->
                next += count
                Fix(start, end, strings.subList(next - count, next), FixKind.entries[kind], isCertain != 0)
            }
        }

        /** Asks with the grammar of each of the [engines] that are not closed, or zero for those without one, and with these. */
        private inline fun <T> reading(engines: List<NativeEngine>, ask: (LongArray, LongArray) -> T): T {
            val grammars = engines.associateWith { it.networks?.grammar }
            val locks = grammars.values.filterNotNull().distinct().map { it.lock.readLock() }
            locks.forEach { it.lock() }
            try {
                return NativeEngine.reading(engines) { handles, open ->
                    ask(LongArray(open.size) { grammars[open[it]]?.handle ?: 0 }, handles)
                }
            } finally {
                locks.forEach { it.unlock() }
            }
        }

        /** Returns zero if that part of [file] is something else. */
        @JvmStatic
        private external fun create(file: Int, start: Long, length: Long): Long

        @JvmStatic
        private external fun destroy(handle: Long)

        /**
         * Returns an [IntArray] with the start, the end, the kind, whether the first choice is certain, and the number of
         * choices of each fix, and an array with all the choices.
         *
         * @param grammars the handle for each of the [engines], or zero
         */
        @JvmStatic
        private external fun proofread(grammars: LongArray, engines: LongArray, text: String): Array<Any>

        /** Returns the same as [proofread]. */
        @JvmStatic
        private external fun mend(grammars: LongArray, engines: LongArray, text: String, ends: Boolean): Array<Any>

        @JvmStatic
        private external fun prefer(grammars: LongArray, engines: LongArray, before: String, words: Array<String>): Array<String>
    }
}

/** The networks that read whole sentences. Several languages can have the same ones. */
class SentenceNetworks(val marks: NativeMarks?, val commas: NativeCommas?, val grammar: NativeGrammar?) : AutoCloseable {
    override fun close() = listOfNotNull(marks, commas, grammar).forEach(AutoCloseable::close)

    companion object {
        /** The languages that share the ones in files like `marks.bin`. The others have their own or none. */
        val TOGETHER = setOf(Language.ENGLISH, Language.GERMAN)
    }
}
