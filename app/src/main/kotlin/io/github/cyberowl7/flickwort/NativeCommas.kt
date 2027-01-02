// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.res.AssetFileDescriptor

/**
 * Finds missing commas, in all languages that its file is for. Only for one thread at a time. While a sentence is typed,
 * only the latest words are read, so that takes next to no time.
 *
 * @param data the network that does it, as in `commas.bin` for several languages or `commas_ru.bin` for one. It is not
 *   copied into memory, so it must not be compressed. It can be closed as soon as this is there.
 */
class NativeCommas(data: AssetFileDescriptor) : AutoCloseable {
    private var handle = create(data.parcelFileDescriptor.fd, data.startOffset, data.length)

    /** The places of the spaces in [text] that a comma certainly belongs before, in order. [text] ends with a finished word. */
    fun missing(text: String): List<Int> = if (handle == 0L) emptyList() else missing(handle, text.wellFormed()).asList()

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
        private external fun missing(handle: Long, text: String): IntArray
    }
}
