// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * The language that the user writes in, once that is clear, until the keyboard closes. Whoever uses this finds out what
 * language [text] is in and says so with [settle].
 */
class LanguageLock {
    /** Null as long as nobody knows. */
    var language: Language? = null
        private set

    private val words = ArrayList<String>()

    /** The latest words that were written since the keyboard opened, or null if they can't change anything. */
    val text: String? get() = if (language == null && words.size >= FEWEST) words.joinToString(" ") else null

    /** The user has written [word], or it took the place of [old], which was one of the last ones. */
    fun write(word: String, old: String? = null) {
        if (language != null) return
        val index = if (old == null) -1 else words.lastIndexOf(old)
        if (index >= 0 && index >= words.size - RECENT) words[index] = word else words += word
        if (words.size > MOST) words.removeAt(0)
    }

    /** The user has taken [word] back, which was one of the last ones. */
    fun takeBack(word: String) {
        val index = words.lastIndexOf(word)
        if (index >= 0 && index >= words.size - RECENT) words.removeAt(index)
    }

    /** What was [text] is certainly in [language]. Returns whether that changes anything: the user may have been faster. */
    fun settle(language: Language): Boolean {
        if (this.language != null || words.isEmpty()) return false
        pick(language)
        return true
    }

    /** The user says which one it is. */
    fun pick(language: Language) {
        this.language = language
        words.clear()
    }

    /** The keyboard has closed. */
    fun release() {
        language = null
        words.clear()
    }

    private companion object {
        /** With fewer words, it is never certain, not even for a language that the user prefers. */
        const val FEWEST = 2
        const val MOST = 30
        const val RECENT = 5
    }
}
