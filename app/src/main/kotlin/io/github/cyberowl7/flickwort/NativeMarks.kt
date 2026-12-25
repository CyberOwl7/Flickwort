// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

/**
 * Tells questions from other sentences, in all languages at once. Only for one thread at a time.
 *
 * @param data the network that does it, as in `marks.bin`
 */
class NativeMarks(data: ByteArray) : AutoCloseable {
    private var handle = create(data)

    /** Whether the last sentence of [text] is certainly a question. [text] ends before the mark. */
    fun isQuestion(text: String) = handle != 0L && isQuestion(handle, text)

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private companion object {
        init {
            System.loadLibrary("flickwort")
        }

        /** Returns zero if [data] is something else. */
        @JvmStatic
        private external fun create(data: ByteArray): Long

        @JvmStatic
        private external fun destroy(handle: Long)

        @JvmStatic
        private external fun isQuestion(handle: Long, text: String): Boolean
    }
}
