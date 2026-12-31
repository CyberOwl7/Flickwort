// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Translates from one language to another. Only for one thread at a time.
 *
 * @param network as in `translate_de_en.model`. It is copied into memory, where it takes 32 MB.
 * @param vocabulary as in `translate_de_en.pieces`
 */
class NativeTranslator(network: InputStream, vocabulary: ByteArray) : AutoCloseable {
    private var handle = create(network, vocabulary)

    init {
        check(handle != 0L) { "the network is unreadable" }
    }

    /** Takes a while for a long text. Returns null if it was [cancelled]. */
    fun translate(text: String, cancelled: AtomicBoolean): String? {
        check(handle != 0L)
        return translate(handle, text.wellFormed(), cancelled)
    }

    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0
    }

    private companion object {
        init {
            System.loadLibrary("flickwort")
        }

        /** Returns zero if [network] or [vocabulary] is something else. */
        @JvmStatic
        private external fun create(network: InputStream, vocabulary: ByteArray): Long

        @JvmStatic
        private external fun destroy(handle: Long)

        @JvmStatic
        private external fun translate(handle: Long, text: String, cancelled: AtomicBoolean): String?
    }
}
