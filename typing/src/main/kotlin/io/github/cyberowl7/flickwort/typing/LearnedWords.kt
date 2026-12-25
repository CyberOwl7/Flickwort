// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * The user's own words: the ones they put back after a correction, and unknown ones that they keep typing.
 *
 * Flickwort never changes these words, and offers them like any other.
 *
 * @param stored what [toString] returned the last time
 */
class LearnedWords(stored: String = "") {
    /** How often each word was typed, by its lowercase form, with the oldest first. */
    private val seen = LinkedHashMap<String, Seen>()

    private class Seen(val word: String, val times: Int)

    init {
        for (line in stored.lineSequence()) {
            val word = line.substringBefore('\t')
            val times = line.substringAfter('\t', "").toIntOrNull() ?: continue
            if (isWord(word)) seen[word.lowercase()] = Seen(word, times.coerceIn(1, ENOUGH))
        }
    }

    /** The learned words in alphabetical order. */
    val words get() = seen.values.filter { it.times >= ENOUGH }.map { it.word }.sortedBy { it.lowercase() }

    /** The user made clear that they mean [word]. Returns whether that changed [words]. */
    fun learn(word: String) = add(word, ENOUGH)

    /** The user typed [word], which is in no word list, and left it. Returns whether it is learned now. */
    fun notice(word: String) = word.length > 1 && add(word, (seen[word.lowercase()]?.times ?: 0) + 1)

    /** One of the times that [word] was noticed does not count. */
    fun unnotice(word: String) {
        val old = seen[word.lowercase()]?.takeIf { it.times < ENOUGH } ?: return
        if (old.times > 1) seen[word.lowercase()] = Seen(old.word, old.times - 1) else forget(word)
    }

    private fun add(word: String, times: Int): Boolean {
        if (!isWord(word)) return false
        val old = seen.remove(word.lowercase())
        seen[word.lowercase()] = Seen(word, times.coerceAtMost(ENOUGH))
        if (seen.size > MOST) seen.remove((seen.entries.find { it.value.times < ENOUGH } ?: seen.entries.first()).key)
        return times >= ENOUGH && (old == null || old.times < ENOUGH || old.word != word)
    }

    fun forget(word: String) {
        seen.remove(word.lowercase())
    }

    fun forgetAll() = seen.clear()

    override fun toString() = seen.values.joinToString("") { "${it.word}\t${it.times}\n" }

    private companion object {
        /** How often an unknown word must be typed before it counts as one. */
        const val ENOUGH = 3
        const val MOST = 5000
        const val LONGEST = 40

        /** Only words are stored: numbers and codes could be secrets. */
        fun isWord(text: String) = text.length <= LONGEST &&
            text.any { it.isLetter() } && text.all { it.isLetter() || it == '\'' }
    }
}
