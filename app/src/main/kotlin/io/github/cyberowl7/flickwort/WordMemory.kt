// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.os.UserManager
import android.util.AtomicFile
import android.util.Log
import io.github.cyberowl7.flickwort.typing.HiddenWords
import io.github.cyberowl7.flickwort.typing.LearnedWords
import io.github.cyberowl7.flickwort.typing.Learner
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors

fun isPhoneLocked(context: Context) = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

/**
 * The words that the engines must not offer: the ones that the user has [hidden], and all [learned] ones as long as the
 * phone [isLocked], because they can be names and other things that are nobody's business. They still count as right.
 */
fun unofferedWords(learned: List<String>, hidden: List<String>, isLocked: Boolean) = if (isLocked) hidden + learned else hidden

/**
 * Keeps the user's own words on the phone, and which ones they write after each other, for the keyboard and the settings
 * screen. Only for the main thread.
 *
 * They are encrypted until the phone is unlocked for the first time after it starts, unlike the settings. Until then
 * nothing is known and nothing is learned.
 */
class WordMemory private constructor(private val context: Context) : Learner {
    private var learned: LearnedWords? = null
    private var unwanted = HiddenWords()
    private val file by lazy { AtomicFile(File(context.filesDir, "learned_words.txt")) }
    private val hiddenFile by lazy { AtomicFile(File(context.filesDir, "hidden_words.txt")) }

    /** Tells more about the user than single words, so backups leave it out, see data_extraction_rules.xml. */
    private val habitsFile by lazy { AtomicFile(File(context.filesDir, "habits.txt")) }
    private val writer = Executors.newSingleThreadExecutor()
    private val listeners = mutableSetOf<() -> Unit>()

    /** The learned words in alphabetical order. */
    val words get() = learned?.words.orEmpty()

    /** The words that the user does not want to see, in alphabetical order. */
    val hidden get() = unwanted.words

    /** Whether the words are known, so that they can change. */
    val isLoaded get() = learned != null

    /** What the user writes after what, or null as long as that is unknown. */
    var habits: NativeHabits? = null
        private set

    /** Whether there are any [habits] to forget. */
    var hasHabits = false
        private set

    /** Reads the words if that is possible by now. Returns whether they are known. */
    fun load(): Boolean {
        if (learned != null) return true
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return false
        try {
            unwanted = HiddenWords(read(hiddenFile))
            learned = LearnedWords(read(file))
        } catch (error: IOException) {
            Log.e(TAG, "the user's words are unreadable", error)
            return false
        }
        loadHabits()
        listeners.forEach { it() }
        return true
    }

    private fun loadHabits() = try {
        val stored = read(habitsFile)
        habits = NativeHabits(stored)
        hasHabits = stored.isNotEmpty()
    } catch (error: IOException) {
        Log.e(TAG, "the habits are unreadable", error)
        Unit
    } catch (error: UnsatisfiedLinkError) {
        Log.e(TAG, "no habits without the engine", error)
        Unit
    }

    /** Learns which of [typed] the user wrote after what in [text]. Leaves out words that no one of [engines] knows. */
    fun study(engines: List<NativeEngine>, text: String, typed: List<String>) {
        val habits = habits ?: return
        habits.study(engines, text, typed)
        hasHabits = true
        storeHabits(habits)
    }

    fun forgetHabits() {
        habits = habits?.let { NativeHabits() }
        hasHabits = false
        writer.execute { habitsFile.delete() }
        listeners.forEach { it() }
    }

    private fun storeHabits(habits: NativeHabits) = writer.execute { write(habitsFile, habits.toString()) }

    /** Calls [listener] whenever [words] or [hidden] change, until [stopListening]. */
    fun listen(listener: () -> Unit) {
        listeners += listener
    }

    fun stopListening(listener: () -> Unit) {
        listeners -= listener
    }

    override fun learn(word: String) {
        val wasHidden = unwanted.show(word) // the user has changed their mind
        if (wasHidden) storeHidden()
        change { it.learn(word) || wasHidden }
    }

    override fun notice(word: String) {
        if (word !in unwanted) change { it.notice(word) }
    }

    override fun unnotice(word: String) = change {
        it.unnotice(word)
        false
    }

    fun forget(word: String) {
        forgetElsewhere(listOf(word))
        change {
            it.forget(word)
            true
        }
    }

    /** Takes [words] out of the habits and the typing report. */
    private fun forgetElsewhere(words: List<String>) {
        ReportMemory.of(context).forget(words)
        val habits = habits?.takeIf { hasHabits && words.isNotEmpty() } ?: return
        habits.forget(words)
        storeHabits(habits)
    }

    /** Never offers [word] again, and forgets it if it was learned. */
    fun hide(word: String) {
        if (learned == null || !unwanted.hide(word)) return
        storeHidden()
        forget(word)
    }

    /** Offers [word] again that was hidden. */
    fun show(word: String) {
        if (!unwanted.show(word)) return
        storeHidden()
        listeners.forEach { it() }
    }

    private fun storeHidden() {
        val text = unwanted.toString()
        writer.execute { write(hiddenFile, text) }
    }

    fun forgetAll() {
        forgetElsewhere(words)
        change {
            it.forgetAll()
            true
        }
    }

    /** Makes a change and stores it. [change] returns whether [words] are different now. */
    private fun change(change: (LearnedWords) -> Boolean) {
        val learned = learned ?: return
        val isDifferent = change(learned)
        val text = learned.toString()
        writer.execute { write(file, text) }
        if (isDifferent) listeners.forEach { it() }
    }

    /** Returns what is in [file], or an empty text if there is no such file yet. */
    private fun read(file: AtomicFile) = try {
        file.readFully().decodeToString()
    } catch (_: FileNotFoundException) {
        ""
    }

    private fun write(file: AtomicFile, text: String) {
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
            Log.e(TAG, "${file.baseFile.name} was not stored", error)
        }
    }

    companion object {
        private const val TAG = "Flickwort"

        @SuppressLint("StaticFieldLeak") // it is the application's context
        private var shared: WordMemory? = null

        fun of(context: Context) = shared ?: WordMemory(context.applicationContext).also { shared = it }
    }
}
