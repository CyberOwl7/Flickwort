// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.AssetFileDescriptor

/**
 * Tells questions from other sentences, in all languages that its file is for. Only for one thread at a time.
 *
 * @param data the network that does it, as in `marks.bin` for several languages or `marks_ru.bin` for one. It is not copied
 *   into memory, so it must not be compressed. It can be closed as soon as this is there.
 */
class NativeMarks(data: AssetFileDescriptor) : AutoCloseable {
    private var handle = create(data.parcelFileDescriptor.fd, data.startOffset, data.length)

    /** Whether the last sentence of [text] is certainly a question. [text] ends before the mark. */
    fun isQuestion(text: String) = handle != 0L && isQuestion(handle, text.wellFormed())

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private companion object {
        init {
            System.loadLibrary("flickwort")
        }

        /** Returns zero if that part of [file] is something else. */
        @JvmStatic
        private external fun create(file: Int, start: Long, length: Long): Long

        @JvmStatic
        private external fun destroy(handle: Long)

        @JvmStatic
        private external fun isQuestion(handle: Long, text: String): Boolean
    }
}
