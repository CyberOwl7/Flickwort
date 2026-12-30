// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The only place where Flickwort uses the network. It can only fetch files, from Flickwort's page on GitHub, and nothing
 * about the user or the phone goes along.
 */
object Network {
    private const val LATEST = "https://api.github.com/repos/CyberOwl7/Flickwort/releases/latest"
    private const val DOWNLOADS = "https://github.com/CyberOwl7/Flickwort/releases/download"
    private const val TIMEOUT_MS = 30_000

    /** Describes the newest release, as in https://docs.github.com/rest/releases/releases#get-the-latest-release. */
    fun latestRelease(): String = fetch(LATEST) { it.reader().readText() }

    /** Fetches a file of the release [tag], and tells [use] how much of it has arrived, in percent. */
    fun <T> download(tag: String, file: String, onProgress: (Int) -> Unit, use: (InputStream) -> T): T =
        fetch("$DOWNLOADS/$tag/$file", onProgress, use)

    private fun <T> fetch(address: String, onProgress: (Int) -> Unit = {}, use: (InputStream) -> T): T {
        // Android refuses addresses without encryption, and this never follows a redirect to one
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            // Android would say which phone and which version of Android this is
            connection.setRequestProperty("User-Agent", "Flickwort")
            connection.setRequestProperty("Accept-Encoding", "identity") // or the length would be unknown
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("$address answers ${connection.responseCode}")
            return connection.inputStream.use { use(Counted(it, connection.contentLengthLong, onProgress)) }
        } finally {
            connection.disconnect()
        }
    }

    private class Counted(stream: InputStream, private val length: Long, private val onProgress: (Int) -> Unit) : FilterInputStream(stream) {
        private var count = 0L
        private var percent = 0

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(bytes: ByteArray, offset: Int, size: Int): Int = super.read(bytes, offset, size).also { if (it > 0) add(it) }

        private fun add(more: Int) {
            count += more
            if (length <= 0) return
            val now = (count * 100 / length).toInt()
            if (now != percent) onProgress(now)
            percent = now
        }
    }
}
