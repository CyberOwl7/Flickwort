// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.content.Context
import android.os.UserManager
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

/**
 * A small private text in the file [name], which is encrypted until the phone is unlocked for the first time after it
 * starts. Android only copies it if backup_rules.xml and data_extraction_rules.xml list it.
 */
class StoredText(private val context: Context, private val name: String) {
    private val file by lazy { AtomicFile(File(context.filesDir, name)) }

    /** Returns the text, which is empty at first, or null if it can't be read now. */
    fun read(): String? {
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return null
        return try {
            file.readFully().decodeToString()
        } catch (_: FileNotFoundException) {
            ""
        } catch (error: IOException) {
            Log.e(TAG, "$name is unreadable", error)
            null
        }
    }

    fun write(text: String) = write { text }

    /** The same for a text that takes long to make, which [text] does on the thread that writes. */
    fun write(text: () -> String) = writer.execute {
        try {
            val stream = file.startWrite()
            try {
                stream.write(text().encodeToByteArray())
                file.finishWrite(stream)
            } catch (error: IOException) {
                file.failWrite(stream)
                throw error
            }
        } catch (error: IOException) {
            Log.e(TAG, "$name was not stored", error)
        }
    }

    fun delete() = writer.execute { file.delete() }

    private companion object {
        const val TAG = "Flickwort"
        val writer = Executors.newSingleThreadExecutor()
    }
}
