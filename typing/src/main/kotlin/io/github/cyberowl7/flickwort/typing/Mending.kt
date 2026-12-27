// SPDX-License-Identifier: GPL-3.0-only
package io.github.cyberowl7.flickwort.typing

/**
 * Finds out which word the user is changing by hand, from the text when they began.
 *
 * @param before the text before the cursor then, with what was selected. Up to [WINDOW] characters of it.
 * @param after the rest of the word that the cursor was in
 */
internal class Mending(private val before: String, private val after: String) {
    /** The user made [new] out of [old]. With [isLast], nothing that came after it was deleted for that. */
    class Fix(val old: String, val new: String, val isLast: Boolean) {
        /** Whether [old] can be a mistake for [new]. Otherwise the user may only have changed their mind. */
        val isLikely get() = distance(old.lowercase(), new.lowercase()).let { it <= maxOf(1, longest / 3) && it < longest }
        private val longest get() = maxOf(old.length, new.length)
    }

    /** The word that was made of a glide and is deleted by now, if that is how it began. */
    var glided: String? = null

    /** Whether the cursor was not at the end of a word. */
    val isInside get() = after.isNotEmpty()

    /**
     * Compares the text with what it was.
     *
     * @param text what is before the cursor now, which ends with the new word
     * @param isSplit whether something was typed between that word and what is behind the cursor
     * @return null if no word was changed, or if it is not clear which one
     */
    fun compare(text: String, isSplit: Boolean): Fix? {
        val typed = text.takeLastWhile(::isInWord)
        val start = startIn(text.dropLast(typed.length)) ?: return null
        val old = (before.drop(start) + after).takeWhile(::isInWord)
        val new = if (isSplit) typed else typed + after
        if (old.isEmpty() || new.isEmpty() || old == new) return null
        return Fix(old, new, isLast = before.drop(start + old.length).none(::isInWord))
    }

    /** Returns where in [before] the text goes on after [unchanged], or null if that is not in there. */
    private fun startIn(unchanged: String): Int? {
        val end = unchanged.takeLast(COMPARED)
        if (end.length < COMPARED) return end.length.takeIf { before.startsWith(end) }
        return before.lastIndexOf(end).takeIf { it >= 0 }?.plus(end.length)
    }

    companion object {
        const val WINDOW = 400

        /** How much of the text before a word has to be the same. */
        private const val COMPARED = 50

        fun isInWord(char: Char) = char.isLetterOrDigit() || char == '\'' || char == '’'

        /** How many letters are missing, wrong, too much or swapped with the next one in one of the words. */
        private fun distance(one: String, other: String): Int {
            val rows = Array(one.length + 1) { IntArray(other.length + 1) }
            for (i in 0..one.length) for (j in 0..other.length) {
                rows[i][j] = when {
                    i == 0 -> j
                    j == 0 -> i
                    else -> minOf(
                        rows[i - 1][j] + 1,
                        rows[i][j - 1] + 1,
                        rows[i - 1][j - 1] + if (one[i - 1] == other[j - 1]) 0 else 1,
                    )
                }
                if (i > 1 && j > 1 && one[i - 1] == other[j - 2] && one[i - 2] == other[j - 1]) {
                    rows[i][j] = minOf(rows[i][j], rows[i - 2][j - 2] + 1)
                }
            }
            return rows[one.length][other.length]
        }
    }
}
