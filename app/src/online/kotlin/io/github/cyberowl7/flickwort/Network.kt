// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The only place where Flickwort uses the network. It fetches files from Flickwort's page on GitHub, and nothing about the
 * user or the phone goes along. Apart from that, it only sends a text to be translated, to the service that the user has
 * chosen and with their own key, see [OnlineTranslator].
 */
object Network {
    private const val LATEST = "https://api.github.com/repos/CyberOwl7/Flickwort/releases/latest"
    private const val DOWNLOADS = "https://github.com/CyberOwl7/Flickwort/releases/download"
    private const val TIMEOUT_MS = 30_000

    /** Far more than any translation or the description of a release, in bytes. */
    private const val MOST_ANSWER = 1 shl 20

    /** Describes the newest release, as in https://docs.github.com/rest/releases/releases#get-the-latest-release. */
    fun latestRelease(): String = fetch(LATEST) { it.readUpTo(MOST_ANSWER) }

    /** Fetches a file of the release [tag], and tells [use] how much of it has arrived, in percent. */
    fun <T> download(tag: String, file: String, onProgress: (Int) -> Unit, use: (InputStream) -> T): T =
        fetch("$DOWNLOADS/$tag/$file", onProgress, use)

    /** What a server says to a request. */
    class Answer(val code: Int, val text: String)

    /** Sends [body], which is JSON, and returns the answer, whatever it is. */
    fun post(address: String, headers: Map<String, String>, body: String): Answer = asking {
        val connection = open(address)
        try {
            connection.instanceFollowRedirects = false // the key is only for this address
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            headers.forEach(connection::setRequestProperty)
            connection.outputStream.use { it.write(body.encodeToByteArray()) }
            val code = connection.responseCode
            val stream = if (code < HttpURLConnection.HTTP_BAD_REQUEST) connection.inputStream else connection.errorStream
            Answer(code, stream?.use { it.readUpTo(MOST_ANSWER) }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    private fun InputStream.readUpTo(most: Int): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 13)
        while (bytes.size() < most) {
            val count = read(buffer)
            if (count < 0) break
            bytes.write(buffer, 0, count)
        }
        return bytes.toString("UTF-8")
    }

    private fun open(address: String): HttpURLConnection {
        // Android refuses addresses without encryption, and this never follows a redirect to one
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        // Android would say which phone and which version of Android this is
        connection.setRequestProperty("User-Agent", "Flickwort")
        return connection
    }

    /** Some phones let the user take the network away from an app, and Android then says so with other exceptions. */
    private inline fun <T> asking(ask: () -> T): T = try {
        ask()
    } catch (error: SecurityException) {
        throw IOException("the network is not allowed", error)
    } catch (error: IllegalArgumentException) {
        throw IOException("this can't be sent", error)
    }

    private fun <T> fetch(address: String, onProgress: (Int) -> Unit = {}, use: (InputStream) -> T): T = asking {
        val connection = open(address)
        try {
            connection.setRequestProperty("Accept-Encoding", "identity") // or the length would be unknown
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("$address answers ${connection.responseCode}")
            connection.inputStream.use { use(Counted(it, connection.contentLengthLong, onProgress)) }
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
