// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.content.Context
import android.os.UserManager
import android.util.AtomicFile
import android.util.Log
import io.github.cyberowl7.flickwort.typing.LearnedWords
import io.github.cyberowl7.flickwort.typing.Learner
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Keeps the user's own words on the phone, for the keyboard and the settings screen. Only for the main thread.
 *
 * They are encrypted until the phone is unlocked for the first time after it starts, unlike the settings. Until then
 * nothing is known and nothing is learned.
 */
class WordMemory private constructor(private val context: Context) : Learner {
    private var learned: LearnedWords? = null
    private val file by lazy { AtomicFile(File(context.filesDir, "learned_words.txt")) }
    private val writer = Executors.newSingleThreadExecutor()
    private val listeners = mutableSetOf<() -> Unit>()

    /** The learned words in alphabetical order. */
    val words get() = learned?.words.orEmpty()

    /** Reads the words if that is possible by now. Returns whether they are known. */
    fun load(): Boolean {
        if (learned != null) return true
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return false
        val stored = try {
            file.readFully().decodeToString()
        } catch (_: FileNotFoundException) {
            ""
        } catch (error: IOException) {
            Log.e(TAG, "the learned words are unreadable", error)
            return false
        }
        learned = LearnedWords(stored)
        listeners.forEach { it() }
        return true
    }

    /** Calls [listener] whenever [words] change, until [stopListening]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun stopListening(listener: () -> Unit) {
        listeners -= listener
    }

    override fun learn(word: String) = change { it.learn(word) }

    override fun notice(word: String) = change { it.notice(word) }

    fun forget(word: String) = change {
        it.forget(word)
        true
    }

    fun forgetAll() = change {
        it.forgetAll()
        true
    }

    /** Makes a change and stores it. [change] returns whether [words] are different now. */
    private fun change(change: (LearnedWords) -> Boolean) {
        val learned = learned ?: return
        val isDifferent = change(learned)
        val text = learned.toString()
        writer.execute { write(text) }
        if (isDifferent) listeners.forEach { it() }
    }

    private fun write(text: String) {
        try {
            val stream = file.startWrite()
            try {
                stream.write(text.encodeToByteArray())
                file.finishWrite(stream)
            } catch (error: IOException) {
                file.failWrite(stream)
                throw error
            }
        } catch (error: IOException) {
            Log.e(TAG, "the learned words were not stored", error)
        }
    }

    companion object {
        private const val TAG = "Flickwort"

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var shared: WordMemory? = null

        fun of(context: Context) = shared ?: WordMemory(context.applicationContext).also { shared = it }
    }
}
