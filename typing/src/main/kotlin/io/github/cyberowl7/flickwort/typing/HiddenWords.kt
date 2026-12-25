// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * The words that the user does not want to see any more. Flickwort does not offer them, and leaves them alone when they
 * are typed.
 *
 * @param stored what [toString] returned the last time
 */
class HiddenWords(stored: String = "") {
    /** The words by their lowercase form, because hiding "Morgen" also hides "morgen". */
    private val hidden = stored.lineSequence().filter { it.isNotEmpty() }.associateByTo(LinkedHashMap()) { it.lowercase() }

    /** In alphabetical order. */
    val words get() = hidden.values.sortedBy { it.lowercase() }

    operator fun contains(word: String) = word.lowercase() in hidden

    /** Returns whether [word] was not hidden yet. */
    fun hide(word: String) = '\n' !in word && word.isNotEmpty() && hidden.putIfAbsent(word.lowercase(), word) == null

    /** Returns whether [word] was hidden. */
    fun show(word: String) = hidden.remove(word.lowercase()) != null

    override fun toString() = hidden.values.joinToString("") { "$it\n" }
}
